package com.diagramio.infrastructure.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.TestDatabase;
import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter.Decision;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.TimeoutOptions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Token bucket trên Redis thật (Testcontainers): script Lua, hai instance dùng chung bucket, dự phòng khi Redis lỗi. */
@Testcontainers(disabledWithoutDocker = true)
class RedisRateLimiterTest {

    private static final RateLimit THREE_PER_HOUR = new RateLimit("ip-credentials", 3, Duration.ofHours(1));
    private static final RateLimit TWO_PER_SECOND = new RateLimit("ip-refresh", 2, Duration.ofSeconds(1));

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>(TestDatabase.REDIS_IMAGE).withExposedPorts(6379);

    private LettuceConnectionFactory connections;
    private StringRedisTemplate raw;
    private final AtomicBoolean usable = new AtomicBoolean(true);
    private LocalRateLimiter fallback;
    private RedisRateLimiter limiter;

    @BeforeEach
    void connect() {
        connections = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofMillis(250))
                        .clientOptions(ClientOptions.builder()
                                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                                .timeoutOptions(TimeoutOptions.enabled()).build())
                        .build());
        connections.afterPropertiesSet();
        connections.start();
        raw = new StringRedisTemplate(connections);
        raw.getConnectionFactory().getConnection().serverCommands().flushAll();
        fallback = new LocalRateLimiter(1000, Duration.ofHours(1));
        limiter = new RedisRateLimiter(connections, usable::get, fallback);
    }

    @AfterEach
    void disconnect() {
        connections.destroy();
    }

    @Test
    void allowsUpToCapacityThenTellsHowLongToWait() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("203.0.113.7", THREE_PER_HOUR).allowed()).isTrue();
        }

        Decision rejected = limiter.tryConsume("203.0.113.7", THREE_PER_HOUR);

        assertThat(rejected.allowed()).isFalse();
        // Một token mỗi 20 phút; vài ms đã trôi giữa các lệnh
        assertThat(rejected.retryAfter()).isBetween(Duration.ofMinutes(19), Duration.ofMinutes(20));
        assertThat(limiter.tryConsume("203.0.113.8", THREE_PER_HOUR).allowed()).isTrue();
    }

    @Test
    void bucketIsAHashThatExpiresOnceFullAgain() {
        limiter.tryConsume("203.0.113.7", THREE_PER_HOUR);

        String key = RedisRateLimiter.redisKey("203.0.113.7", THREE_PER_HOUR);
        assertThat(key).isEqualTo("diagramio:rate:ip-credentials:203.0.113.7");
        assertThat(Double.parseDouble((String) raw.opsForHash().get(key, "tokens"))).isEqualTo(2.0);
        assertThat(raw.opsForHash().get(key, "at")).isNotNull();
        // Sau một chu kỳ nạp đầy, bucket đã đầy: mất khóa cũng như đầy
        assertThat(raw.getExpire(key, TimeUnit.SECONDS)).isBetween(3590L, 3600L);
    }

    @Test
    void refillsWithTheRedisClock() throws Exception {
        assertThat(limiter.tryConsume("k", TWO_PER_SECOND).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", TWO_PER_SECOND).allowed()).isTrue();
        Decision rejected = limiter.tryConsume("k", TWO_PER_SECOND);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfter()).isBetween(Duration.ofMillis(1), Duration.ofMillis(500));

        Thread.sleep(rejected.retryAfter().toMillis() + 20);

        assertThat(limiter.tryConsume("k", TWO_PER_SECOND).allowed()).isTrue();
    }

    @Test
    void twoInstancesShareOneBucket() {
        RedisRateLimiter otherInstance = new RedisRateLimiter(connections, () -> true,
                new LocalRateLimiter(1000, Duration.ofHours(1)));

        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
        assertThat(otherInstance.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();

        assertThat(otherInstance.tryConsume("k", THREE_PER_HOUR).allowed()).isFalse();
    }

    @Test
    void refundGivesBackOneTokenAndNeverCreatesABucket() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("k", THREE_PER_HOUR);
        }
        limiter.refund("k", THREE_PER_HOUR);
        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isFalse();

        limiter.refund("fresh", THREE_PER_HOUR);
        assertThat(raw.hasKey(RedisRateLimiter.redisKey("fresh", THREE_PER_HOUR))).isFalse();
    }

    @Test
    void refundNeverExceedsCapacity() {
        limiter.tryConsume("k", THREE_PER_HOUR);
        limiter.refund("k", THREE_PER_HOUR);
        limiter.refund("k", THREE_PER_HOUR);

        int allowed = 0;
        while (limiter.tryConsume("k", THREE_PER_HOUR).allowed()) {
            allowed++;
        }
        assertThat(allowed).isEqualTo(3);
    }

    @Test
    void resetDeletesTheBucket() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("k", THREE_PER_HOUR);
        }

        limiter.reset("k", THREE_PER_HOUR);

        assertThat(raw.hasKey(RedisRateLimiter.redisKey("k", THREE_PER_HOUR))).isFalse();
        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
    }

    @Test
    void concurrentRequestsNeverGetMoreThanCapacity() throws Exception {
        RateLimit twenty = new RateLimit("ip-credentials", 20, Duration.ofHours(1));
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                results.add(pool.submit(() -> {
                    start.await();
                    int allowed = 0;
                    for (int i = 0; i < 10; i++) {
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
                total += result.get(20, TimeUnit.SECONDS);
            }
            assertThat(total).isEqualTo(20);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void redisReportedDownUsesTheLocalBucketsWithoutCallingRedis() {
        usable.set(false);

        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
        }
        assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isFalse();
        assertThat(raw.keys("diagramio:rate:*")).isEmpty();

        // Đặt lại khi Redis trở lại xóa cả bucket trong JVM: token có thể đã bị lấy ở đó
        usable.set(true);
        limiter.reset("k", THREE_PER_HOUR);
        assertThat(fallback.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
    }

    @Test
    void failingRedisCommandFallsBackToTheLocalBucketsNeverAllowsFreely() {
        // Bộ theo dõi chưa kịp báo Redis chết: lệnh lỗi (hết thời gian chờ), giới hạn vẫn được tính trong JVM
        redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec();
        try {
            for (int i = 0; i < 3; i++) {
                assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
            }
            assertThat(limiter.tryConsume("k", THREE_PER_HOUR).allowed()).isFalse();
            limiter.refund("k", THREE_PER_HOUR);
            assertThat(fallback.tryConsume("k", THREE_PER_HOUR).allowed()).isTrue();
        } finally {
            redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
        }
    }
}
