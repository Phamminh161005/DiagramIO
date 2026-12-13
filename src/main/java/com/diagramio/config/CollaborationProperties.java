package com.diagramio.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Cộng tác theo thao tác (B8, ADR-0010), tiền tố {@code diagramio.collab}.
 *
 * @param keptBatches      số lô thao tác gần nhất giữ trong {@code diagram_ops} cho mỗi sơ đồ; client lỡ nhiều hơn
 *                         thì tải lại sơ đồ (410)
 * @param eventQueue       số sự kiện tối đa chờ giao tới các phiên WebSocket của một instance; đầy thì bỏ (client bắt
 *                         kịp bằng version)
 * @param reorderWait      thời gian lâu nhất một sự kiện tới sớm (thiếu version trước, thường vì version đó còn trên
 *                         đường qua Redis từ instance khác) được giữ lại để các phiên nhận đúng thứ tự version; hết hạn
 *                         thì giao tiếp và client bắt kịp. 0: giao theo thứ tự nhận. Chỉ tốn thời gian khi có sự kiện
 *                         tới sai thứ tự hoặc mất
 * @param recheckAfter     phiên WebSocket được kiểm tra lại quyền trước sự kiện kế tiếp khi lần kiểm tra trước đã
 *                         quá chừng này; cũng là thời gian thu hồi link có hiệu lực chậm nhất khi lỡ sự kiện thu hồi
 *                         (Redis lỗi)
 * @param maxSubscriptions số sơ đồ tối đa một kết nối WebSocket theo dõi
 * @param heartbeat        nhịp heartbeat STOMP mỗi chiều; Nginx phải chờ lâu hơn ({@code proxy_read_timeout})
 * @param allowedOrigins   Origin được bắt tay WebSocket. Mặc định mọi nơi: xác thực đi trong khung CONNECT, không dùng
 *                         cookie, nên trang lạ không mượn được quyền của người dùng (không có CSWSH)
 * @param subscribeRetry   chu kỳ thử đăng ký lại kênh sự kiện trên Redis khi chưa được
 */
@ConfigurationProperties("diagramio.collab")
public record CollaborationProperties(
        @DefaultValue("500") int keptBatches,
        @DefaultValue("10000") int eventQueue,
        @DefaultValue("100ms") Duration reorderWait,
        @DefaultValue("5s") Duration recheckAfter,
        @DefaultValue("16") int maxSubscriptions,
        @DefaultValue("10s") Duration heartbeat,
        @DefaultValue("*") List<String> allowedOrigins,
        @DefaultValue("1s") Duration subscribeRetry) {
}
