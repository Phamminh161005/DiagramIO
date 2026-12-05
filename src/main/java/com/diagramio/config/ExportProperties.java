package com.diagramio.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Xuất sơ đồ (B6, ADR-0008), {@code diagramio.export.*}.
 *
 * @param mode                   {@code async}: hàng đợi và worker (mặc định); {@code sync}: vẽ ngay trong request,
 *                               cách làm trước B6, để đo so sánh trên cùng một file jar
 * @param maxPendingPerRequester số job chưa xong tối đa của một người yêu cầu (người chỉ cầm link: của một sơ đồ)
 * @param maxAttempts            số lần thử tối đa của một job trước khi thất bại hẳn
 * @param lease                  thời gian worker giữ một job; quá hạn (worker chết, treo) thì worker khác lấy lại
 * @param retention              job (kể cả file) bị xóa sau chừng này thời gian kể từ lúc tạo
 * @param maxImageSide           cạnh dài nhất của ảnh PNG, PDF (điểm ảnh); sơ đồ lớn bị thu nhỏ cho vừa
 * @param maxImagePixels         tổng số điểm ảnh tối đa của một ảnh (giới hạn bộ nhớ của một lần vẽ)
 * @param worker                 worker trong tiến trình này (bật ở profile {@code worker})
 */
@ConfigurationProperties("diagramio.export")
public record ExportProperties(@DefaultValue("async") Mode mode,
                               @DefaultValue("5") int maxPendingPerRequester,
                               @DefaultValue("3") int maxAttempts,
                               @DefaultValue("60s") Duration lease,
                               @DefaultValue("24h") Duration retention,
                               @DefaultValue("4096") int maxImageSide,
                               @DefaultValue("16777216") long maxImagePixels,
                               @DefaultValue Worker worker) {

    public enum Mode { ASYNC, SYNC }

    /**
     * @param enabled         chạy worker trong tiến trình này
     * @param threads         số job vẽ cùng lúc
     * @param pollInterval    hỏi lại hàng đợi sau chừng này thời gian khi không có thông báo (LISTEN/NOTIFY)
     * @param cleanupInterval dọn job cũ sau mỗi khoảng này
     */
    public record Worker(@DefaultValue("false") boolean enabled,
                         @DefaultValue("1") int threads,
                         @DefaultValue("1s") Duration pollInterval,
                         @DefaultValue("10m") Duration cleanupInterval) {
    }
}
