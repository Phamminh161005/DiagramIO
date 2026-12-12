package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V7 (B7) trên một CSDL đã có phiên bản (máy đang chạy bản trước B7): mỗi nội dung khác nhau của một sơ đồ được chép
 * một lần sang {@code diagram_contents}, phiên bản giữ nguyên id, số thứ tự, ghi chú và trỏ tới đúng nội dung; cột
 * data cũ được bỏ và chỗ của nó được trả lại. V8 điền hash cho các sơ đồ ghi trước B7, cùng cách tính với V7.
 */
@Testcontainers(disabledWithoutDocker = true)
class VersionContentsMigrationTest {

    private static final UUID SAMPLE_USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    // Dạng text chuẩn của jsonb (khóa ngắn trước, cùng độ dài thì theo bảng chữ cái), để so được với data::text
    private static final String A = "{\"edges\": [], \"nodes\": [{\"id\": \"A\"}]}";
    private static final String B = "{\"edges\": [], \"nodes\": [{\"id\": \"B\"}]}";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestDatabase.POSTGRES_IMAGE);

    @BeforeEach
    void emptyDatabase() {
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .cleanDisabled(false).load().clean();
    }

    @Test
    void existingVersionsPointToOneStoredCopyOfEachContentOfTheirDiagram() throws SQLException {
        migrate("6");
        UUID x = UUID.randomUUID();
        UUID y = UUID.randomUUID();
        // Một nội dung lớn (khoảng 600 KB, nằm ở TOAST) để thấy chỗ của cột data cũ được trả lại
        String large = largeJson();
        List<UUID> ids = new ArrayList<>();
        try (Connection connection = connect()) {
            insertDiagram(connection, x);
            insertDiagram(connection, y);
            ids.add(insertVersion(connection, x, 1, A, "v1"));
            ids.add(insertVersion(connection, x, 2, B, "v2"));
            ids.add(insertVersion(connection, x, 3, A, "Auto backup before restoring version 1"));
            ids.add(insertVersion(connection, y, 1, A, null));
            ids.add(insertVersion(connection, y, 2, large, null));
        }

        migrate("7");

        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            assertThat(count(statement, "SELECT count(*) FROM diagram_contents WHERE diagram_id = '" + x + "'"))
                    .isEqualTo(2);
            assertThat(count(statement, "SELECT count(*) FROM diagram_contents WHERE diagram_id = '" + y + "'"))
                    .as("không dùng chung nội dung giữa hai sơ đồ").isEqualTo(2);
            try (ResultSet rows = statement.executeQuery("""
                    SELECT v.id, v.version_number, v.note, c.data::text AS data
                    FROM diagram_versions v
                    JOIN diagram_contents c ON c.diagram_id = v.diagram_id AND c.hash = v.content_hash
                    ORDER BY v.diagram_id = '%s' DESC, v.version_number""".formatted(x))) {
                expectRow(rows, ids.get(0), 1, "v1", A);
                expectRow(rows, ids.get(1), 2, "v2", B);
                expectRow(rows, ids.get(2), 3, "Auto backup before restoring version 1", A);
                expectRow(rows, ids.get(3), 1, null, A);
                expectRow(rows, ids.get(4), 2, null, large);
                assertThat(rows.next()).isFalse();
            }
            assertThat(count(statement, "SELECT count(*) FROM information_schema.columns "
                    + "WHERE table_name = 'diagram_versions' AND column_name = 'data'")).isZero();
            assertThat(count(statement, "SELECT count(*) FROM information_schema.columns WHERE table_name = "
                    + "'diagram_versions' AND column_name = 'content_hash' AND is_nullable = 'NO'")).isEqualTo(1);
            assertThat(count(statement, "SELECT count(*) FROM diagrams WHERE content_hash IS NOT NULL"))
                    .as("sơ đồ ghi trước B7 chưa có hash").isZero();
            // Bảng được viết lại: phần TOAST của cột data đã bỏ không còn
            assertThat(count(statement, "SELECT pg_total_relation_size('diagram_versions')"))
                    .isLessThan(200_000);
        }
    }

    @Test
    void v8GivesDiagramsWrittenBeforeB7TheHashTheirMigratedVersionsUse() throws SQLException {
        migrate("6");
        UUID x = UUID.randomUUID();
        UUID y = UUID.randomUUID();
        String large = largeJson();
        try (Connection connection = connect()) {
            insertDiagram(connection, x, A);
            insertDiagram(connection, y, large);
            insertVersion(connection, x, 1, A, null);
        }

        migrate(null);

        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            assertThat(count(statement, "SELECT count(*) FROM diagrams "
                    + "WHERE content_hash = sha256(convert_to(data::text, 'UTF8'))")).isEqualTo(2);
            // Nội dung hiện tại trùng phiên bản đã chuyển ở V7: cùng hash, snapshot sau đó không lưu thêm bản nào
            assertThat(count(statement, "SELECT count(*) FROM diagrams d JOIN diagram_versions v "
                    + "ON v.diagram_id = d.id AND v.content_hash = d.content_hash WHERE d.id = '" + x + "'"))
                    .isEqualTo(1);
            assertThat(count(statement, "SELECT count(*) FROM information_schema.columns WHERE table_name = "
                    + "'diagrams' AND column_name = 'content_hash' AND is_nullable = 'NO'")).isEqualTo(1);
        }
    }

    private static void expectRow(ResultSet rows, UUID id, int number, String note, String data) throws SQLException {
        assertThat(rows.next()).isTrue();
        assertThat(rows.getObject("id")).isEqualTo(id);
        assertThat(rows.getInt("version_number")).isEqualTo(number);
        assertThat(rows.getString("note")).isEqualTo(note);
        assertThat(rows.getString("data")).isEqualTo(data);
    }

    /** Khoảng 600 KB, mỗi node một nhãn khác nhau để pglz không nén nó xuống dưới ngưỡng TOAST. */
    private static String largeJson() {
        StringBuilder json = new StringBuilder("{\"edges\": [], \"nodes\": [");
        for (int i = 0; i < 8000; i++) {
            json.append(i == 0 ? "" : ", ").append("{\"id\": \"n").append(i).append("\", \"label\": \"")
                    .append(UUID.nameUUIDFromBytes(("node" + i).getBytes())).append("\"}");
        }
        return json.append("]}").toString();
    }

    private static void insertDiagram(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO diagrams (id, title, diagram_type, owner_id) VALUES (?, 'old', 'ERD', ?)")) {
            insert.setObject(1, id);
            insert.setObject(2, SAMPLE_USER_ID);
            insert.executeUpdate();
        }
    }

    private static void insertDiagram(Connection connection, UUID id, String data) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO diagrams "
                + "(id, title, diagram_type, data, owner_id) VALUES (?, 'old', 'ERD', CAST(? AS jsonb), ?)")) {
            insert.setObject(1, id);
            insert.setString(2, data);
            insert.setObject(3, SAMPLE_USER_ID);
            insert.executeUpdate();
        }
    }

    private static UUID insertVersion(Connection connection, UUID diagramId, int number, String data, String note)
            throws SQLException {
        UUID id = UUID.randomUUID();
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO diagram_versions "
                + "(id, diagram_id, version_number, data, note) VALUES (?, ?, ?, CAST(? AS jsonb), ?)")) {
            insert.setObject(1, id);
            insert.setObject(2, diagramId);
            insert.setInt(3, number);
            insert.setString(4, data);
            insert.setString(5, note);
            insert.executeUpdate();
        }
        return id;
    }

    private static long count(Statement statement, String sql) throws SQLException {
        try (ResultSet result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static void migrate(String target) {
        var configuration = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
