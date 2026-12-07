package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.TestDatabase;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramService;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.domain.version.DiagramVersionService;
import com.diagramio.domain.version.RestoreResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * B7 (ADR-0009) trên PostgreSQL thật: nội dung phiên bản được lưu một lần cho mỗi nội dung khác nhau của một sơ đồ,
 * phiên bản trỏ tới nó bằng hash. Kiểm tra số dòng nội dung thật sự được lưu, không chỉ dữ liệu trả về.
 */
@SpringBootTest(properties = "diagramio.cache.mode=none")
@Testcontainers(disabledWithoutDocker = true)
class VersionContentStorageTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestDatabase.POSTGRES_IMAGE);

    /** Người dùng mẫu được seed trong V2. */
    private static final UUID SEED_USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Caller OWNER = Caller.user(SEED_USER);
    private static final String JSON_A = "{\"nodes\":[{\"id\":\"A\",\"label\":\"Khách hàng\"}],\"edges\":[]}";
    private static final String JSON_B = "{\"nodes\":[{\"id\":\"B\"}],\"edges\":[{\"id\":\"e1\"}]}";

    @Autowired
    private DiagramVersionService versionService;

    @Autowired
    private DiagramService diagramService;

    @Autowired
    private DiagramRepository diagramRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void snapshotsOfUnchangedContentShareOneStoredCopy() {
        Diagram diagram = newDiagram(JSON_A);

        DiagramVersion first = versionService.createVersion(diagram.getId(), "first", null, OWNER);
        DiagramVersion second = versionService.createVersion(diagram.getId(), "second", null, OWNER);

        assertThat(second.versionNumber()).isEqualTo(first.versionNumber() + 1);
        assertThat(contents(diagram.getId())).isEqualTo(1);
        assertThat(versions(diagram.getId())).isEqualTo(2);
        assertThat(jsonOfVersion(diagram, first)).isEqualTo(jsonOfVersion(diagram, second))
                .isEqualTo(storedJson(diagram.getId()));
    }

    @Test
    void restoreBacksUpAnAlreadySavedStateWithoutStoringItAgain() {
        Diagram diagram = newDiagram(JSON_A);
        DiagramVersion a = versionService.createVersion(diagram.getId(), "A", null, OWNER);
        Diagram edited = update(diagram.getId(), JSON_B);
        DiagramVersion b = versionService.createVersion(edited.getId(), "B", null, OWNER);
        assertThat(contents(diagram.getId())).isEqualTo(2);

        // Bản sao lưu trước khi khôi phục là trạng thái B, đã có ở phiên bản b
        RestoreResult restored = versionService.restore(diagram.getId(), a.id(), OWNER);
        assertThat(contents(diagram.getId())).isEqualTo(2);
        assertThat(versions(diagram.getId())).isEqualTo(3);
        assertThat(jsonOfVersion(diagram, versionService.getVersion(diagram.getId(), restored.backup().id(), OWNER)))
                .isEqualTo(jsonOfVersion(diagram, b));

        // Sơ đồ nhận cả hash của nội dung A: snapshot ngay sau đó trỏ lại nội dung A, không lưu thêm
        assertThat(restored.diagram().getData().json()).isEqualTo(jsonOfVersion(diagram, a));
        assertThat(currentHash(diagram.getId())).isEqualTo(versionHash(a.id()));
        DiagramVersion again = versionService.createVersion(diagram.getId(), "A again", null, OWNER);
        assertThat(versionHash(again.id())).isEqualTo(versionHash(a.id()));
        assertThat(contents(diagram.getId())).isEqualTo(2);
        assertThat(versions(diagram.getId())).isEqualTo(4);
    }

    @Test
    void contentKeyOfAWrittenDiagramIsTheSha256OfTheJsonTheAppWrote() throws Exception {
        Diagram diagram = newDiagram(JSON_A);
        assertThat(currentHash(diagram.getId())).isEqualTo(sha256(JSON_A));

        update(diagram.getId(), JSON_B);
        assertThat(currentHash(diagram.getId())).isEqualTo(sha256(JSON_B));

        DiagramVersion version = versionService.createVersion(diagram.getId(), null, null, OWNER);
        assertThat(versionHash(version.id())).isEqualTo(sha256(JSON_B));
    }

    @Test
    void dataWrittenBeforeB7IsHashedInTheDatabaseWhenSnapshotted() {
        Diagram diagram = newDiagram(JSON_A);
        // Dòng ghi trước migration V7 chưa có hash
        jdbc.update("UPDATE diagrams SET content_hash = NULL WHERE id = ?", diagram.getId());

        DiagramVersion first = versionService.createVersion(diagram.getId(), null, null, OWNER);
        DiagramVersion second = versionService.createVersion(diagram.getId(), null, null, OWNER);

        byte[] databaseHash = jdbc.queryForObject(
                "SELECT sha256(convert_to(data::text, 'UTF8')) FROM diagrams WHERE id = ?", byte[].class,
                diagram.getId());
        assertThat(versionHash(first.id())).isEqualTo(databaseHash).isEqualTo(versionHash(second.id()));
        assertThat(contents(diagram.getId())).isEqualTo(1);
        assertThat(jsonOfVersion(diagram, first)).isEqualTo(storedJson(diagram.getId()));
        assertThat(currentHash(diagram.getId())).as("snapshot không ghi vào bảng diagrams").isNull();
    }

    @Test
    void identicalContentOfTwoDiagramsIsStoredOncePerDiagram() {
        Diagram one = newDiagram(JSON_A);
        Diagram two = newDiagram(JSON_A);

        versionService.createVersion(one.getId(), null, null, OWNER);
        versionService.createVersion(two.getId(), null, null, OWNER);

        assertThat(contents(one.getId())).isEqualTo(1);
        assertThat(contents(two.getId())).isEqualTo(1);
    }

    @Test
    void deletingADiagramDeletesItsVersionsAndContents() {
        Diagram diagram = newDiagram(JSON_A);
        DiagramVersion a = versionService.createVersion(diagram.getId(), null, null, OWNER);
        update(diagram.getId(), JSON_B);
        versionService.createVersion(diagram.getId(), null, null, OWNER);
        versionService.restore(diagram.getId(), a.id(), OWNER);

        diagramService.deleteDiagram(diagram.getId(), OWNER);

        assertThat(versions(diagram.getId())).isZero();
        assertThat(contents(diagram.getId())).isZero();
    }

    private Diagram newDiagram(String json) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Diagram created = diagramService.createDiagram(new Diagram(null, "B7 " + UUID.randomUUID(), DiagramType.ERD,
                null, 1, false, SEED_USER, SEED_USER, now, now));
        return update(created.getId(), json);
    }

    /** Ghi data mới qua repository (một UPDATE có điều kiện như PUT). */
    private Diagram update(UUID id, String json) {
        Diagram current = diagramRepository.findById(id).orElseThrow();
        current.setData(DiagramData.of(json));
        return diagramRepository.updateIfVersion(current, false).orElseThrow();
    }

    private String jsonOfVersion(Diagram diagram, DiagramVersion version) {
        return versionService.getVersion(diagram.getId(), version.id(), OWNER).data().json();
    }

    private String storedJson(UUID diagramId) {
        return jdbc.queryForObject("SELECT data::text FROM diagrams WHERE id = ?", String.class, diagramId);
    }

    private int contents(UUID diagramId) {
        return jdbc.queryForObject("SELECT count(*) FROM diagram_contents WHERE diagram_id = ?", Integer.class,
                diagramId);
    }

    private int versions(UUID diagramId) {
        return jdbc.queryForObject("SELECT count(*) FROM diagram_versions WHERE diagram_id = ?", Integer.class,
                diagramId);
    }

    private byte[] currentHash(UUID diagramId) {
        return jdbc.queryForObject("SELECT content_hash FROM diagrams WHERE id = ?", byte[].class, diagramId);
    }

    private byte[] versionHash(UUID versionId) {
        return jdbc.queryForObject("SELECT content_hash FROM diagram_versions WHERE id = ?", byte[].class, versionId);
    }

    private static byte[] sha256(String json) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
    }
}
