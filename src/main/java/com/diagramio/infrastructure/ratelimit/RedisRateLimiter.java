package com.diagramio.infrastructure.ratelimit;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Token bucket trên Redis (chế độ {@code redis}, {@code two-level}): mọi instance dùng chung một bucket cho mỗi khóa,
 * nên giới hạn đúng cho cả cụm. Mỗi thao tác là một script Lua (nguyên tử), tính thời gian bằng đồng hồ của Redis
 * ({@code TIME}), nên đồng hồ lệch giữa các instance không ảnh hưởng.
 *
 * <p>Khóa {@code diagramio:rate:<giới hạn>:<khóa>} là một hash {@code tokens} (có phần lẻ), {@code at} (ms của lần ghi
 * cuối). Khóa hết hạn sau một chu kỳ nạp đầy kể từ lần ghi cuối: lúc đó bucket đã đầy, mất khóa cũng như đầy.
 *
 * <p>Redis không dùng được (bộ theo dõi của cache báo, hoặc lệnh lỗi) thì dùng {@code fallback} trong JVM: giới hạn
 * vẫn có, nhưng tính riêng từng instance (với N instance, tổng có thể tới N lần) cho tới khi Redis trở lại. Không bao
 * giờ cho qua tự do chỉ vì không kiểm tra được.
 */
public final class RedisRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    static final String PREFIX = "diagramio:rate:";

    /** Phần chung: đọc bucket và nạp thêm theo thời gian đã trôi. ARGV[1] sức chứa, ARGV[2] chu kỳ nạp đầy (ms). */
    private static final String REFILL = """
            local capacity = tonumber(ARGV[1])
            local period = tonumber(ARGV[2])
            local clock = redis.call('TIME')
            local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
            local state = redis.call('HMGET', KEYS[1], 'tokens', 'at')
            local tokens = capacity
            if state[1] then
              local elapsed = math.max(0, now - tonumber(state[2]))
              tokens = math.min(capacity, tonumber(state[1]) + elapsed * capacity / period)
            end
            """;

    /**
     * Lấy một token: {1, 0} nếu được, {0, số ms phải chờ} nếu hết. Bị từ chối thì không ghi gì. Dung sai làm tròn như
     * {@link LocalRateLimiter#TOLERANCE}.
     */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CONSUME = new DefaultRedisScript<>(REFILL + """
            if tokens >= 1 - 1e-9 then
              redis.call('HSET', KEYS[1], 'tokens', math.max(0, tokens - 1), 'at', now)
              redis.call('PEXPIRE', KEYS[1], period)
              return {1, 0}
            end
            return {0, math.ceil((1 - tokens) * period / capacity)}
            """, List.class);

    /** Trả lại một token (không vượt sức chứa). Khóa không còn nghĩa là bucket đã đầy: không làm gì. */
    private static final RedisScript<Long> REFUND = new DefaultRedisScript<>(REFILL + """
            if not state[1] then
              return 0
            end
            redis.call('HSET', KEYS[1], 'tokens', math.min(capacity, tokens + 1), 'at', now)
            redis.call('PEXPIRE', KEYS[1], period)
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final BooleanSupplier usable;
    private final RateLimiter fallback;

    public RedisRateLimiter(RedisConnectionFactory connectionFactory, BooleanSupplier usable, RateLimiter fallback) {
        StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
        template.afterPropertiesSet();
        this.redis = template;
        this.usable = usable;
        this.fallback = fallback;
    }

    @Override
    public Decision tryConsume(String key, RateLimit limit) {
        if (!usable.getAsBoolean()) {
            return fallback.tryConsume(key, limit);
        }
        try {
            List<?> result = redis.execute(CONSUME, List.of(redisKey(key, limit)), args(limit));
            if (((Number) result.get(0)).longValue() == 1) {
                return Decision.ALLOWED;
            }
            return Decision.rejected(Duration.ofMillis(Math.max(1, ((Number) result.get(1)).longValue())));
        } catch (RuntimeException e) {
            log.debug("Redis không trả lời, giới hạn {} tính trong JVM: {}", limit.name(), e.toString());
            return fallback.tryConsume(key, limit);
        }
    }

    @Override
    public void refund(String key, RateLimit limit) {
        if (!usable.getAsBoolean()) {
            fallback.refund(key, limit);
            return;
        }
        try {
            redis.execute(REFUND, List.of(redisKey(key, limit)), args(limit));
        } catch (RuntimeException e) {
            fallback.refund(key, limit);
        }
    }

    @Override
    public void reset(String key, RateLimit limit) {
        // Cả hai nơi: token có thể đã được lấy ở bản trong JVM lúc Redis lỗi
        fallback.reset(key, limit);
        if (!usable.getAsBoolean()) {
            return;
        }
        try {
            redis.delete(redisKey(key, limit));
        } catch (RuntimeException e) {
            log.debug("Không xóa được bucket {} trên Redis: {}", limit.name(), e.toString());
        }
    }

    static String redisKey(String key, RateLimit limit) {
        return PREFIX + limit.name() + ':' + key;
    }

    private static Object[] args(RateLimit limit) {
        return new Object[]{Long.toString(limit.capacity()), Long.toString(limit.period().toMillis())};
    }
}
