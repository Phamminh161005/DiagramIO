package com.diagramio.domain.collab;

/**
 * Cổng phát {@link DiagramEvent} tới các instance và client đang theo dõi sơ đồ (B8). Domain service gọi nó SAU khi
 * thay đổi đã commit (AGENTS.md: tác dụng phụ ngoài CSDL chạy sau commit).
 *
 * <p>Cài đặt không bao giờ ném lỗi hay chặn request lâu vì không gửi được: sự kiện mất thì client bắt kịp bằng
 * version ({@code ops?since=}, tải lại sơ đồ).
 */
@FunctionalInterface
public interface DiagramEventPublisher {

    /** Không phát gì (test, tiến trình không phục vụ client). */
    DiagramEventPublisher NONE = event -> { };

    void publish(DiagramEvent event);
}
