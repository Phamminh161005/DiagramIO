package com.diagramio.domain.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.TooManyRequestsException;
import com.diagramio.domain.exception.UnauthorizedException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExportServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");
    private static final DiagramData DATA = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"a\"}], \"edges\": []}");

    private final DiagramRepository diagrams = mock(DiagramRepository.class);
    private final ExportJobRepository jobs = mock(ExportJobRepository.class);
    private final DiagramRenderer renderer = mock(DiagramRenderer.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ExportService async = new ExportService(diagrams, jobs, renderer, true, 5, clock);
    private final ExportService sync = new ExportService(diagrams, jobs, renderer, false, 5, clock);

    private final UUID ownerId = UUID.randomUUID();
    private final UUID diagramId = UUID.randomUUID();
    private final UUID jobId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        stubDiagram(false);
        when(jobs.create(any(), eq(diagramId), any(), any(), any())).thenAnswer(inv -> Optional.of(
                job(inv.getArgument(0), ExportStatus.QUEUED, inv.getArgument(2))));
    }

    // ---------- request ----------

    @Test
    void ownerQueuesAJobStampedWithTheClock() {
        ExportJob job = async.request(diagramId, Caller.user(ownerId), ExportFormat.PNG);

        assertThat(job.status()).isEqualTo(ExportStatus.QUEUED);
        verify(jobs).create(any(), eq(diagramId), eq(ExportFormat.PNG), eq(ownerId), eq(NOW));
    }

    @Test
    void linkHoldersCanExportAndTheirPendingJobsAreCountedPerDiagram() {
        async.request(diagramId, Caller.shareToken(diagramId, ShareRole.VIEW), ExportFormat.SVG);

        verify(jobs).countPending(null, diagramId);
        verify(jobs).create(any(), eq(diagramId), eq(ExportFormat.SVG), isNull(), eq(NOW));
    }

    @Test
    void anonymousVisitorsOfAPublicDiagramMustSignInToExport() {
        stubDiagram(true);

        assertThatThrownBy(() -> async.request(diagramId, Caller.anonymous(), ExportFormat.PNG))
                .isInstanceOf(UnauthorizedException.class);
        verify(jobs, never()).create(any(), any(), any(), any(), any());
    }

    @Test
    void signedInUsersCanExportAPublicDiagramButNotAPrivateOne() {
        UUID stranger = UUID.randomUUID();
        assertThatThrownBy(() -> async.request(diagramId, Caller.user(stranger), ExportFormat.PNG))
                .isInstanceOf(ForbiddenException.class);

        stubDiagram(true);
        async.request(diagramId, Caller.user(stranger), ExportFormat.PNG);
        verify(jobs).create(any(), eq(diagramId), eq(ExportFormat.PNG), eq(stranger), eq(NOW));
    }

    @Test
    void tooManyPendingJobsAre429WithoutQueueingMore() {
        when(jobs.countPending(ownerId, diagramId)).thenReturn(5);

        assertThatThrownBy(() -> async.request(diagramId, Caller.user(ownerId), ExportFormat.PNG))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        e -> assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(5)));
        verify(jobs, never()).create(any(), any(), any(), any(), any());
    }

    @Test
    void diagramDeletedBetweenTheCheckAndTheInsertIs404() {
        when(jobs.create(any(), eq(diagramId), any(), any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> async.request(diagramId, Caller.user(ownerId), ExportFormat.PNG))
                .isInstanceOf(DiagramNotFoundException.class);
    }

    @Test
    void unknownFormatIs400() {
        assertThatThrownBy(() -> ExportFormat.parse("gif")).isInstanceOf(InvalidInputException.class);
        assertThat(ExportFormat.parse(" PNG ")).isEqualTo(ExportFormat.PNG);
    }

    // ---------- status, file ----------

    @Test
    void statusRechecksAccessOnTheJobsDiagram() {
        when(jobs.findById(jobId)).thenReturn(Optional.of(job(jobId, ExportStatus.RUNNING, ExportFormat.PNG)));

        assertThat(async.status(jobId, Caller.user(ownerId)).status()).isEqualTo(ExportStatus.RUNNING);
        // Link của sơ đồ khác, hay người lạ, không đọc được job
        assertThatThrownBy(() -> async.status(jobId, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> async.status(jobId, Caller.shareToken(UUID.randomUUID(), ShareRole.EDIT)))
                .isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void unknownJobIs404() {
        when(jobs.findById(jobId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> async.status(jobId, Caller.user(ownerId))).isInstanceOf(NotFoundException.class);
    }

    @Test
    void fileIsServedOnlyOnceTheJobIsDone() {
        when(jobs.findById(jobId)).thenReturn(Optional.of(job(jobId, ExportStatus.QUEUED, ExportFormat.PNG)));
        assertThatThrownBy(() -> async.file(jobId, Caller.user(ownerId)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("not finished");

        when(jobs.findById(jobId)).thenReturn(Optional.of(new ExportJob(jobId, diagramId, 4, "Shop ERD",
                ExportFormat.PNG, ExportStatus.FAILED, 3, "boom", NOW, NOW, NOW)));
        assertThatThrownBy(() -> async.file(jobId, Caller.user(ownerId)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("boom");

        when(jobs.findById(jobId)).thenReturn(Optional.of(job(jobId, ExportStatus.DONE, ExportFormat.PNG)));
        when(jobs.findResult(jobId)).thenReturn(Optional.of(new byte[]{1, 2, 3}));
        ExportFile file = async.file(jobId, Caller.user(ownerId));
        assertThat(file.content()).containsExactly(1, 2, 3);
        assertThat(file.fileName()).isEqualTo("Shop-ERD-v4.png");
        assertThat(file.format()).isEqualTo(ExportFormat.PNG);
    }

    // ---------- modes ----------

    @Test
    void eachModeTurnsTheOtherOff() {
        assertThatThrownBy(() -> sync.request(diagramId, Caller.user(ownerId), ExportFormat.PNG))
                .isInstanceOf(NotFoundException.class).hasMessageContaining("Asynchronous export is turned off");
        assertThatThrownBy(() -> sync.status(jobId, Caller.user(ownerId))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> async.exportNow(diagramId, Caller.user(ownerId), ExportFormat.PNG))
                .isInstanceOf(NotFoundException.class).hasMessageContaining("Synchronous export is turned off");
        verifyNoInteractions(jobs, renderer);
    }

    @Test
    void syncModeRendersTheCurrentDiagramInTheRequest() {
        when(renderer.render(eq(ExportFormat.SVG), any())).thenReturn(new byte[]{9});

        ExportFile file = sync.exportNow(diagramId, Caller.user(ownerId), ExportFormat.SVG);

        assertThat(file.content()).containsExactly(9);
        assertThat(file.fileName()).isEqualTo("Shop-ERD-v4.svg");
        verify(renderer).render(ExportFormat.SVG, new ExportSource(diagramId, 4, "Shop ERD", DiagramType.ERD, DATA));
    }

    @Test
    void fileNamesKeepLettersAndDropPathCharacters() {
        assertThat(ExportFile.fileName("../Sơ đồ / cơ sở dữ liệu", 2, ExportFormat.PDF))
                .isEqualTo("Sơ-đồ-cơ-sở-dữ-liệu-v2.pdf");
        assertThat(ExportFile.fileName("///", 1, ExportFormat.JSON)).isEqualTo("diagram-v1.json");
        assertThat(ExportFile.fileName("x".repeat(300), 1, ExportFormat.SVG)).hasSize(80 + "-v1.svg".length());
    }

    private void stubDiagram(boolean isPublic) {
        DiagramAccessInfo info = new DiagramAccessInfo(diagramId, ownerId, isPublic, 4);
        when(diagrams.findAccessInfo(diagramId)).thenReturn(Optional.of(info));
        when(diagrams.findById(diagramId)).thenReturn(Optional.of(new Diagram(diagramId, "Shop ERD", DiagramType.ERD,
                DATA, 4, isPublic, ownerId, ownerId, NOW, NOW)));
    }

    private ExportJob job(UUID id, ExportStatus status, ExportFormat format) {
        return new ExportJob(id, diagramId, 4, "Shop ERD", format, status, 0, null, NOW, null, null);
    }
}
