package com.diagramio.domain.export;

import java.time.Instant;
import java.util.UUID;

/**
 * Một yêu cầu xuất sơ đồ (không kèm nội dung hay file). {@code diagramVersion} là version của sơ đồ tại lúc yêu cầu:
 * nội dung được chép vào job ngay khi tạo, nên file luôn đúng version đó dù sơ đồ đổi sau.
 */
public record ExportJob(UUID id, UUID diagramId, int diagramVersion, String title, ExportFormat format,
                        ExportStatus status, int attempts, String error, Instant createdAt, Instant startedAt,
                        Instant finishedAt) {
}
