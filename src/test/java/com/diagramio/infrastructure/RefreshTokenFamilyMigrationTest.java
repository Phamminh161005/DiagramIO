package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V5 trên một CSDL đã có refresh token (máy đang chạy bản trước B5): token cũ nào cũng nhận một họ riêng, cột
 * {@code family_id} thành NOT NULL, và có index cho câu thu hồi cả họ.
 */
@Testcontainers(disabledWithoutDocker = true)
class RefreshTokenFamilyMigrationTest {

    private static final UUID SAMPLE_USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestDatabase.POSTGRES_IMAGE);

    @Test
    void existingTokensBecomeFamiliesOfTheirOwn() throws SQLException {
        migrate("4");
        UUID first;
        UUID second;
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            first = insertToken(statement, "a");
            second = insertToken(statement, "b");
        }

        migrate(null);

        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            try (ResultSet rows = statement.executeQuery("SELECT id, family_id FROM refresh_tokens ORDER BY token_hash")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("family_id")).isEqualTo(first).isEqualTo(rows.getObject("id"));
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("family_id")).isEqualTo(second).isEqualTo(rows.getObject("id"));
                assertThat(rows.next()).isFalse();
            }
            try (ResultSet column = statement.executeQuery("SELECT is_nullable FROM information_schema.columns "
                    + "WHERE table_name = 'refresh_tokens' AND column_name = 'family_id'")) {
                assertThat(column.next()).isTrue();
                assertThat(column.getString(1)).isEqualTo("NO");
            }
            try (ResultSet index = statement.executeQuery("SELECT indexdef FROM pg_indexes "
                    + "WHERE indexname = 'idx_refresh_tokens_family_active'")) {
                assertThat(index.next()).isTrue();
                assertThat(index.getString(1)).contains("(family_id)").contains("WHERE (NOT revoked)");
            }
        }
    }

    private static UUID insertToken(Statement statement, String hashChar) throws SQLException {
        UUID id = UUID.randomUUID();
        statement.executeUpdate("INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at) VALUES ('" + id
                + "', '" + SAMPLE_USER_ID + "', '" + hashChar.repeat(64) + "', now() + interval '1 day')");
        return id;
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
