package com.diagramio.domain.export;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Hàng đợi xuất sơ đồ (B6, ADR-0008). Cài đặt trên PostgreSQL: tạo job trong cùng CSDL với sơ đồ, nên không có lỗi
 * ghi kép giữa dữ liệu và hàng đợi; nhiều worker cùng lấy việc mà không giành nhau một job.
 */
public interface ExportJobRepository {

    /**
     * Tạo job ở trạng thái chờ, chép tên, loại, version và nội dung hiện tại của sơ đồ ngay trong CSDL. Rỗng nếu sơ đồ
     * không còn.
     */
    Optional<ExportJob> create(UUID jobId, UUID diagramId, ExportFormat format, UUID requestedBy, Instant createdAt);

    /**
     * Số job chưa xong (đang chờ hoặc đang vẽ) của một người yêu cầu; người không đăng nhập (chỉ cầm link) thì tính
     * theo sơ đồ.
     */
    int countPending(UUID requestedBy, UUID diagramId);

    /** Trạng thái một job, không kèm nội dung hay file. */
    Optional<ExportJob> findById(UUID jobId);

    /** File của một job đã xong. */
    Optional<byte[]> findResult(UUID jobId);

    /**
     * Lấy job chờ lâu nhất (hoặc job đang vẽ đã quá hạn giữ việc), chuyển sang đang vẽ, tăng số lần thử và giữ việc
     * trong {@code lease}. Nhiều worker gọi cùng lúc không bao giờ lấy trùng một job.
     */
    Optional<ClaimedExport> claimNext(Duration lease);

    /** Lưu file và chuyển sang xong; false nếu job không còn ở lần thử {@code attempt} (đã bị lấy lại). */
    boolean complete(UUID jobId, int attempt, byte[] content);

    /**
     * Vẽ không được: {@code retry} thì trả job về hàng đợi, không thì chuyển sang thất bại. False nếu job không còn ở
     * lần thử {@code attempt}.
     */
    boolean fail(UUID jobId, int attempt, String error, boolean retry);

    /** Xóa mọi job tạo trước {@code cutoff} (kể cả file); trả số job đã xóa. */
    int deleteCreatedBefore(Instant cutoff);
}
