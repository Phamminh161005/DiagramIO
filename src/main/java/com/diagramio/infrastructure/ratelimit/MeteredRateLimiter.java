package com.diagramio.infrastructure.ratelimit;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Đếm kết quả của mọi lần lấy token, theo giới hạn: {@code diagramio_rate_limit_total{limit, result="allowed"|
 * "rejected"}}. Bộ đo (W5) đọc số này để biết mỗi giới hạn đã chặn bao nhiêu request.
 */
public final class MeteredRateLimiter implements RateLimiter {

    private final RateLimiter delegate;
    private final MeterRegistry registry;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    public MeteredRateLimiter(RateLimiter delegate, MeterRegistry registry) {
        this.delegate = delegate;
        this.registry = registry;
    }

    @Override
    public Decision tryConsume(String key, RateLimit limit) {
        Decision decision = delegate.tryConsume(key, limit);
        String result = decision.allowed() ? "allowed" : "rejected";
        counters.computeIfAbsent(limit.name() + ':' + result, k -> Counter.builder("diagramio.rate_limit")
                .tag("limit", limit.name()).tag("result", result)
                .description("Số lần lấy token của giới hạn tần suất").register(registry)).increment();
        return decision;
    }

    @Override
    public void refund(String key, RateLimit limit) {
        delegate.refund(key, limit);
    }

    @Override
    public void reset(String key, RateLimit limit) {
        delegate.reset(key, limit);
    }
}
