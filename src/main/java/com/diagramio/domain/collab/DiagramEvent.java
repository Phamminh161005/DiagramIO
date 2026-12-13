package com.diagramio.domain.collab;

import java.util.UUID;

/**
 * Thay đổi của một sơ đồ mà người đang mở nó cần biết (B8, ADR-0010). Được phát SAU commit, qua
 * {@link DiagramEventPublisher}. Cài đặt giao các sự kiện có version của một sơ đồ theo thứ tự version (sự kiện tới
 * sớm chờ version trước nó một lúc ngắn), nhưng sự kiện vẫn có thể tới chậm hoặc mất (Redis lỗi, hàng đợi đầy, chờ quá
 * hạn), nên client luôn dựa vào {@code version}: sự kiện thao tác version {@code v} áp lên trạng thái {@code v - 1};
 * thấy hụt version thì gọi {@code GET /diagrams/{id}/ops?since=} hoặc tải lại sơ đồ.
 */
public sealed interface DiagramEvent {

    UUID diagramId();

    /**
     * Một lần PATCH đã ghi: trạng thái {@code version} = trạng thái {@code version - 1} + {@code ops}. {@code ops} là
     * null khi lô quá lớn để gửi trong sự kiện ({@link CollaborationService#MAX_EVENT_OPS_BYTES}): client lấy nó bằng
     * {@code ops?since=}. {@code actorId} null nếu người sửa dùng link mà không đăng nhập; {@code clientId} do client
     * tự đặt để nhận ra thao tác của chính mình.
     */
    record OperationsApplied(UUID diagramId, int version, OperationBatch ops, UUID actorId, String clientId)
            implements DiagramEvent {
    }

    /** Nội dung bị thay cả (PUT, khôi phục phiên bản): client tải lại sơ đồ. */
    record ContentReplaced(UUID diagramId, int version) implements DiagramEvent {
    }

    /** Sơ đồ đã bị xóa. */
    record Deleted(UUID diagramId) implements DiagramEvent {
    }

    /**
     * Quyền truy cập qua link đã đổi (thu hồi, đổi vai trò). Không gửi tới client: mỗi instance kiểm tra lại ngay
     * các phiên đang theo dõi sơ đồ và đóng phiên không còn quyền.
     */
    record AccessChanged(UUID diagramId) implements DiagramEvent {
    }
}
