package com.diagramio.domain.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.GoneException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class CollaborationServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final DiagramData DATA = DiagramData.fromStorage(
            "{\"nodes\": [{\"id\": \"n1\"}, {\"id\": \"n2\"}], \"edges\": [{\"id\": \"e1\", \"source\": \"n1\", "
                    + "\"target\": \"n2\"}]}");

    private final DiagramRepository diagrams = mock(DiagramRepository.class);
    private final DiagramOperationLog log = mock(DiagramOperationLog.class);
    private final RecordingTransactions transactions = new RecordingTransactions();
    private final List<DiagramEvent> published = new ArrayList<>();
    /** Sự kiện chỉ được phát khi không còn transaction nào đang chạy (sau commit). */
    private final DiagramEventPublisher publisher = event -> {
        assertThat(transactions.active).as("published inside a transaction").isFalse();
        published.add(event);
    };
    private final CollaborationService service = new CollaborationService(diagrams, log, transactions, publisher,
            Clock.fixed(NOW, ZoneOffset.UTC), 500);

    private final UUID ownerId = UUID.randomUUID();
    private final UUID diagramId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        stubDiagram(false, 7);
        when(diagrams.updateIfVersion(any(), anyBoolean())).thenAnswer(inv -> {
            Diagram written = inv.getArgument(0);
            return Optional.of(new Diagram(written.getId(), written.getTitle(), written.getDiagramType(),
                    written.getData(), written.getVersion() + 1, written.isPublic(), written.getOwnerId(),
                    written.getUpdatedBy(), written.getCreatedAt(), written.getUpdatedAt()));
        });
    }

    @Test
    void ownerAppliesABatchInOneTransactionThenTheEventIsPublished() throws Exception {
        CollaborationService.OperationsResult result = service.applyOperations(diagramId, 7, ops("""
                [{"op":"node.update","id":"n1","set":{"x":5}},
                 {"op":"node.remove","id":"gone"}]"""), "tab-1", Caller.user(ownerId));

        assertThat(result.version()).isEqualTo(8);
        assertThat(result.applied()).containsExactly(0);
        assertThat(result.rejected()).singleElement().satisfies(r -> assertThat(r.index()).isEqualTo(1));
        assertThat(transactions.count).isEqualTo(1);

        InOrder order = inOrder(diagrams, log);
        order.verify(diagrams).lockAccessInfo(diagramId);
        order.verify(diagrams).findById(diagramId);
        ArgumentCaptor<Diagram> written = ArgumentCaptor.forClass(Diagram.class);
        order.verify(diagrams).updateIfVersion(written.capture(), eq(false));
        ArgumentCaptor<OperationBatch> batch = ArgumentCaptor.forClass(OperationBatch.class);
        order.verify(log).append(eq(diagramId), eq(8), batch.capture(), eq(ownerId), eq("tab-1"), eq(NOW), eq(500));
        assertThat(written.getValue().getVersion()).isEqualTo(7);
        assertThat(written.getValue().getData().json()).contains("\"x\":5");
        assertThat(written.getValue().getUpdatedBy()).isEqualTo(ownerId);
        // Chỉ thao tác đã áp được ghi và phát
        assertThat(batch.getValue().json()).isEqualTo("[{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"x\":5}}]");
        assertThat(published).containsExactly(new OperationsApplied(diagramId, 8, batch.getValue(), ownerId, "tab-1"));
    }

    @Test
    void olderBaseVersionIsStillAppliedToTheLatestContent() throws Exception {
        CollaborationService.OperationsResult result = service.applyOperations(diagramId, 3,
                ops("[{\"op\":\"node.add\",\"node\":{\"id\":\"n3\"}}]"), null, Caller.user(ownerId));

        assertThat(result.version()).isEqualTo(8);
        assertThat(published).hasSize(1);
    }

    @Test
    void baseVersionAheadOfTheDiagramIsAConflict() throws Exception {
        assertThatThrownBy(() -> service.applyOperations(diagramId, 8,
                ops("[{\"op\":\"node.remove\",\"id\":\"n1\"}]"), null, Caller.user(ownerId)))
                .isInstanceOf(OptimisticLockConflictException.class);
        verify(diagrams, never()).updateIfVersion(any(), anyBoolean());
        assertThat(published).isEmpty();
    }

    @Test
    void nothingAppliedWritesNothingAndPublishesNothing() throws Exception {
        CollaborationService.OperationsResult result = service.applyOperations(diagramId, 7,
                ops("[{\"op\":\"node.remove\",\"id\":\"gone\"}]"), null, Caller.user(ownerId));

        assertThat(result.version()).isEqualTo(7);
        assertThat(result.applied()).isEmpty();
        verify(diagrams, never()).updateIfVersion(any(), anyBoolean());
        verify(log, never()).append(any(), anyInt(), any(), any(), any(), any(), anyInt());
        assertThat(published).isEmpty();
    }

    @Test
    void editLinkCanApplyAndIsRecordedWithoutAUser() throws Exception {
        service.applyOperations(diagramId, 7, ops("[{\"op\":\"node.remove\",\"id\":\"n2\"}]"), null,
                Caller.shareToken(diagramId, ShareRole.EDIT));

        verify(log).append(eq(diagramId), eq(8), any(), eq(null), eq(null), eq(NOW), eq(500));
        assertThat(published).singleElement().isInstanceOfSatisfying(OperationsApplied.class,
                event -> assertThat(event.actorId()).isNull());
    }

    @Test
    void viewLinkStrangerAndAnonymousCannotApply() throws Exception {
        JsonNode batch = ops("[{\"op\":\"node.remove\",\"id\":\"n1\"}]");

        assertThatThrownBy(() -> service.applyOperations(diagramId, 7, batch, null,
                Caller.shareToken(diagramId, ShareRole.VIEW))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.applyOperations(diagramId, 7, batch, null, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.applyOperations(diagramId, 7, batch, null, Caller.anonymous()))
                .isInstanceOf(UnauthorizedException.class);
        verify(diagrams, never()).findById(any());
        assertThat(published).isEmpty();
    }

    @Test
    void malformedRequestsAreRejectedBeforeAnyTransaction() throws Exception {
        JsonNode valid = ops("[{\"op\":\"node.remove\",\"id\":\"n1\"}]");
        Caller owner = Caller.user(ownerId);

        assertThatThrownBy(() -> service.applyOperations(diagramId, null, valid, null, owner))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> service.applyOperations(diagramId, 0, valid, null, owner))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> service.applyOperations(diagramId, 7, valid, "x".repeat(65), owner))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> service.applyOperations(diagramId, 7, ops("[{\"op\":\"node.fly\"}]"), null, owner))
                .isInstanceOf(InvalidInputException.class);
        assertThat(transactions.count).isZero();
    }

    @Test
    void largeBatchIsLoggedButTheEventCarriesNoOperations() throws Exception {
        String label = "l".repeat(CollaborationService.MAX_EVENT_OPS_BYTES);
        service.applyOperations(diagramId, 7, ops("[{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"label\":\""
                + label + "\"}}]"), null, Caller.user(ownerId));

        verify(log).append(eq(diagramId), eq(8), any(), any(), any(), any(), anyInt());
        assertThat(published).singleElement().isInstanceOfSatisfying(OperationsApplied.class,
                event -> assertThat(event.ops()).isNull());
    }

    // ---------- operationsSince ----------

    @Test
    void operationsSinceReturnsContiguousBatchesUpToTheCurrentVersion() {
        when(log.findSince(diagramId, 5, CollaborationService.MAX_HISTORY_BYTES))
                .thenReturn(Optional.of(new DiagramOperationLog.History(7, List.of(entry(6), entry(7)))));

        DiagramOperationLog.History history = service.operationsSince(diagramId, 5, Caller.user(ownerId));

        assertThat(history.entries()).extracting(DiagramOperationLog.Entry::version).containsExactly(6, 7);
    }

    @Test
    void operationsSinceTheCurrentVersionIsEmpty() {
        when(log.findSince(diagramId, 7, CollaborationService.MAX_HISTORY_BYTES))
                .thenReturn(Optional.of(new DiagramOperationLog.History(7, List.of())));

        assertThat(service.operationsSince(diagramId, 7, Caller.user(ownerId)).entries()).isEmpty();
    }

    @Test
    void aVersionWithoutBatchMeansTheClientMustReload() {
        // Version 6 do PUT hay khôi phục tạo ra (không có lô), hoặc lô đã bị xóa khỏi nhật ký
        when(log.findSince(diagramId, 4, CollaborationService.MAX_HISTORY_BYTES))
                .thenReturn(Optional.of(new DiagramOperationLog.History(7, List.of(entry(5), entry(7)))));
        // Nhật ký dừng trước version hiện tại (giới hạn byte, hay version cuối là PUT)
        when(log.findSince(diagramId, 5, CollaborationService.MAX_HISTORY_BYTES))
                .thenReturn(Optional.of(new DiagramOperationLog.History(7, List.of(entry(6)))));

        assertThatThrownBy(() -> service.operationsSince(diagramId, 4, Caller.user(ownerId)))
                .isInstanceOf(GoneException.class);
        assertThatThrownBy(() -> service.operationsSince(diagramId, 5, Caller.user(ownerId)))
                .isInstanceOf(GoneException.class);
    }

    @Test
    void operationsSinceChecksViewAndInput() {
        when(log.findSince(any(), anyInt(), anyInt()))
                .thenReturn(Optional.of(new DiagramOperationLog.History(7, List.of())));

        assertThatThrownBy(() -> service.operationsSince(diagramId, 3, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.operationsSince(diagramId, -1, Caller.user(ownerId)))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> service.operationsSince(diagramId, 8, Caller.user(ownerId)))
                .isInstanceOf(InvalidInputException.class);
        assertThat(service.operationsSince(diagramId, 7, Caller.shareToken(diagramId, ShareRole.VIEW)).entries())
                .isEmpty();
        when(diagrams.findAccessInfo(diagramId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.operationsSince(diagramId, 3, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
    }

    // ---------- subscribers ----------

    @Test
    void subscriberAccessReadsTheDatabaseWhenTheQuickReadIsOlderThanTheEvent() {
        DiagramAccessInfo stale = new DiagramAccessInfo(diagramId, ownerId, true, 7);
        DiagramAccessInfo fresh = new DiagramAccessInfo(diagramId, ownerId, false, 8);
        // Đọc nhanh (cache) còn trả bản cũ; đọc trong transaction thấy bản mới
        when(diagrams.findAccessInfo(diagramId)).thenReturn(Optional.of(stale), Optional.of(stale),
                Optional.of(fresh));

        assertThat(service.subscriberAccess(diagramId, 7)).contains(stale);
        assertThat(transactions.count).isZero();
        assertThat(service.subscriberAccess(diagramId, 8)).contains(fresh);
        assertThat(transactions.count).isEqualTo(1);
    }

    @Test
    void subscribersNeedView() {
        DiagramAccessInfo privateDiagram = new DiagramAccessInfo(diagramId, ownerId, false, 7);

        service.checkSubscriber(privateDiagram, Caller.shareToken(diagramId, ShareRole.VIEW));
        service.requireSubscriber(diagramId, Caller.user(ownerId));
        assertThatThrownBy(() -> service.checkSubscriber(privateDiagram, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.requireSubscriber(diagramId, Caller.shareToken(UUID.randomUUID(),
                ShareRole.EDIT))).isInstanceOf(UnauthorizedException.class);
    }

    private DiagramOperationLog.Entry entry(int version) {
        return new DiagramOperationLog.Entry(version, OperationBatch.fromStorage("[]"), ownerId, null, NOW);
    }

    private void stubDiagram(boolean isPublic, int version) {
        DiagramAccessInfo info = new DiagramAccessInfo(diagramId, ownerId, isPublic, version);
        when(diagrams.findAccessInfo(diagramId)).thenReturn(Optional.of(info));
        when(diagrams.lockAccessInfo(diagramId)).thenReturn(Optional.of(info));
        when(diagrams.findById(diagramId)).thenReturn(Optional.of(new Diagram(diagramId, "ERD", DiagramType.ERD, DATA,
                version, isPublic, ownerId, ownerId, NOW.minusSeconds(60), NOW.minusSeconds(60))));
    }

    private static JsonNode ops(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    private static final class RecordingTransactions implements TransactionRunner {
        int count;
        boolean active;

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            count++;
            active = true;
            try {
                return work.get();
            } finally {
                active = false;
            }
        }
    }
}
