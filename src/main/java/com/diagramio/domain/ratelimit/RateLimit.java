package com.diagramio.domain.ratelimit;

import java.time.Duration;
import java.util.Objects;

/**
 * Một giới hạn tần suất kiểu token bucket: bucket chứa tối đa {@code capacity} token và nạp lại đều, đầy sau
 * {@code period} (tức {@code capacity / period} token mỗi đơn vị thời gian). Mỗi lần được phép lấy một token; hết token
 * thì phải chờ token kế tiếp. {@code name} tách các giới hạn khác nhau dùng chung một khóa (ví dụ cùng một IP).
 */
public record RateLimit(String name, long capacity, Duration period) {

    public RateLimit {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(period, "period");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1: " + capacity);
        }
        if (period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("period must be positive: " + period);
        }
    }
}
