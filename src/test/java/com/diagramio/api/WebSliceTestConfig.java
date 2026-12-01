package com.diagramio.api;

import com.diagramio.config.RateLimitProperties;
import com.diagramio.config.SecurityConfig;
import com.diagramio.domain.ratelimit.RateLimiter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Cấu hình bảo mật thật ({@link SecurityConfig}) cho các test lát cắt web ({@code @WebMvcTest}), kèm những gì nó cần
 * mà lát cắt không nạp: giới hạn tần suất không giới hạn gì (như khi tắt). Giới hạn thật được kiểm tra ở
 * {@code RateLimitFilterTest} và {@code RateLimitE2eTest}.
 */
@TestConfiguration
@Import(SecurityConfig.class)
@EnableConfigurationProperties(RateLimitProperties.class)
public class WebSliceTestConfig {

    @Bean
    RateLimiter rateLimiter() {
        return RateLimiter.UNLIMITED;
    }
}
