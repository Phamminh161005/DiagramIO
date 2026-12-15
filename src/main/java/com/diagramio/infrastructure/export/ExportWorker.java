package com.diagramio.infrastructure.export;

import com.diagramio.domain.export.ExportProcessor;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Worker xuất sơ đồ (B6, ADR-0008): {@code threads} luồng cùng lấy việc từ hàng đợi (competing consumers), mỗi luồng
 * vẽ một job một lúc. Chạy trong tiến trình riêng (profile {@code worker}, không có web server) để việc vẽ tốn CPU
 * không chen vào luồng xử lý request của API; trên cùng một máy thì chạy với độ ưu tiên thấp hơn ({@code nice}).
 *
 * <p>Một kết nối riêng {@code LISTEN export_jobs} đánh thức các luồng ngay khi có job mới (trigger của V6), các luồng
 * vẫn hỏi lại sau mỗi {@code pollInterval}: mất kết nối LISTEN hay lỡ một thông báo chỉ làm chậm, không mất việc.
 * Luồng đầu tiên dọn job cũ sau mỗi {@code cleanupInterval}.
 *
 * <p>Tắt êm: thôi lấy việc mới, chờ job đang vẽ xong (tối đa {@code SHUTDOWN_WAIT}). Bị giết giữa chừng thì job ở lại
 * trạng thái đang vẽ tới hết hạn giữ việc, rồi worker khác lấy lại.
 */
public final class ExportWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ExportWorker.class);
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(30);
    private static final String CHANNEL = "export_jobs";

    private final ExportProcessor processor;
    private final DataSource dataSource;
    private final int threads;
    private final Duration pollInterval;
    private final Duration cleanupInterval;
    private final JobSignal signal = new JobSignal();
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean running;
    private Thread listener;

    public ExportWorker(ExportProcessor processor, DataSource dataSource, int threads, Duration pollInterval,
                        Duration cleanupInterval) {
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1: " + threads);
        }
        this.processor = processor;
        this.dataSource = dataSource;
        this.threads = threads;
        this.pollInterval = pollInterval;
        this.cleanupInterval = cleanupInterval;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        listener = Thread.ofPlatform().name("export-listen").daemon().start(this::listen);
        for (int i = 0; i < threads; i++) {
            boolean cleaner = i == 0;
            workers.add(Thread.ofPlatform().name("export-worker-" + (i + 1)).start(() -> work(cleaner)));
        }
        log.info("Worker xuất sơ đồ: {} luồng, hỏi lại hàng đợi sau mỗi {}", threads, pollInterval);
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        signal.signal();
        long deadline = System.nanoTime() + SHUTDOWN_WAIT.toNanos();
        for (Thread worker : workers) {
            try {
                worker.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (worker.isAlive()) {
                log.warn("{} chưa vẽ xong khi tắt; job sẽ được lấy lại khi hết hạn giữ việc", worker.getName());
            }
        }
        workers.clear();
        listener.interrupt();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void work(boolean cleaner) {
        long nextCleanup = System.nanoTime();
        while (running) {
            try {
                if (cleaner && System.nanoTime() - nextCleanup >= 0) {
                    int removed = processor.cleanUp();
                    if (removed > 0) {
                        log.info("Đã dọn {} job xuất cũ", removed);
                    }
                    nextCleanup = System.nanoTime() + cleanupInterval.toNanos();
                }
                long seen = signal.generation();
                if (!processor.processNext()) {
                    signal.await(seen, pollInterval.toMillis());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                // CSDL mất kết nối, lỗi bất ngờ: chờ một nhịp rồi thử lại, job đang dở sẽ được lấy lại khi hết hạn
                log.warn("Worker xuất sơ đồ gặp lỗi, thử lại sau {}: {}", pollInterval, e.toString());
                try {
                    Thread.sleep(pollInterval.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Giữ một kết nối LISTEN, mỗi thông báo đánh thức các luồng; mất kết nối thì nối lại sau một nhịp. */
    private void listen() {
        while (running) {
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("LISTEN " + CHANNEL);
                PGConnection postgres = connection.unwrap(PGConnection.class);
                signal.signal();   // có thể đã lỡ thông báo trong lúc chưa nghe
                while (running) {
                    PGNotification[] notifications = postgres.getNotifications((int) pollInterval.toMillis());
                    if (notifications != null && notifications.length > 0) {
                        signal.signal();
                    }
                }
            } catch (SQLException e) {
                if (!running) {
                    return;
                }
                log.warn("Mất kết nối LISTEN {}, nối lại sau {}: {}", CHANNEL, pollInterval, e.toString());
                try {
                    Thread.sleep(pollInterval.toMillis());
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    /**
     * Đánh thức các luồng đang chờ việc. Mỗi lần báo tăng một số đếm; luồng nhớ số đếm trước khi hỏi hàng đợi, nên
     * thông báo đến giữa lúc hỏi (hàng đợi trống) và lúc bắt đầu chờ cũng không bị lỡ.
     */
    static final class JobSignal {

        private long generation;

        synchronized long generation() {
            return generation;
        }

        synchronized void signal() {
            generation++;
            notifyAll();
        }

        synchronized void await(long seen, long timeoutMillis) throws InterruptedException {
            long deadline = System.nanoTime() + timeoutMillis * 1_000_000;
            while (generation == seen) {
                long left = (deadline - System.nanoTime()) / 1_000_000;
                if (left <= 0) {
                    return;
                }
                wait(left);
            }
        }
    }
}
