package com.diagramio.api.collab.dto;

import com.diagramio.domain.collab.CollaborationService.OperationsResult;
import com.diagramio.domain.collab.DiagramEditor.Rejection;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Kết quả một lần PATCH: version sau khi áp, chỉ số (trong {@code ops}) các thao tác đã áp và bị từ chối. */
public record ApplyOperationsResponse(
        @Schema(description = "Version sau khi áp; bằng version cũ nếu không thao tác nào áp được", example = "42")
        int version,
        @Schema(description = "Chỉ số các thao tác đã áp", example = "[0, 2]")
        List<Integer> applied,
        List<RejectedOperation> rejected) {

    /** Thao tác không áp được trên trạng thái hiện tại (phần tử đã bị xóa, id đã có...). */
    public record RejectedOperation(
            @Schema(example = "1") int index,
            @Schema(example = "node n3 does not exist") String reason) {
    }

    public static ApplyOperationsResponse from(OperationsResult result) {
        return new ApplyOperationsResponse(result.version(), result.applied(), result.rejected().stream()
                .map((Rejection r) -> new RejectedOperation(r.index(), r.reason())).toList());
    }
}
