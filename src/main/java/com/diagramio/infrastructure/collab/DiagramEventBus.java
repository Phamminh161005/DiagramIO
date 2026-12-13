package com.diagramio.infrastructure.collab;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEventListener;
import com.diagramio.domain.collab.DiagramEventPublisher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.SmartLifecycle;

/**
 * Cài đặt {@link DiagramEventPublisher} (B8, ADR-0010): giao sự kiện cho các listener của instance này (phiên WebSocket)
 * và, khi có Redis, cho các instance khác qua pub/sub.
 *
 * <ul>
 *   <li>Sự kiện của chính instance được giao thẳng, không đi vòng qua Redis: client nối cùng instance với người sửa
 *       nhận ngay, kể cả khi Redis lỗi.</li>
 *   <li>Mọi sự kiện (của mình hay từ Redis) xếp vào một hàng đợi có giới hạn và được giao bởi MỘT luồng, lần lượt: thứ
 *       tự nhận được giữ nguyên, request không phải chờ việc gửi tới các phiên. Hàng đợi đầy thì bỏ sự kiện (đếm ở
 *       {@code diagramio.collab.events{result=dropped}}): client thấy hụt version và tự bắt kịp.</li>
 *   <li>{@link #publish} không bao giờ ném lỗi: Redis lỗi thì instance khác lỡ sự kiện, client của chúng bắt kịp bằng
 *       {@code ops?since=}.</li>
 * </ul>
 *
 * <p>Thứ tự khi tắt: dừng sau phiên WebSocket (chúng vẫn nhận sự kiện tới lúc bị đóng) và trước kết nối Redis.
 */
public final class DiagramEventBus implements DiagramEventPublisher, SmartLifecycle {

    /** Như {@code RedisCacheMonitor}: sau web server và broker WebSocket, trước kết nối Redis (phase 0). */
    public static final int PHASE = WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE - 2048;

    private static final Logger log = LoggerFactory.getLogger(DiagramEventBus.class);

    private final List<DiagramEventListener> listeners = new CopyOnWriteArrayList<>();
    private final RedisDiagramEventChannel remote;
    private final ThreadPoolExecutor dispatcher;
    private final Counter published;
    private final Counter received;
    private final Counter dropped;
    private volatile boolean running;

    /**
     * @param remote    kênh Redis giữa các instance, null nếu chỉ có một instance (cache {@code none}, {@code local})
     * @param queueSize số sự kiện tối đa chờ giao
     */
    public DiagramEventBus(RedisDiagramEventChannel remote, int queueSize, MeterRegistry registry) {
        this.remote = remote;
        this.dispatcher = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize), runnable -> {
                    Thread thread = new Thread(runnable, "diagram-events");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.published = counter(registry, "published");
        this.received = counter(registry, "received");
        this.dropped = counter(registry, "dropped");
    }

    private static Counter counter(MeterRegistry registry, String result) {
        return Counter.builder("diagramio.collab.events").tag("result", result)
                .description("Sự kiện sơ đồ: phát ở instance này, nhận từ instance khác, bỏ vì hàng đợi đầy")
                .register(registry);
    }

    /** Listener nhận sự kiện theo thứ tự đăng ký. */
    public void addListener(DiagramEventListener listener) {
        listeners.add(listener);
    }

    @Override
    public void publish(DiagramEvent event) {
        published.increment();
        deliver(event);
        if (remote != null) {
            remote.publish(event);
        }
    }

    /** Sự kiện từ instance khác. */
    void receive(DiagramEvent event) {
        received.increment();
        deliver(event);
    }

    private void deliver(DiagramEvent event) {
        if (listeners.isEmpty()) {
            return;
        }
        try {
            dispatcher.execute(() -> dispatch(event));
        } catch (RejectedExecutionException e) {
            dropped.increment();
        }
    }

    private void dispatch(DiagramEvent event) {
        for (DiagramEventListener listener : listeners) {
            try {
                listener.onEvent(event);
            } catch (RuntimeException e) {
                log.warn("Lỗi khi giao sự kiện {} của sơ đồ {}", event.getClass().getSimpleName(), event.diagramId(), e);
            }
        }
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        if (remote != null) {
            remote.start(this::receive);
        }
        running = true;
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        if (remote != null) {
            remote.stop();
        }
        dispatcher.shutdown();
        try {
            if (!dispatcher.awaitTermination(1, TimeUnit.SECONDS)) {
                dispatcher.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }
}
