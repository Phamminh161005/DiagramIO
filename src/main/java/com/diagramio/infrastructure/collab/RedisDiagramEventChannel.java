package com.diagramio.infrastructure.collab;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.collab.OperationBatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.serializer.RedisSerializer;

/**
 * Kênh pub/sub chuyển {@link DiagramEvent} giữa các instance (B8), tách khỏi kênh thông báo của cache sơ đồ. Mỗi tin
 * mang id của instance gửi; instance bỏ qua tin của chính mình (nó đã giao tại chỗ).
 *
 * <p>Như {@code RedisCacheMonitor}: đăng ký kênh trong một luồng nền, thử lại mỗi {@code retryInterval} tới khi được,
 * nên app vẫn khởi động và phục vụ khi Redis chưa lên. Tin đến được giao ngay trên luồng của kết nối pub/sub (chỉ xếp
 * vào hàng đợi của {@link DiagramEventBus}), nên giữ đúng thứ tự Redis gửi.
 */
public final class RedisDiagramEventChannel {

    public static final String CHANNEL = "diagramio:diagram-events";

    private static final Logger log = LoggerFactory.getLogger(RedisDiagramEventChannel.class);

    private final RedisConnectionFactory connectionFactory;
    private final RedisTemplate<String, byte[]> redis;
    private final ObjectMapper mapper;
    private final Duration retryInterval;
    private final String origin = UUID.randomUUID().toString();
    private final Counter publishFailures;
    private volatile Consumer<DiagramEvent> sink;
    private volatile RedisMessageListenerContainer container;
    private ScheduledExecutorService scheduler;

    public RedisDiagramEventChannel(RedisConnectionFactory connectionFactory, ObjectMapper mapper,
                                    Duration retryInterval, MeterRegistry registry) {
        this.connectionFactory = connectionFactory;
        this.mapper = mapper;
        this.retryInterval = retryInterval;
        RedisTemplate<String, byte[]> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        template.setKeySerializer(RedisSerializer.string());
        template.setValueSerializer(RedisSerializer.byteArray());
        template.afterPropertiesSet();
        this.redis = template;
        this.publishFailures = Counter.builder("diagramio.collab.events").tag("result", "remote_failed")
                .description("Sự kiện không gửi được qua Redis tới instance khác").register(registry);
    }

    /** Dạng tin trên Redis. {@code ops} là chuỗi JSON nguyên văn của lô, để mọi instance gửi cho client cùng một chuỗi. */
    record Wire(String origin, String type, UUID diagramId, Integer version, String ops, UUID actorId,
                String clientId) {
    }

    void publish(DiagramEvent event) {
        try {
            redis.convertAndSend(CHANNEL, encode(event));
        } catch (RuntimeException e) {
            publishFailures.increment();
            log.debug("Không gửi được sự kiện sơ đồ qua Redis: {}", e.toString());
        }
    }

    byte[] encode(DiagramEvent event) {
        Wire wire = switch (event) {
            case OperationsApplied applied -> new Wire(origin, "ops", applied.diagramId(), applied.version(),
                    applied.ops() == null ? null : applied.ops().json(), applied.actorId(), applied.clientId());
            case ContentReplaced replaced -> new Wire(origin, "replaced", replaced.diagramId(), replaced.version(),
                    null, null, null);
            case Deleted deleted -> new Wire(origin, "deleted", deleted.diagramId(), null, null, null, null);
            case AccessChanged changed -> new Wire(origin, "access", changed.diagramId(), null, null, null, null);
        };
        try {
            return mapper.writeValueAsBytes(wire);
        } catch (IOException e) {
            throw new IllegalStateException("cannot encode diagram event", e);
        }
    }

    /** Sự kiện trong tin, null nếu tin của chính instance này hoặc không đọc được. */
    DiagramEvent decode(byte[] body) {
        Wire wire;
        try {
            wire = mapper.readValue(body, Wire.class);
        } catch (IOException e) {
            log.debug("Bỏ tin sự kiện sơ đồ không đọc được: {}", e.toString());
            return null;
        }
        if (origin.equals(wire.origin()) || wire.diagramId() == null || wire.type() == null) {
            return null;
        }
        return switch (wire.type()) {
            case "ops" -> wire.version() == null ? null : new OperationsApplied(wire.diagramId(), wire.version(),
                    wire.ops() == null ? null : OperationBatch.fromStorage(wire.ops()), wire.actorId(),
                    wire.clientId());
            case "replaced" -> wire.version() == null ? null : new ContentReplaced(wire.diagramId(), wire.version());
            case "deleted" -> new Deleted(wire.diagramId());
            case "access" -> new AccessChanged(wire.diagramId());
            default -> null;
        };
    }

    synchronized void start(Consumer<DiagramEvent> eventSink) {
        this.sink = eventSink;
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "diagram-events-subscriber");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::subscribeIfNeeded, 0, retryInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void subscribeIfNeeded() {
        if (container != null) {
            return;
        }
        RedisMessageListenerContainer candidate = new RedisMessageListenerContainer();
        candidate.setConnectionFactory(connectionFactory);
        candidate.setRecoveryInterval(retryInterval.toMillis());
        candidate.setTaskExecutor(new SyncTaskExecutor());
        candidate.setErrorHandler(e -> log.debug("Lỗi kênh pub/sub sự kiện sơ đồ: {}", e.toString()));
        candidate.addMessageListener((Message message, byte[] pattern) -> {
            DiagramEvent event = decode(message.getBody());
            Consumer<DiagramEvent> target = sink;
            if (event != null && target != null) {
                target.accept(event);
            }
        }, new ChannelTopic(CHANNEL));
        candidate.afterPropertiesSet();
        try {
            candidate.start();
            container = candidate;
            log.info("Đã đăng ký kênh sự kiện sơ đồ trên Redis");
        } catch (RuntimeException e) {
            log.debug("Chưa đăng ký được kênh sự kiện sơ đồ, sẽ thử lại: {}", e.toString());
            destroy(candidate);
        }
    }

    /** Đã đăng ký kênh chưa (test). */
    boolean subscribed() {
        return container != null;
    }

    synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        RedisMessageListenerContainer current = container;
        container = null;
        if (current != null) {
            destroy(current);
        }
    }

    private static void destroy(RedisMessageListenerContainer listenerContainer) {
        try {
            listenerContainer.stop();
            listenerContainer.destroy();
        } catch (Exception e) {
            log.debug("Dừng kênh sự kiện sơ đồ: {}", e.toString());
        }
    }
}
