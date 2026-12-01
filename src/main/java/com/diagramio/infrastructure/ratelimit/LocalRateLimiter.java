package com.diagramio.infrastructure.ratelimit;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;

/**
 * Token bucket trong JVM: chế độ một instance, và chỗ dự phòng của {@link RedisRateLimiter} khi Redis không dùng được.
 *
 * <p>Bucket nạp lại liên tục theo thời gian ({@link Ticker}, nanoTime), mọi thao tác trên một bucket đồng bộ trên chính
 * nó. Bucket không được đụng tới trong {@code idleExpiry} thì bị bỏ: chọn {@code idleExpiry} không ngắn hơn chu kỳ nạp
 * đầy dài nhất, lúc đó bucket đã đầy nên bỏ đi cũng như còn. Giữ tối đa {@code maxBuckets} bucket để kẻ dò bằng rất
 * nhiều IP hay email không làm tràn bộ nhớ; vượt mức đó Caffeine bỏ bớt bucket ít dùng, tức là giới hạn của các khóa
 * bị bỏ được đặt lại.
 */
public final class LocalRateLimiter implements RateLimiter {

    /**
     * Sai số làm tròn khi cộng dồn phần token nạp thêm (số thực): chờ đúng thời gian được báo mà còn thiếu cỡ 1e-16
     * token thì vẫn tính là đủ một token.
     */
    static final double TOLERANCE = 1e-9;

    private final Cache<String, Bucket> buckets;
    private final Ticker ticker;

    public LocalRateLimiter(long maxBuckets, Duration idleExpiry) {
        this(maxBuckets, idleExpiry, Ticker.systemTicker());
    }

    LocalRateLimiter(long maxBuckets, Duration idleExpiry, Ticker ticker) {
        this.ticker = ticker;
        this.buckets = Caffeine.newBuilder()
                .maximumSize(maxBuckets)
                .expireAfterAccess(idleExpiry)
                .ticker(ticker)
                .build();
    }

    @Override
    public Decision tryConsume(String key, RateLimit limit) {
        long now = ticker.read();
        return buckets.get(bucketKey(key, limit), k -> new Bucket(limit.capacity(), now)).tryConsume(limit, now);
    }

    @Override
    public void refund(String key, RateLimit limit) {
        Bucket bucket = buckets.getIfPresent(bucketKey(key, limit));
        if (bucket != null) {
            bucket.refund(limit, ticker.read());
        }
    }

    @Override
    public void reset(String key, RateLimit limit) {
        buckets.invalidate(bucketKey(key, limit));
    }

    static String bucketKey(String key, RateLimit limit) {
        return limit.name() + ':' + key;
    }

    /** Trạng thái một bucket: số token (có phần lẻ) tại thời điểm cập nhật cuối. */
    static final class Bucket {

        private double tokens;
        private long updatedNanos;

        Bucket(long capacity, long now) {
            this.tokens = capacity;
            this.updatedNanos = now;
        }

        synchronized Decision tryConsume(RateLimit limit, long now) {
            refill(limit, now);
            if (tokens >= 1 - TOLERANCE) {
                tokens = Math.max(0, tokens - 1);
                return Decision.ALLOWED;
            }
            // Thời gian tới khi đủ một token
            double nanos = (1 - tokens) * limit.period().toNanos() / limit.capacity();
            return Decision.rejected(Duration.ofNanos(Math.max(1, (long) Math.ceil(nanos))));
        }

        synchronized void refund(RateLimit limit, long now) {
            refill(limit, now);
            tokens = Math.min(limit.capacity(), tokens + 1);
        }

        private void refill(RateLimit limit, long now) {
            long elapsed = Math.max(0, now - updatedNanos);
            double added = (double) elapsed * limit.capacity() / limit.period().toNanos();
            tokens = Math.min(limit.capacity(), tokens + added);
            updatedNanos = now;
        }
    }
}
