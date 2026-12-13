package com.diagramio.domain.collab;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.collab.DiagramEditor.Rejection;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.GoneException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Cộng tác theo thao tác (B8, ADR-0010): sửa sơ đồ bằng một lô thao tác trên từng phần tử thay cho PUT cả nội dung,
 * bắt kịp các thao tác đã lỡ, và kiểm tra quyền của người theo dõi sơ đồ qua WebSocket.
 *
 * <p>Server là bộ sắp thứ tự duy nhất của mỗi sơ đồ: các PATCH cùng sơ đồ xếp hàng sau khóa dòng, mỗi lần áp lên bản
 * mới nhất và tăng version thêm 1. Vì vậy không có 409 khi hai người sửa hai phần tử khác nhau; sửa cùng một trường thì
 * lần áp sau thắng.
 */
public class CollaborationService {

    /** Số thao tác tối đa của một lần PATCH. */
    public static final int MAX_OPERATIONS = 1000;
    public static final int MAX_CLIENT_ID_LENGTH = 64;
    /** Lô lớn hơn chừng này không đi kèm sự kiện (khung WebSocket nhỏ, ổn định); client lấy bằng {@code ops?since=}. */
    public static final int MAX_EVENT_OPS_BYTES = 64 * 1024;
    /** Bắt kịp mà phải đọc nhiều hơn chừng này thì tải lại sơ đồ (tối đa 2 MB) rẻ hơn: 410. */
    public static final int MAX_HISTORY_BYTES = DiagramData.MAX_BYTES;

    private final DiagramRepository diagramRepository;
    private final DiagramAccess access;
    private final DiagramOperationLog operationLog;
    private final TransactionRunner transactionRunner;
    private final DiagramEventPublisher events;
    private final Clock clock;
    private final int keptBatches;

    /** @param keptBatches số lô gần nhất giữ lại cho mỗi sơ đồ trong nhật ký */
    public CollaborationService(DiagramRepository diagramRepository, DiagramOperationLog operationLog,
                                TransactionRunner transactionRunner, DiagramEventPublisher events, Clock clock,
                                int keptBatches) {
        if (keptBatches < 1) {
            throw new IllegalArgumentException("keptBatches must be positive");
        }
        this.diagramRepository = diagramRepository;
        this.access = new DiagramAccess(diagramRepository);
        this.operationLog = operationLog;
        this.transactionRunner = transactionRunner;
        this.events = events;
        this.clock = clock;
        this.keptBatches = keptBatches;
    }

    /** Kết quả một lần PATCH: version sau khi áp, chỉ số các thao tác đã áp và các thao tác bị từ chối. */
    public record OperationsResult(int version, List<Integer> applied, List<Rejection> rejected) {
    }

    /**
     * Áp lô thao tác {@code ops} (mảng JSON) lên bản mới nhất của sơ đồ. Quyền như PUT ({@code EDIT}).
     *
     * <p>{@code baseVersion} là version client đang thấy. Khác PUT, nó cũ hơn vẫn được áp (thao tác nhắm vào từng phần
     * tử, không ghi đè cả nội dung); nó chỉ cho client biết mình đã lỡ những version nào. Lớn hơn version hiện tại thì
     * client đang giữ trạng thái không có thật: 409.
     *
     * <p>Một transaction ngắn: khóa dòng sơ đồ (các PATCH cùng sơ đồ xếp hàng), đọc nội dung, áp, ghi nội dung mới qua
     * {@link DiagramRepository} (version + 1, hash nội dung), ghi lô vào nhật ký. Sự kiện được phát sau commit. Không
     * thao tác nào áp được thì không ghi gì, version giữ nguyên. Nội dung sau khi áp vượt 2 MB thì 400, không ghi gì.
     */
    public OperationsResult applyOperations(UUID diagramId, Integer baseVersion, JsonNode ops, String clientId,
                                            Caller caller) {
        if (baseVersion == null || baseVersion < 1) {
            throw new InvalidInputException("baseVersion must be a positive integer");
        }
        if (clientId != null && (clientId.isBlank() || clientId.length() > MAX_CLIENT_ID_LENGTH)) {
            throw new InvalidInputException("clientId must be 1 to " + MAX_CLIENT_ID_LENGTH + " characters");
        }
        List<DiagramOperation> operations = DiagramOperation.parseAll(ops, MAX_OPERATIONS);
        Applied outcome = transactionRunner.inTransaction(() -> {
            DiagramAccessInfo info = access.requireLocked(diagramId, caller, Permission.EDIT);
            if (baseVersion > info.version()) {
                throw new OptimisticLockConflictException(diagramId, baseVersion, info.version());
            }
            Diagram diagram = diagramRepository.findById(diagramId)
                    .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
            DiagramEditor.Result result = DiagramEditor.apply(diagram.getData(), operations);
            if (!result.changed()) {
                return new Applied(info.version(), result, null);
            }
            Instant now = clock.instant();
            diagram.replaceContent(result.data(), caller.userId(), now);
            // Dòng đã bị khóa nên version không thể đổi giữa chừng; rỗng ở đây là lỗi lập trình, không phải xung đột
            Diagram saved = diagramRepository.updateIfVersion(diagram, false)
                    .orElseThrow(() -> new ConflictException("Diagram changed while it was locked: " + diagramId));
            OperationBatch batch = OperationBatch.of(result.applied());
            operationLog.append(diagramId, saved.getVersion(), batch, caller.userId(), clientId, now, keptBatches);
            return new Applied(saved.getVersion(), result, batch);
        });
        if (outcome.batch() != null) {
            OperationBatch carried = outcome.batch().bytes() <= MAX_EVENT_OPS_BYTES ? outcome.batch() : null;
            events.publish(new OperationsApplied(diagramId, outcome.version(), carried, caller.userId(), clientId));
        }
        return new OperationsResult(outcome.version(), outcome.result().appliedIndexes(),
                outcome.result().rejected());
    }

    /**
     * Các lô thao tác sau version {@code since}, để client hụt sự kiện bắt kịp. Quyền {@code VIEW}.
     *
     * <p>410 khi không bắt kịp được bằng nhật ký: có version không do PATCH tạo ra (PUT, khôi phục), lô đã bị xóa khỏi
     * nhật ký, hoặc tổng dung lượng vượt {@link #MAX_HISTORY_BYTES}. Client khi đó tải lại sơ đồ. {@code since} bằng
     * version hiện tại thì trả danh sách rỗng.
     */
    public DiagramOperationLog.History operationsSince(UUID diagramId, Integer since, Caller caller) {
        if (since == null || since < 0) {
            throw new InvalidInputException("since must be a non-negative integer");
        }
        access.require(diagramId, caller, Permission.VIEW);
        DiagramOperationLog.History history = operationLog.findSince(diagramId, since, MAX_HISTORY_BYTES)
                .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
        int current = history.currentVersion();
        if (since > current) {
            throw new InvalidInputException("since must not be greater than the diagram version " + current);
        }
        int expected = since + 1;
        for (DiagramOperationLog.Entry entry : history.entries()) {
            if (entry.version() != expected) {
                break;
            }
            expected++;
        }
        if (expected != current + 1) {
            throw new GoneException("Operations after version " + since
                    + " are no longer available, reload the diagram (version " + current + ")");
        }
        return history;
    }

    /** Quyền theo dõi sơ đồ qua WebSocket (lúc SUBSCRIBE): như xem sơ đồ ({@code VIEW}). */
    public void requireSubscriber(UUID diagramId, Caller caller) {
        access.require(diagramId, caller, Permission.VIEW);
    }

    /**
     * Thông tin quyền của sơ đồ để kiểm tra lại các phiên đang theo dõi, không cũ hơn {@code atLeastVersion}: thông tin
     * đọc nhanh (có thể chậm hơn CSDL) mà cũ hơn thì đọc lại trong một transaction, nơi repository luôn đọc trạng thái
     * đã commit mới nhất. Rỗng nếu sơ đồ không còn.
     */
    public Optional<DiagramAccessInfo> subscriberAccess(UUID diagramId, int atLeastVersion) {
        Optional<DiagramAccessInfo> info = diagramRepository.findAccessInfo(diagramId);
        if (info.isPresent() && info.get().version() >= atLeastVersion) {
            return info;
        }
        return transactionRunner.inTransaction(() -> diagramRepository.findAccessInfo(diagramId));
    }

    /** Người gọi còn được theo dõi sơ đồ ({@code VIEW}) không; không thì ném lỗi quyền như mọi endpoint (401/403). */
    public void checkSubscriber(DiagramAccessInfo diagram, Caller caller) {
        access.check(diagram, caller, Permission.VIEW);
    }

    private record Applied(int version, DiagramEditor.Result result, OperationBatch batch) {
    }
}
