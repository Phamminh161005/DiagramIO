package com.diagramio.domain.ratelimit;

import java.time.Duration;

/**
 * Cổng giới hạn tần suất theo khóa (token bucket, {@link RateLimit}). Tầng infrastructure cài đặt trong JVM (một
 * instance) hoặc trên Redis (nhiều instance dùng chung một bucket).
 */
public interface RateLimiter {

    /** Lấy một token khỏi bucket của khóa: được thì {@link Decision#allowed()}, hết token thì phải chờ bao lâu. */
    Decision tryConsume(String key, RateLimit limit);

    /** Trả lại một token vừa lấy, khi việc được tính đã không diễn ra (không vượt sức chứa). */
    void refund(String key, RateLimit limit);

    /** Đưa bucket của khóa về đầy, như chưa từng dùng. */
    void reset(String key, RateLimit limit);

    /** Kết quả một lần lấy token; {@code retryAfter} chỉ có nghĩa khi bị từ chối. */
    record Decision(boolean allowed, Duration retryAfter) {

        public static final Decision ALLOWED = new Decision(true, Duration.ZERO);

        public static Decision rejected(Duration retryAfter) {
            return new Decision(false, retryAfter);
        }
    }

    /** Không giới hạn gì (giới hạn tần suất bị tắt). */
    RateLimiter UNLIMITED = new RateLimiter() {
        @Override
        public Decision tryConsume(String key, RateLimit limit) {
            return Decision.ALLOWED;
        }

        @Override
        public void refund(String key, RateLimit limit) {
            // không lấy gì nên không có gì để trả
        }

        @Override
        public void reset(String key, RateLimit limit) {
            // không có gì để đặt lại
        }
    };
}
