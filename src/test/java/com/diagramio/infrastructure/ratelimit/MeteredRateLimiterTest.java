package com.diagramio.infrastructure.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.ratelimit.RateLimit;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class MeteredRateLimiterTest {

    private static final RateLimit ONE_PER_MINUTE = new RateLimit("ip-refresh", 1, Duration.ofMinutes(1));

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MeteredRateLimiter limiter = new MeteredRateLimiter(
            new LocalRateLimiter(100, Duration.ofMinutes(1)), registry);

    @Test
    void countsAllowedAndRejectedPerLimit() {
        limiter.tryConsume("a", ONE_PER_MINUTE);
        limiter.tryConsume("a", ONE_PER_MINUTE);
        limiter.tryConsume("a", ONE_PER_MINUTE);

        assertThat(count("allowed")).isEqualTo(1.0);
        assertThat(count("rejected")).isEqualTo(2.0);
    }

    @Test
    void refundAndResetReachTheDelegateWithoutBeingCounted() {
        limiter.tryConsume("a", ONE_PER_MINUTE);
        limiter.refund("a", ONE_PER_MINUTE);
        assertThat(limiter.tryConsume("a", ONE_PER_MINUTE).allowed()).isTrue();
        limiter.reset("a", ONE_PER_MINUTE);
        assertThat(limiter.tryConsume("a", ONE_PER_MINUTE).allowed()).isTrue();

        assertThat(count("allowed")).isEqualTo(3.0);
        assertThat(registry.find("diagramio.rate_limit").tag("result", "rejected").counter()).isNull();
    }

    private double count(String result) {
        return registry.get("diagramio.rate_limit").tag("limit", "ip-refresh").tag("result", result).counter().count();
    }
}
