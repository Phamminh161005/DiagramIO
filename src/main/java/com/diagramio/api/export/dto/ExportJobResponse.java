package com.diagramio.api.export.dto;

import com.diagramio.domain.export.ExportJob;
import com.diagramio.domain.export.ExportStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExportJobResponse(
        @Schema(description = "Mã job (UUID ngẫu nhiên)")
        UUID id,
        UUID diagramId,
        @Schema(allowableValues = {"svg", "png", "pdf", "json"})
        String format,
        @Schema(description = "queued: đang chờ; running: đang vẽ; done: xong, tải ở downloadUrl; failed: thất bại "
                + "sau số lần thử tối đa (xem error)", allowableValues = {"queued", "running", "done", "failed"})
        String status,
        @Schema(description = "Version của sơ đồ được xuất: nội dung lúc tạo job, sơ đồ đổi sau đó không ảnh hưởng")
        int renderedVersion,
        Instant createdAt,
        Instant finishedAt,
        @Schema(description = "Lý do thất bại (chỉ khi failed)")
        String error,
        @Schema(description = "Đường dẫn tải file (chỉ khi done)")
        String downloadUrl) {

    public static ExportJobResponse from(ExportJob job, String downloadUrl) {
        return new ExportJobResponse(job.id(), job.diagramId(), job.format().extension(), job.status().value(),
                job.diagramVersion(), job.createdAt(), job.finishedAt(),
                job.status() == ExportStatus.FAILED ? job.error() : null,
                job.status() == ExportStatus.DONE ? downloadUrl : null);
    }
}
