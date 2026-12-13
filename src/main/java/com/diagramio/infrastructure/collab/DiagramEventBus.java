package com.diagramio.infrastructure.collab;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEventListener;
import com.diagramio.domain.collab.DiagramEventPublisher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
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
 *   <li>Mọi sự kiện (của mình hay từ Redis) xếp vào một hàng đợi có giới hạn và được giao bởi MỘT luồng, lần lượt:
 *       request không phải chờ việc gửi tới các phiên. Hàng đợi đầy thì bỏ sự kiện (đếm ở
 *       {@code diagramio.collab.events{result=dropped}}): client thấy hụt version và tự bắt kịp.</li>
 *   <li>Sự kiện có version của mỗi sơ đồ được giao theo đúng thứ tự version ({@link EventSequencer}): sự kiện tới sớm
 *       chờ version trước nó lâu nhất {@code reorderWait}. Sự kiện của mình đi thẳng còn của instance khác đi vòng qua
 *       Redis, nên không có bước này thì phiên ở instance B có thể nhận {@code v + 1} trước {@code v} (phiên đo
 *       {@code b8}).</li>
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
    /** Sơ đồ không có sự kiện quá chừng này thì bộ sắp thứ tự quên version đã giao của nó. */
    static final Duration SEQUENCE_IDLE = Duration.ofSeconds(60);

    private static final long TIMER_RETRY_MILLIS = 10;

    private final ThreadPoolExecutor dispatcher;
    /** Chỉ hẹn giờ; việc giao vẫn chạy trên luồng của {@code dispatcher}. Null khi không chờ sắp thứ tự. */
    private final ScheduledThreadPoolExecutor timer;
    /** Chỉ luồng của {@code dispatcher} đọc, ghi. */
    private final EventSequencer sequencer;
    /** Hạn chờ đã hẹn giờ gần nhất; chỉ luồng của {@code dispatcher} đọc, ghi. */
    private long armedDeadline = EventSequencer.NO_DEADLINE;
    private final Counter published;
    private final Counter received;
    private final Counter dropped;
    private volatile boolean running;

    /**
     * @param remote      kênh Redis giữa các instance, null nếu chỉ có một instance (cache {@code none}, {@code local})
     * @param queueSize   số sự kiện tối đa chờ giao
     * @param reorderWait thời gian lâu nhất một sự kiện tới sớm chờ version trước nó; 0 thì giao theo thứ tự nhận
     */
    public DiagramEventBus(RedisDiagramEventChannel remote, int queueSize, Duration reorderWait,
                           MeterRegistry registry) {
        if (reorderWait.isNegative() || reorderWait.compareTo(SEQUENCE_IDLE) >= 0) {
            throw new IllegalArgumentException("reorderWait must be between 0 and " + SEQUENCE_IDLE);
        }
        this.remote = remote;
        this.dispatcher = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize), runnable -> {
                    Thread thread = new Thread(runnable, "diagram-events");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.published = counter(registry, "published",
                "Sự kiện sơ đồ phát ở instance này");
        this.received = counter(registry, "received",
                "Sự kiện sơ đồ nhận từ instance khác qua Redis");
        this.dropped = counter(registry, "dropped",
                "Sự kiện sơ đồ bỏ vì hàng đợi giao đầy");
        Counter held = counter(registry, "held",
                "Sự kiện tới sớm, phải chờ version trước nó để giao đúng thứ tự");
        Counter late = counter(registry, "late",
                "Sự kiện bỏ vì đã giao version mới hơn (tới sau khi thôi chờ, hoặc trùng)");
        Counter missed = counter(registry, "missed",
                "Version không tới trong thời gian chờ: phiên thấy hụt và bắt kịp bằng ops?since");
        this.sequencer = new EventSequencer(reorderWait.toNanos(), SEQUENCE_IDLE.toNanos(), this::dispatchNow,
                new EventSequencer.Observer() {
                    @Override
                    public void held() {
                        held.increment();
                    }

                    @Override
                    public void late() {
                        late.increment();
                    }

                    @Override
                    public void missed(int versions) {
                        missed.increment(versions);
                    }
                });
        if (reorderWait.isZero()) {
            this.timer = null;
        } else {
            this.timer = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "diagram-events-timer");
                thread.setDaemon(true);
                return thread;
            });
            this.timer.setRemoveOnCancelPolicy(true);
        }
    }

    private static Counter counter(MeterRegistry registry, String result, String description) {
        return Counter.builder("diagramio.collab.events").tag("result", result).description(description)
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
            dispatcher.execute(() -> sequence(event));
        } catch (RejectedExecutionException e) {
            dropped.increment();
        }
    }

    /** Trên luồng giao: giao các sự kiện đã hết hạn chờ, rồi sự kiện mới (ngay, hoặc giữ lại chờ thứ tự). */
    private void sequence(DiagramEvent event) {
        long now = System.nanoTime();
        sequencer.expire(now);
        sequencer.accept(event, now);
        armTimer(now);
    }

    /** Trên luồng giao, khi tới một hạn chờ. */
    private void onDeadline() {
        long now = System.nanoTime();
        armedDeadline = EventSequencer.NO_DEADLINE;
        sequencer.expire(now);
        armTimer(now);
    }

    /** Hẹn giờ cho hạn chờ sớm nhất nếu chưa có hẹn nào sớm hơn hay bằng nó. */
    private void armTimer(long now) {
        long next = sequencer.nextDeadline();
        if (timer == null || next == EventSequencer.NO_DEADLINE
                || (armedDeadline != EventSequencer.NO_DEADLINE && armedDeadline - next <= 0)) {
            return;
        }
        armedDeadline = next;
        try {
            timer.schedule(this::fireDeadline, Math.max(0, next - now), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // Đang tắt: không còn phiên nào cần sự kiện
        }
    }

    /** Trên luồng hẹn giờ: chuyển việc về luồng giao. Hàng đợi đầy thì thử lại sau {@value #TIMER_RETRY_MILLIS} ms. */
    private void fireDeadline() {
        try {
            dispatcher.execute(this::onDeadline);
        } catch (RejectedExecutionException e) {
            if (!dispatcher.isShutdown()) {
                try {
                    timer.schedule(this::fireDeadline, TIMER_RETRY_MILLIS, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException stopped) {
                    // Đang tắt
                }
            }
        }
    }

    private void dispatchNow(DiagramEvent event) {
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
        if (timer != null) {
            timer.shutdownNow();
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
