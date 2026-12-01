package com.diagramio.config;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.diagramio.infrastructure.cache.DiagramCache;
import com.diagramio.infrastructure.ratelimit.LocalRateLimiter;
import com.diagramio.infrastructure.ratelimit.MeteredRateLimiter;
import com.diagramio.infrastructure.ratelimit.RedisRateLimiter;
import com.diagramio.infrastructure.security.BCryptPasswordHasher;
import com.diagramio.infrastructure.security.BoundedPasswordHasher;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Bảo vệ phần đăng nhập (B5, ADR-0007): giới hạn tần suất và bulkhead cho BCrypt. Hai thứ đều có cờ tắt để bộ đo so
 * "trước" và "sau" trên cùng một file jar.
 */
@Configuration
@EnableConfigurationProperties({RateLimitProperties.class, PasswordHashingProperties.class})
public class RateLimitConfig {

    private static final Logger log = LoggerFactory.getLogger(RateLimitConfig.class);

    /**
     * Bucket trên Redis khi chế độ cache có Redis (mọi instance dùng chung giới hạn), trong JVM khi không. Redis không
     * dùng được (bộ theo dõi của cache báo, hoặc lệnh lỗi) thì giới hạn tính tạm trong JVM.
     */
    @Bean
    public RateLimiter rateLimiter(RateLimitProperties properties, CacheProperties cacheProperties, DiagramCache cache,
                                   ObjectProvider<RedisConnectionFactory> redis, MeterRegistry registry) {
        if (!properties.enabled()) {
            log.warn("Giới hạn tần suất đang tắt (diagramio.rate-limit.enabled=false)");
            return RateLimiter.UNLIMITED;
        }
        if (!properties.clientIpHeader().isBlank()) {
            log.warn("Địa chỉ client lấy từ header {} (chỉ dành cho bộ đo): client tự đặt header này thì tự đổi được "
                    + "địa chỉ của mình", properties.clientIpHeader());
        }
        LocalRateLimiter local = new LocalRateLimiter(properties.maxLocalBuckets(), properties.longestPeriod());
        RateLimiter limiter = cacheProperties.mode().usesRedis()
                ? new RedisRateLimiter(redis.getObject(), cache::remoteUp, local)
                : local;
        return new MeteredRateLimiter(limiter, registry);
    }

    /**
     * {@code PasswordHasher} chính: BCrypt sau bulkhead. Tắt bulkhead thì trần là {@code Integer.MAX_VALUE} (không bao
     * giờ chờ), vẫn đo số phép băm chạy cùng lúc để so với lúc bật.
     */
    @Bean
    @Primary
    public PasswordHasher boundedPasswordHasher(BCryptPasswordHasher bcrypt, PasswordHashingProperties properties,
                                                MeterRegistry registry) {
        if (!properties.bulkhead()) {
            log.warn("Bulkhead BCrypt đang tắt (diagramio.auth.hashing.bulkhead=false)");
            return new BoundedPasswordHasher(bcrypt, Integer.MAX_VALUE, properties.maxWait(), registry);
        }
        int maxConcurrent = properties.effectiveMaxConcurrent();
        log.info("Bulkhead BCrypt: tối đa {} phép băm cùng lúc ({} CPU), chờ tối đa {}", maxConcurrent,
                Runtime.getRuntime().availableProcessors(), properties.maxWait());
        return new BoundedPasswordHasher(bcrypt, maxConcurrent, properties.maxWait(), registry);
    }
}
