package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.ServiceUnavailableException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BoundedPasswordHasherTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final BlockingHasher slow = new BlockingHasher();

    @AfterEach
    void stop() {
        slow.release.countDown();
        pool.shutdownNow();
    }

    @Test
    void delegatesHashAndMatches() {
        BoundedPasswordHasher hasher = new BoundedPasswordHasher(new BCryptPasswordHasher(), 1, Duration.ofSeconds(1),
                registry);

        String hash = hasher.hash("secret123");

        assertThat(hasher.matches("secret123", hash)).isTrue();
        assertThat(hasher.matches("wrong", hash)).isFalse();
        assertThat(active()).isZero();
    }

    @Test
    void runsAtMostMaxConcurrentHashesAndRejectsAfterMaxWait() throws Exception {
        BoundedPasswordHasher hasher = new BoundedPasswordHasher(slow, 2, Duration.ofMillis(200), registry);
        Future<Boolean> first = pool.submit(() -> hasher.matches("a", "h"));
        Future<Boolean> second = pool.submit(() -> hasher.matches("b", "h"));
        slow.awaitRunning(2);
        assertThat(active()).isEqualTo(2.0);

        long started = System.nanoTime();
        assertThatThrownBy(() -> hasher.matches("c", "h"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Too many sign-in requests are being processed, please retry");

        // Chờ hết maxWait rồi mới từ chối, và không băm gì
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(190));
        assertThat(slow.calls.get()).isEqualTo(2);
        assertThat(registry.get("diagramio.password_hashing.rejected").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("diagramio.password_hashing.wait").timer().count()).isEqualTo(3);

        slow.release.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(second.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(active()).isZero();
    }

    @Test
    void waitingRequestRunsAsSoonAsAPermitIsFreed() throws Exception {
        BoundedPasswordHasher hasher = new BoundedPasswordHasher(slow, 1, Duration.ofSeconds(5), registry);
        Future<Boolean> first = pool.submit(() -> hasher.matches("a", "h"));
        slow.awaitRunning(1);
        Future<Boolean> waiting = pool.submit(() -> hasher.matches("b", "h"));
        Thread.sleep(100);
        assertThat(waiting).isNotDone();
        assertThat(slow.calls.get()).isEqualTo(1);

        slow.release.countDown();

        assertThat(first.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(registry.get("diagramio.password_hashing.rejected").counter().count()).isZero();
    }

    @Test
    void permitIsReturnedWhenTheDelegateFails() {
        PasswordHasher failing = new PasswordHasher() {
            @Override
            public String hash(String rawPassword) {
                throw new IllegalStateException("boom");
            }

            @Override
            public boolean matches(String rawPassword, String passwordHash) {
                throw new IllegalStateException("boom");
            }
        };
        BoundedPasswordHasher hasher = new BoundedPasswordHasher(failing, 1, Duration.ofMillis(10), registry);

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> hasher.hash("x")).isInstanceOf(IllegalStateException.class);
        }
        assertThat(active()).isZero();
        assertThat(registry.get("diagramio.password_hashing.rejected").counter().count()).isZero();
    }

    @Test
    void interruptedWhileWaitingIsRejectedAndKeepsTheInterruptFlag() throws Exception {
        BoundedPasswordHasher hasher = new BoundedPasswordHasher(slow, 1, Duration.ofSeconds(30), registry);
        pool.submit(() -> hasher.matches("a", "h"));
        slow.awaitRunning(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean stillInterrupted = new AtomicBoolean();
        Thread waiter = new Thread(() -> {
            try {
                hasher.matches("b", "h");
            } catch (RuntimeException e) {
                thrown.set(e);
                stillInterrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        waiter.start();
        Thread.sleep(100);

        waiter.interrupt();
        waiter.join(5000);

        assertThat(thrown.get()).isInstanceOf(ServiceUnavailableException.class);
        assertThat(stillInterrupted).isTrue();
        assertThat(slow.calls.get()).isEqualTo(1);
        assertThat(active()).isEqualTo(1.0);
    }

    @Test
    void rejectsANonPositiveLimit() {
        assertThatThrownBy(() -> new BoundedPasswordHasher(slow, 0, Duration.ofSeconds(1), registry))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private double active() {
        return registry.get("diagramio.password_hashing.active").gauge().value();
    }

    /** Phép băm giả: chạy tới khi test cho phép, đếm số lần được gọi. */
    private static final class BlockingHasher implements PasswordHasher {

        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public String hash(String rawPassword) {
            block();
            return "h";
        }

        @Override
        public boolean matches(String rawPassword, String passwordHash) {
            block();
            return true;
        }

        void awaitRunning(int count) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (calls.get() < count) {
                assertThat(System.nanoTime()).as("%d hashes running", count).isLessThan(deadline);
                Thread.sleep(5);
            }
        }

        private void block() {
            calls.incrementAndGet();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
