package com.diagramio.infrastructure.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter.Decision;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LocalRateLimiterTest {

    /** 5 lần, đầy lại sau 15 phút: một token mỗi 3 phút. */
    private static final RateLimit FIVE_PER_15_MIN = new RateLimit("login-email", 5, Duration.ofMinutes(15));

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    private final LocalRateLimiter limiter = new LocalRateLimiter(1000, Duration.ofMinutes(15), nanos::get);

    @Test
    void allowsUpToCapacityThenTellsHowLongToWait() {
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isTrue();
        }

        Decision rejected = limiter.tryConsume("k", FIVE_PER_15_MIN);

        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfter()).isEqualTo(Duration.ofMinutes(3));
    }

    @Test
    void refillsContinuouslyOneTokenPerCapacityOfThePeriod() {
        drain("k");

        advance(Duration.ofMinutes(2));
        Decision stillWaiting = limiter.tryConsume("k", FIVE_PER_15_MIN);
        assertThat(stillWaiting.allowed()).isFalse();
        // 2/3 token đã nạp (số thực): còn đúng một phút, cộng sai số làm tròn
        assertThat(stillWaiting.retryAfter()).isBetween(Duration.ofMinutes(1), Duration.ofMinutes(1).plusMillis(1));

        // Chờ đúng thời gian được báo là đủ, dù phép cộng số thực cho ra 0,999... token
        advance(Duration.ofMinutes(1));
        assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isFalse();
    }

    @Test
    void neverHoldsMoreThanCapacity() {
        advance(Duration.ofDays(1));
        drain("k");
        assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isFalse();
    }

    @Test
    void refundGivesBackOneTokenWithoutExceedingCapacity() {
        drain("k");
        limiter.refund("k", FIVE_PER_15_MIN);
        assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", FIVE_PER_15_MIN).allowed()).isFalse();

        // Bucket đầy (hoặc chưa có) thì trả lại không làm gì: không vượt sức chứa
        limiter.refund("fresh", FIVE_PER_15_MIN);
        assertThat(consumedUntilRejected("fresh")).isEqualTo(5);
        limiter.tryConsume("other", FIVE_PER_15_MIN);
        limiter.refund("other", FIVE_PER_15_MIN);
        limiter.refund("other", FIVE_PER_15_MIN);
        assertThat(consumedUntilRejected("other")).isEqualTo(5);
    }

    @Test
    void resetRefillsTheBucket() {
        drain("k");
        limiter.reset("k", FIVE_PER_15_MIN);
        assertThat(consumedUntilRejected("k")).isEqualTo(5);
    }

    @Test
    void keysAndLimitsHaveSeparateBuckets() {
        drain("a");
        RateLimit sameKeyOtherLimit = new RateLimit("ip-credentials", 2, Duration.ofMinutes(1));

        assertThat(limiter.tryConsume("b", FIVE_PER_15_MIN).allowed()).isTrue();
        assertThat(limiter.tryConsume("a", sameKeyOtherLimit).allowed()).isTrue();
    }

    @Test
    void bucketUntouchedForAWholePeriodIsFullAgain() {
        drain("k");
        // Caffeine bỏ bucket không ai đụng tới sau một chu kỳ: lúc đó nó đã đầy lại, bỏ đi cũng như còn
        advance(Duration.ofMinutes(16));
        limiter.tryConsume("other", FIVE_PER_15_MIN);
        assertThat(consumedUntilRejected("k")).isEqualTo(5);
    }

    @Test
    void concurrentRequestsNeverGetMoreThanCapacity() throws Exception {
        RateLimit twenty = new RateLimit("ip-credentials", 20, Duration.ofHours(1));
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                results.add(pool.submit(() -> {
                    start.await();
                    int allowed = 0;
                    for (int i = 0; i < 50; i++) {
                        if (limiter.tryConsume("203.0.113.7", twenty).allowed()) {
                            allowed++;
                        }
                    }
                    return allowed;
                }));
            }
            start.countDown();
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get(10, TimeUnit.SECONDS);
            }
            assertThat(total).isEqualTo(20);
        } finally {
            pool.shutdownNow();
        }
    }

    private void drain(String key) {
        while (limiter.tryConsume(key, FIVE_PER_15_MIN).allowed()) {
            // lấy hết token
        }
    }

    private int consumedUntilRejected(String key) {
        int consumed = 0;
        while (limiter.tryConsume(key, FIVE_PER_15_MIN).allowed()) {
            consumed++;
        }
        return consumed;
    }

    private void advance(Duration duration) {
        nanos.addAndGet(duration.toNanos());
    }
}
