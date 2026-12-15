package com.diagramio.domain.export;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.TooManyRequestsException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Xuất sơ đồ phía API (B6, ADR-0008). Hai chế độ, chọn bằng cấu hình để so sánh trên cùng một file jar:
 * <ul>
 *   <li>bất đồng bộ (mặc định): {@link #request} tạo job trong hàng đợi rồi trả ngay (202), worker vẽ ở tiến trình
 *       riêng, client hỏi trạng thái ({@link #status}) rồi tải file ({@link #file});</li>
 *   <li>đồng bộ ({@link #exportNow}): vẽ ngay trong luồng của request, cách làm "trước B6" để đo so sánh.</li>
 * </ul>
 * Chế độ nào tắt thì các thao tác của nó trả 404. Mọi thao tác đòi quyền {@link Permission#EXPORT} trên sơ đồ, kiểm
 * tra lại ở mỗi lần đọc job: link bị thu hồi hay sơ đồ thôi công khai thì job cũ cũng không đọc được nữa.
 */
public class ExportService {

    /** Gợi ý client chờ chừng này giữa hai lần hỏi trạng thái, và khi quá nhiều job đang chờ. */
    public static final Duration POLL_AFTER = Duration.ofSeconds(1);

    private final DiagramAccess access;
    private final ExportJobRepository jobs;
    private final DiagramRenderer renderer;
    private final boolean async;
    private final int maxPendingPerRequester;
    private final Clock clock;

    public ExportService(DiagramRepository diagramRepository, ExportJobRepository jobs, DiagramRenderer renderer,
                         boolean async, int maxPendingPerRequester, Clock clock) {
        if (maxPendingPerRequester < 1) {
            throw new IllegalArgumentException("maxPendingPerRequester must be at least 1: " + maxPendingPerRequester);
        }
        this.access = new DiagramAccess(diagramRepository);
        this.jobs = jobs;
        this.renderer = renderer;
        this.async = async;
        this.maxPendingPerRequester = maxPendingPerRequester;
        this.clock = clock;
    }

    /**
     * Xếp một yêu cầu xuất vào hàng đợi. Mỗi người yêu cầu (người không đăng nhập: mỗi sơ đồ) có tối đa
     * {@code maxPendingPerRequester} job chưa xong: mỗi job chép cả nội dung sơ đồ (tới 2 MB), không giới hạn thì một
     * người gửi liên tục là làm đầy CSDL và hàng đợi. Quá mức thì 429.
     */
    public ExportJob request(UUID diagramId, Caller caller, ExportFormat format) {
        requireMode(true);
        access.require(diagramId, caller, Permission.EXPORT);
        if (jobs.countPending(caller.userId(), diagramId) >= maxPendingPerRequester) {
            throw new TooManyRequestsException("Too many exports are waiting, try again when one has finished",
                    POLL_AFTER.multipliedBy(5));
        }
        return jobs.create(UUID.randomUUID(), diagramId, format, caller.userId(), Instant.now(clock))
                .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
    }

    /** Trạng thái một job; ai xuất được sơ đồ thì xem được job của sơ đồ đó. */
    public ExportJob status(UUID jobId, Caller caller) {
        requireMode(true);
        ExportJob job = jobs.findById(jobId).orElseThrow(() -> exportNotFound(jobId));
        access.require(job.diagramId(), caller, Permission.EXPORT);
        return job;
    }

    /** File của một job đã xong; chưa xong hoặc thất bại thì 409. */
    public ExportFile file(UUID jobId, Caller caller) {
        ExportJob job = status(jobId, caller);
        if (job.status() == ExportStatus.FAILED) {
            throw new ConflictException("Export failed: " + job.error());
        }
        if (job.status() != ExportStatus.DONE) {
            throw new ConflictException("Export is not finished yet, check its status again later");
        }
        byte[] content = jobs.findResult(jobId).orElseThrow(() -> exportNotFound(jobId));
        return ExportFile.of(job.title(), job.diagramVersion(), job.format(), content);
    }

    /** Bản đồng bộ để so sánh: vẽ ngay trong luồng của request. */
    public ExportFile exportNow(UUID diagramId, Caller caller, ExportFormat format) {
        requireMode(false);
        Diagram diagram = access.requireDiagram(diagramId, caller, Permission.EXPORT);
        ExportSource source = ExportSource.of(diagram);
        return ExportFile.of(source.title(), source.version(), format, renderer.render(format, source));
    }

    public boolean isAsync() {
        return async;
    }

    private void requireMode(boolean asyncOperation) {
        if (asyncOperation != async) {
            throw new NotFoundException(asyncOperation
                    ? "Asynchronous export is turned off on this server, use GET /api/v1/diagrams/{id}/export"
                    : "Synchronous export is turned off on this server, use POST /api/v1/diagrams/{id}/exports");
        }
    }

    private static NotFoundException exportNotFound(UUID jobId) {
        return new NotFoundException("Export not found: " + jobId);
    }
}
