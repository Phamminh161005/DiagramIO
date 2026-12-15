package com.diagramio.domain.export;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Xử lý hàng đợi xuất phía worker (B6, ADR-0008): lấy một job, vẽ, lưu file. Không có transaction nào bao quanh việc
 * vẽ: lấy việc, lưu kết quả, báo lỗi đều là một câu lệnh, còn lúc vẽ (vài trăm ms tới vài giây) không giữ kết nối hay
 * khóa nào.
 *
 * <p>Worker chết giữa chừng thì job ở lại trạng thái đang vẽ tới hết hạn giữ việc ({@code lease}), rồi worker khác lấy
 * lại với số lần thử tăng thêm. Job đã thử quá {@code maxAttempts} lần thì thất bại hẳn, kể cả khi chính nó là thứ làm
 * worker chết: nếu không, một sơ đồ làm worker hết bộ nhớ sẽ bị thử lại mãi.
 */
public class ExportProcessor {

    private static final System.Logger LOG = System.getLogger(ExportProcessor.class.getName());
    private static final int MAX_ERROR_LENGTH = 500;

    private final ExportJobRepository jobs;
    private final DiagramRenderer renderer;
    private final Duration lease;
    private final int maxAttempts;
    private final Duration retention;
    private final Clock clock;

    public ExportProcessor(ExportJobRepository jobs, DiagramRenderer renderer, Duration lease, int maxAttempts,
                           Duration retention, Clock clock) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
        }
        this.jobs = jobs;
        this.renderer = renderer;
        this.lease = lease;
        this.maxAttempts = maxAttempts;
        this.retention = retention;
        this.clock = clock;
    }

    /** Xử lý một job nếu có; false khi hàng đợi trống. */
    public boolean processNext() {
        Optional<ClaimedExport> claimed = jobs.claimNext(lease);
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedExport job = claimed.get();
        if (job.attempt() > maxAttempts) {
            // Lần thử trước bị bỏ dở (worker chết, hoặc vẽ quá lâu): không thử thêm
            jobs.fail(job.jobId(), job.attempt(), "Gave up after " + maxAttempts + " attempts", false);
            LOG.log(System.Logger.Level.WARNING, "Export {0} failed: gave up after {1} attempts", job.jobId(),
                    maxAttempts);
            return true;
        }
        byte[] content;
        try {
            content = renderer.render(job.format(), job.source());
        } catch (RuntimeException e) {
            boolean retry = job.attempt() < maxAttempts;
            String error = describe(e);
            jobs.fail(job.jobId(), job.attempt(), error, retry);
            LOG.log(System.Logger.Level.WARNING, "Export {0} attempt {1} failed{2}: {3}: {4}", job.jobId(),
                    job.attempt(), retry ? ", will retry" : "", e.getClass().getName(), error);
            return true;
        }
        if (!jobs.complete(job.jobId(), job.attempt(), content)) {
            LOG.log(System.Logger.Level.INFO, "Export {0}: attempt {1} finished after another worker took the job over",
                    job.jobId(), job.attempt());
        }
        return true;
    }

    /** Xóa job cũ hơn thời gian giữ (kể cả file); trả số job đã xóa. */
    public int cleanUp() {
        return jobs.deleteCreatedBefore(Instant.now(clock).minus(retention));
    }

    private static String describe(RuntimeException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
