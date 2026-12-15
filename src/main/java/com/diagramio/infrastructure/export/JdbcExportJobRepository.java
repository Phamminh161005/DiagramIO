package com.diagramio.infrastructure.export;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.export.ClaimedExport;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportJob;
import com.diagramio.domain.export.ExportJobRepository;
import com.diagramio.domain.export.ExportSource;
import com.diagramio.domain.export.ExportStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Hàng đợi xuất trên PostgreSQL, toàn bộ bằng SQL viết tay (bảng {@code export_jobs} không có entity JPA). Mỗi thao
 * tác là một câu lệnh tự commit: không giữ transaction hay khóa nào trong lúc worker vẽ.
 */
@Repository
public class JdbcExportJobRepository implements ExportJobRepository {

    private static final String JOB_COLUMNS = "id, diagram_id, diagram_version, title, format, status, attempts, error,"
            + " created_at, started_at, finished_at";

    private static final RowMapper<ExportJob> JOB = (rs, n) -> new ExportJob(
            rs.getObject("id", UUID.class), rs.getObject("diagram_id", UUID.class), rs.getInt("diagram_version"),
            rs.getString("title"), format(rs.getString("format")), ExportStatus.fromValue(rs.getString("status")),
            rs.getInt("attempts"), rs.getString("error"), instant(rs, "created_at"), instant(rs, "started_at"),
            instant(rs, "finished_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcExportJobRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ExportJob> create(UUID jobId, UUID diagramId, ExportFormat format, UUID requestedBy,
                                      Instant createdAt) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", jobId)
                .addValue("diagramId", diagramId)
                .addValue("format", format.extension())
                .addValue("requestedBy", requestedBy)
                .addValue("createdAt", createdAt.atOffset(ZoneOffset.UTC));
        return jdbc.query("""
                INSERT INTO export_jobs (id, diagram_id, diagram_version, title, diagram_type, requested_by, format,
                                         status, source_data, created_at)
                SELECT :id, d.id, d.version, d.title, d.diagram_type, :requestedBy, :format, 'queued', d.data, :createdAt
                FROM diagrams d
                WHERE d.id = :diagramId
                RETURNING\s""" + JOB_COLUMNS, params, JOB).stream().findFirst();
    }

    @Override
    public int countPending(UUID requestedBy, UUID diagramId) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("requestedBy", requestedBy)
                .addValue("diagramId", diagramId);
        String owner = requestedBy != null ? "requested_by = :requestedBy"
                : "diagram_id = :diagramId AND requested_by IS NULL";
        Integer count = jdbc.queryForObject("SELECT count(*) FROM export_jobs WHERE " + owner
                + " AND status IN ('queued', 'running')", params, Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public Optional<ExportJob> findById(UUID jobId) {
        return jdbc.query("SELECT " + JOB_COLUMNS + " FROM export_jobs WHERE id = :id",
                new MapSqlParameterSource("id", jobId), JOB).stream().findFirst();
    }

    @Override
    public Optional<byte[]> findResult(UUID jobId) {
        return jdbc.query("SELECT result FROM export_jobs WHERE id = :id AND status = 'done'",
                new MapSqlParameterSource("id", jobId), (rs, n) -> rs.getBytes("result")).stream().findFirst();
    }

    /**
     * Một câu lệnh: câu con khóa job chờ lâu nhất mà không đợi job đang bị worker khác khóa (SKIP LOCKED), câu ngoài
     * chuyển nó sang đang vẽ. Thời gian lấy từ đồng hồ của CSDL, nên đồng hồ lệch giữa các worker không ảnh hưởng.
     */
    @Override
    public Optional<ClaimedExport> claimNext(Duration lease) {
        return jdbc.query("""
                UPDATE export_jobs
                SET status = 'running', attempts = attempts + 1, started_at = now(),
                    locked_until = now() + make_interval(secs => :leaseSeconds)
                WHERE id = (SELECT id FROM export_jobs
                            WHERE status = 'queued' OR (status = 'running' AND locked_until < now())
                            ORDER BY created_at
                            FOR UPDATE SKIP LOCKED
                            LIMIT 1)
                RETURNING id, attempts, format, diagram_id, diagram_version, title, diagram_type, source_data
                """, new MapSqlParameterSource("leaseSeconds", lease.toMillis() / 1000.0),
                (rs, n) -> new ClaimedExport(rs.getObject("id", UUID.class), rs.getInt("attempts"),
                        format(rs.getString("format")), new ExportSource(rs.getObject("diagram_id", UUID.class),
                        rs.getInt("diagram_version"), rs.getString("title"),
                        DiagramType.valueOf(rs.getString("diagram_type")),
                        DiagramData.fromStorage(rs.getString("source_data"))))).stream().findFirst();
    }

    @Override
    public boolean complete(UUID jobId, int attempt, byte[] content) {
        return jdbc.update("""
                UPDATE export_jobs
                SET status = 'done', result = :result, error = NULL, locked_until = NULL, finished_at = now()
                WHERE id = :id AND attempts = :attempt AND status = 'running'
                """, attempt(jobId, attempt).addValue("result", content)) == 1;
    }

    @Override
    public boolean fail(UUID jobId, int attempt, String error, boolean retry) {
        return jdbc.update("""
                UPDATE export_jobs
                SET status = CASE WHEN :retry THEN 'queued' ELSE 'failed' END, error = :error, locked_until = NULL,
                    finished_at = CASE WHEN :retry THEN NULL ELSE now() END
                WHERE id = :id AND attempts = :attempt AND status = 'running'
                """, attempt(jobId, attempt).addValue("error", error).addValue("retry", retry)) == 1;
    }

    @Override
    public int deleteCreatedBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM export_jobs WHERE created_at < :cutoff",
                new MapSqlParameterSource("cutoff", cutoff.atOffset(ZoneOffset.UTC)));
    }

    private static MapSqlParameterSource attempt(UUID jobId, int attempt) {
        return new MapSqlParameterSource().addValue("id", jobId).addValue("attempt", attempt);
    }

    private static ExportFormat format(String value) {
        return ExportFormat.valueOf(value.toUpperCase(Locale.ROOT));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
