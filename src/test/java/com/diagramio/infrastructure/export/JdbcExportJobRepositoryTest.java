package com.diagramio.infrastructure.export;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.TestDatabase;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.export.ClaimedExport;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportJob;
import com.diagramio.domain.export.ExportStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Hàng đợi xuất trên PostgreSQL thật (B6): mỗi thao tác tự commit như khi chạy thật, nên kiểm tra được nhiều worker
 * cùng lấy việc (SKIP LOCKED), lấy lại job khi hết hạn giữ việc, chặn kết quả của worker đã mất việc, và NOTIFY.
 */
@Testcontainers(disabledWithoutDocker = true)
class JdbcExportJobRepositoryTest {

    private static final UUID SAMPLE_USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestDatabase.POSTGRES_IMAGE);

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private JdbcExportJobRepository jobs;
    private UUID diagramId;

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load()
                .migrate();
        dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM export_jobs");
        jobs = new JdbcExportJobRepository(new NamedParameterJdbcTemplate(dataSource));
        diagramId = insertDiagram("Shop ERD", "{\"nodes\": [{\"id\": \"a\"}], \"edges\": []}", 3);
    }

    @Test
    void createCopiesTheDiagramAsItIsAtThatMoment() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        ExportJob job = jobs.create(UUID.randomUUID(), diagramId, ExportFormat.PNG, SAMPLE_USER, now).orElseThrow();
        jdbc.update("UPDATE diagrams SET data = '{\"nodes\": [], \"edges\": []}', version = 4, title = 'Renamed'"
                + " WHERE id = ?", diagramId);

        assertThat(job.status()).isEqualTo(ExportStatus.QUEUED);
        assertThat(job.diagramVersion()).isEqualTo(3);
        assertThat(job.title()).isEqualTo("Shop ERD");
        assertThat(job.format()).isEqualTo(ExportFormat.PNG);
        assertThat(job.attempts()).isZero();
        assertThat(job.createdAt()).isEqualTo(now);
        // Worker vẽ nội dung lúc yêu cầu, không phải nội dung đã đổi sau đó
        ClaimedExport claimed = jobs.claimNext(LEASE).orElseThrow();
        assertThat(claimed.source().version()).isEqualTo(3);
        assertThat(claimed.source().title()).isEqualTo("Shop ERD");
        assertThat(claimed.source().diagramType()).isEqualTo(DiagramType.ERD);
        assertThat(JSON.readTree(claimed.source().data().json()))
                .isEqualTo(JSON.readTree("{\"nodes\": [{\"id\": \"a\"}], \"edges\": []}"));
    }

    @Test
    void createForAMissingDiagramIsEmpty() {
        assertThat(jobs.create(UUID.randomUUID(), UUID.randomUUID(), ExportFormat.SVG, SAMPLE_USER, Instant.now()))
                .isEmpty();
    }

    @Test
    void pendingJobsAreCountedPerRequesterAndPerDiagramForLinkHolders() {
        create(SAMPLE_USER);
        create(SAMPLE_USER);
        create(null);
        UUID otherDiagram = insertDiagram("Other", "{\"nodes\": [], \"edges\": []}", 1);
        jobs.create(UUID.randomUUID(), otherDiagram, ExportFormat.SVG, null, Instant.now());

        assertThat(jobs.countPending(SAMPLE_USER, diagramId)).isEqualTo(2);
        assertThat(jobs.countPending(null, diagramId)).isEqualTo(1);

        // Job đã xong không còn bị đếm
        ClaimedExport claimed = jobs.claimNext(LEASE).orElseThrow();
        jobs.complete(claimed.jobId(), claimed.attempt(), new byte[]{1});
        assertThat(jobs.countPending(SAMPLE_USER, diagramId)).isEqualTo(1);
    }

    @Test
    void claimTakesTheOldestJobAndLeasesIt() {
        Instant t0 = Instant.now().minusSeconds(10);
        UUID older = jobs.create(UUID.randomUUID(), diagramId, ExportFormat.PNG, SAMPLE_USER, t0).orElseThrow().id();
        jobs.create(UUID.randomUUID(), diagramId, ExportFormat.PNG, SAMPLE_USER, t0.plusSeconds(1));

        ClaimedExport claimed = jobs.claimNext(LEASE).orElseThrow();

        assertThat(claimed.jobId()).isEqualTo(older);
        assertThat(claimed.attempt()).isEqualTo(1);
        ExportJob job = jobs.findById(older).orElseThrow();
        assertThat(job.status()).isEqualTo(ExportStatus.RUNNING);
        assertThat(job.startedAt()).isNotNull();
        Double leaseSeconds = jdbc.queryForObject("SELECT extract(epoch FROM locked_until - now()) FROM export_jobs"
                + " WHERE id = ?", Double.class, older);
        assertThat(leaseSeconds).isBetween(55.0, 60.5);
    }

    @Test
    void concurrentWorkersNeverClaimTheSameJob() throws Exception {
        for (int i = 0; i < 40; i++) {
            create(SAMPLE_USER);
        }
        ConcurrentLinkedQueue<UUID> claimed = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> workers = new ArrayList<>();
            for (int w = 0; w < 8; w++) {
                workers.add(pool.submit(() -> {
                    start.await();
                    Optional<ClaimedExport> next;
                    while ((next = jobs.claimNext(LEASE)).isPresent()) {
                        claimed.add(next.get().jobId());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> worker : workers) {
                worker.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        Set<UUID> unique = new HashSet<>(claimed);
        assertThat(claimed).hasSize(40);
        assertThat(unique).hasSize(40);
    }

    @Test
    void jobWhoseLeaseExpiredIsTakenOverAndTheOldWorkersResultIgnored() throws Exception {
        UUID id = create(SAMPLE_USER);
        ClaimedExport first = jobs.claimNext(Duration.ofMillis(200)).orElseThrow();
        assertThat(jobs.claimNext(LEASE)).as("still leased").isEmpty();

        Thread.sleep(400);
        ClaimedExport second = jobs.claimNext(LEASE).orElseThrow();

        assertThat(second.jobId()).isEqualTo(id);
        assertThat(second.attempt()).isEqualTo(2);
        // Worker cũ (chậm, hoặc bị coi là đã chết) không ghi đè được
        assertThat(jobs.complete(id, first.attempt(), new byte[]{1})).isFalse();
        assertThat(jobs.fail(id, first.attempt(), "late", false)).isFalse();
        assertThat(jobs.complete(id, second.attempt(), new byte[]{2})).isTrue();
        assertThat(jobs.findResult(id)).hasValueSatisfying(result -> assertThat(result).containsExactly(2));
        assertThat(jobs.findById(id).orElseThrow().status()).isEqualTo(ExportStatus.DONE);
    }

    @Test
    void retryPutsTheJobBackAndAFinalFailureStopsIt() {
        UUID id = create(SAMPLE_USER);
        ClaimedExport first = jobs.claimNext(LEASE).orElseThrow();

        assertThat(jobs.fail(id, first.attempt(), "boom", true)).isTrue();
        ExportJob queued = jobs.findById(id).orElseThrow();
        assertThat(queued.status()).isEqualTo(ExportStatus.QUEUED);
        assertThat(queued.error()).isEqualTo("boom");
        assertThat(queued.finishedAt()).isNull();

        ClaimedExport second = jobs.claimNext(LEASE).orElseThrow();
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(jobs.fail(id, second.attempt(), "boom again", false)).isTrue();
        ExportJob failed = jobs.findById(id).orElseThrow();
        assertThat(failed.status()).isEqualTo(ExportStatus.FAILED);
        assertThat(failed.finishedAt()).isNotNull();
        assertThat(jobs.claimNext(LEASE)).isEmpty();
        assertThat(jobs.findResult(id)).isEmpty();
    }

    @Test
    void resultIsReadableOnlyOnceDone() {
        UUID id = create(SAMPLE_USER);
        assertThat(jobs.findResult(id)).isEmpty();
        ClaimedExport claimed = jobs.claimNext(LEASE).orElseThrow();
        assertThat(jobs.findResult(id)).isEmpty();

        jobs.complete(id, claimed.attempt(), new byte[]{4, 5});

        assertThat(jobs.findResult(id)).hasValueSatisfying(result -> assertThat(result).containsExactly(4, 5));
        assertThat(jobs.findById(id).orElseThrow().finishedAt()).isNotNull();
    }

    @Test
    void oldJobsAreDeletedAndSoAreTheJobsOfADeletedDiagram() {
        UUID old = jobs.create(UUID.randomUUID(), diagramId, ExportFormat.PNG, SAMPLE_USER,
                Instant.now().minus(Duration.ofHours(25))).orElseThrow().id();
        UUID recent = create(SAMPLE_USER);

        assertThat(jobs.deleteCreatedBefore(Instant.now().minus(Duration.ofHours(24)))).isEqualTo(1);
        assertThat(jobs.findById(old)).isEmpty();
        assertThat(jobs.findById(recent)).isPresent();

        jdbc.update("DELETE FROM diagrams WHERE id = ?", diagramId);
        assertThat(jobs.findById(recent)).isEmpty();
    }

    @Test
    void queuedJobsWakeListenersAndOtherChangesDoNot() throws Exception {
        try (Connection listener = dataSource.getConnection(); Statement statement = listener.createStatement()) {
            statement.execute("LISTEN export_jobs");
            PGConnection pg = listener.unwrap(PGConnection.class);

            UUID id = create(SAMPLE_USER);
            assertThat(payloads(pg)).containsExactly(id.toString());

            ClaimedExport claimed = jobs.claimNext(LEASE).orElseThrow();
            assertThat(payloads(pg)).as("claiming is not news").isEmpty();
            jobs.fail(id, claimed.attempt(), "retry", true);
            assertThat(payloads(pg)).as("back in the queue").containsExactly(id.toString());
            ClaimedExport again = jobs.claimNext(LEASE).orElseThrow();
            jobs.complete(id, again.attempt(), new byte[]{1});
            assertThat(payloads(pg)).isEmpty();
        }
    }

    private static List<String> payloads(PGConnection pg) throws Exception {
        List<String> payloads = new ArrayList<>();
        PGNotification[] notifications = pg.getNotifications(500);
        if (notifications != null) {
            for (PGNotification notification : notifications) {
                payloads.add(notification.getParameter());
            }
        }
        return payloads;
    }

    private UUID create(UUID requestedBy) {
        return jobs.create(UUID.randomUUID(), diagramId, ExportFormat.PNG, requestedBy, Instant.now()).orElseThrow()
                .id();
    }

    private static UUID insertDiagram(String title, String data, int version) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO diagrams (id, title, diagram_type, data, content_hash, version, owner_id) VALUES (?, ?,"
                + " 'ERD', CAST(? AS jsonb), sha256(convert_to(?, 'UTF8')), ?, ?)", id, title, data, data, version,
                SAMPLE_USER);
        return id;
    }
}
