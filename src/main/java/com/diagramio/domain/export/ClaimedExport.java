package com.diagramio.domain.export;

import java.util.UUID;

/**
 * Một job worker vừa lấy được khỏi hàng đợi. {@code attempt} là số lần thử của lần lấy này (1, 2...): nó đóng vai
 * "fencing token", lần ghi kết quả chỉ có hiệu lực khi job vẫn đang ở đúng lần thử đó. Worker giữ việc quá hạn (chậm,
 * hoặc bị coi là đã chết) mà job đã được worker khác lấy lại thì kết quả của nó bị bỏ qua.
 */
public record ClaimedExport(UUID jobId, int attempt, ExportFormat format, ExportSource source) {
}
