package com.diagramio.infrastructure.security;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.ServiceUnavailableException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Bulkhead cho BCrypt (B5, ADR-0007): tối đa {@code maxConcurrent} phép băm chạy cùng lúc trong một instance. BCrypt cố
 * ý tốn CPU (khoảng 70-100 ms một lần); không có trần thì một đợt đăng nhập dồn dập chiếm hết CPU và mọi endpoint khác
 * chậm theo. Request vượt trần chờ tối đa {@code maxWait} (hàng đợi công bằng, đến trước được trước), quá thì nhận 503
 * kèm {@code Retry-After} thay vì xếp hàng mãi.
 *
 * <p>Số liệu: {@code diagramio_password_hashing_active} (đang băm), {@code diagramio_password_hashing_rejected_total},
 * {@code diagramio_password_hashing_wait_seconds} (thời gian chờ tới lượt).
 */
public final class BoundedPasswordHasher implements PasswordHasher {

    private final PasswordHasher delegate;
    private final int maxConcurrent;
    private final long maxWaitNanos;
    private final Semaphore permits;
    private final Counter rejected;
    private final Timer waits;

    public BoundedPasswordHasher(PasswordHasher delegate, int maxConcurrent, Duration maxWait, MeterRegistry registry) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrent must be at least 1: " + maxConcurrent);
        }
        this.delegate = delegate;
        this.maxConcurrent = maxConcurrent;
        this.maxWaitNanos = maxWait.toNanos();
        this.permits = new Semaphore(maxConcurrent, true);
        Gauge.builder("diagramio.password_hashing.active", this, BoundedPasswordHasher::active)
                .description("Số phép băm mật khẩu đang chạy").register(registry);
        this.rejected = Counter.builder("diagramio.password_hashing.rejected")
                .description("Số lần từ chối (503) vì quá nhiều phép băm đang chạy").register(registry);
        this.waits = Timer.builder("diagramio.password_hashing.wait")
                .description("Thời gian chờ tới lượt băm mật khẩu").register(registry);
    }

    @Override
    public String hash(String rawPassword) {
        return bounded(() -> delegate.hash(rawPassword));
    }

    @Override
    public boolean matches(String rawPassword, String passwordHash) {
        return bounded(() -> delegate.matches(rawPassword, passwordHash));
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    int active() {
        return maxConcurrent - permits.availablePermits();
    }

    private <T> T bounded(Supplier<T> work) {
        long started = System.nanoTime();
        boolean acquired;
        try {
            acquired = permits.tryAcquire(maxWaitNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        waits.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        if (!acquired) {
            rejected.increment();
            throw new ServiceUnavailableException("Too many sign-in requests are being processed, please retry");
        }
        try {
            return work.get();
        } finally {
            permits.release();
        }
    }
}
