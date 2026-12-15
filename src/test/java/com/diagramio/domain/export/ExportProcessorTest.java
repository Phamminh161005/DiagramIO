package com.diagramio.domain.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExportProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(60);

    private final ExportJobRepository jobs = mock(ExportJobRepository.class);
    private final DiagramRenderer renderer = mock(DiagramRenderer.class);
    private final ExportProcessor processor = new ExportProcessor(jobs, renderer, LEASE, 3, Duration.ofHours(24),
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID jobId = UUID.randomUUID();
    private final ExportSource source = new ExportSource(UUID.randomUUID(), 4, "Shop ERD", DiagramType.ERD,
            DiagramData.EMPTY);

    @Test
    void emptyQueueDoesNothing() {
        when(jobs.claimNext(LEASE)).thenReturn(Optional.empty());

        assertThat(processor.processNext()).isFalse();
        verifyNoInteractions(renderer);
    }

    @Test
    void renderedJobIsCompletedUnderItsAttempt() {
        claim(2);
        when(renderer.render(ExportFormat.PNG, source)).thenReturn(new byte[]{7});
        when(jobs.complete(jobId, 2, new byte[]{7})).thenReturn(true);

        assertThat(processor.processNext()).isTrue();
        verify(jobs).complete(eq(jobId), eq(2), any());
        verify(jobs, never()).fail(any(), anyInt(), anyString(), anyBoolean());
    }

    @Test
    void failedRenderIsRetriedUntilTheLastAttempt() {
        claim(1);
        when(renderer.render(any(), any())).thenThrow(new IllegalArgumentException("bad data"));

        processor.processNext();

        verify(jobs).fail(jobId, 1, "bad data", true);
        verify(jobs, never()).complete(any(), anyInt(), any());
    }

    @Test
    void failureOnTheLastAttemptIsFinal() {
        claim(3);
        when(renderer.render(any(), any())).thenThrow(new IllegalStateException());

        processor.processNext();

        verify(jobs).fail(jobId, 3, "IllegalStateException", false);
    }

    @Test
    void jobReclaimedBeyondTheLimitFailsWithoutRendering() {
        // Lần thử thứ 3 bị bỏ dở (worker chết khi đang vẽ): lần lấy lại thứ 4 không vẽ nữa
        claim(4);

        assertThat(processor.processNext()).isTrue();

        verify(jobs).fail(jobId, 4, "Gave up after 3 attempts", false);
        verifyNoInteractions(renderer);
    }

    @Test
    void resultOfAWorkerThatLostItsLeaseIsIgnoredQuietly() {
        claim(1);
        when(renderer.render(any(), any())).thenReturn(new byte[]{1});
        when(jobs.complete(any(), anyInt(), any())).thenReturn(false);

        assertThat(processor.processNext()).isTrue();
        verify(jobs, never()).fail(any(), anyInt(), anyString(), anyBoolean());
    }

    @Test
    void longErrorMessagesAreCutToTheColumnSize() {
        claim(3);
        when(renderer.render(any(), any())).thenThrow(new IllegalStateException("x".repeat(2000)));

        processor.processNext();

        verify(jobs).fail(jobId, 3, "x".repeat(500), false);
    }

    @Test
    void cleanUpRemovesJobsOlderThanTheRetention() {
        when(jobs.deleteCreatedBefore(NOW.minus(Duration.ofHours(24)))).thenReturn(7);

        assertThat(processor.cleanUp()).isEqualTo(7);
    }

    private void claim(int attempt) {
        when(jobs.claimNext(LEASE)).thenReturn(Optional.of(new ClaimedExport(jobId, attempt, ExportFormat.PNG,
                source)));
    }
}
