package com.diagramio.infrastructure.collab;

import com.diagramio.domain.collab.DiagramOperationLog;
import com.diagramio.domain.collab.OperationBatch;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Nhật ký thao tác (B8, bảng {@code diagram_ops}) bằng SQL; bảng này chỉ được ghi ở đây. */
@Repository
public class DiagramOperationLogAdapter implements DiagramOperationLog {

    private final NamedParameterJdbcTemplate jdbc;

    public DiagramOperationLogAdapter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Một câu lệnh: xóa các lô ngoài {@code keep} version gần nhất (CTE ghi luôn chạy dù không được đọc) rồi thêm lô
     * mới. Mỗi PATCH xóa nhiều nhất một dòng, theo khóa chính.
     */
    @Override
    public void append(UUID diagramId, int version, OperationBatch ops, UUID actorId, String clientId,
                       Instant createdAt, int keep) {
        jdbc.update("""
                WITH trimmed AS (
                    DELETE FROM diagram_ops WHERE diagram_id = :diagramId AND version <= :version - :keep
                )
                INSERT INTO diagram_ops (diagram_id, version, ops, ops_bytes, actor_id, client_id, created_at)
                VALUES (:diagramId, :version, CAST(:ops AS json), :opsBytes, :actorId, :clientId, :createdAt)""",
                new MapSqlParameterSource()
                        .addValue("diagramId", diagramId)
                        .addValue("version", version)
                        .addValue("keep", keep)
                        .addValue("ops", ops.json())
                        .addValue("opsBytes", ops.bytes())
                        .addValue("actorId", actorId)
                        .addValue("clientId", clientId)
                        .addValue("createdAt", createdAt.atOffset(ZoneOffset.UTC)));
    }

    /**
     * Một câu lệnh, một snapshot: version hiện tại của sơ đồ và các lô sau mốc, cộng dồn {@code ops_bytes} để dừng
     * trước lô làm vượt giới hạn (không đọc {@code ops} của các lô bị bỏ).
     */
    @Override
    public Optional<History> findSince(UUID diagramId, int since, int maxBytes) {
        int[] current = {-1};
        List<Entry> entries = new ArrayList<>();
        jdbc.query("""
                SELECT d.version AS current_version, o.version, o.ops, o.actor_id, o.client_id, o.created_at
                FROM diagrams d
                LEFT JOIN LATERAL (
                    SELECT * FROM (
                        SELECT version, ops_bytes, actor_id, client_id, created_at,
                               sum(ops_bytes) OVER (ORDER BY version) AS total_bytes
                        FROM diagram_ops
                        WHERE diagram_id = d.id AND version > :since
                    ) w
                    WHERE w.total_bytes <= :maxBytes
                ) l ON true
                LEFT JOIN diagram_ops o ON o.diagram_id = d.id AND o.version = l.version
                WHERE d.id = :diagramId
                ORDER BY o.version""", new MapSqlParameterSource()
                        .addValue("diagramId", diagramId)
                        .addValue("since", since)
                        .addValue("maxBytes", maxBytes), rs -> {
                    current[0] = rs.getInt("current_version");
                    if (rs.getObject("version") != null) {
                        entries.add(new Entry(rs.getInt("version"), OperationBatch.fromStorage(rs.getString("ops")),
                                rs.getObject("actor_id", UUID.class), rs.getString("client_id"),
                                instant(rs, "created_at")));
                    }
                });
        return current[0] < 0 ? Optional.empty() : Optional.of(new History(current[0], entries));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
