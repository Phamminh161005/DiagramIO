package com.diagramio.api.collab.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Body của {@code PATCH /api/v1/diagrams/{id}/content} (B8). Cấu trúc từng thao tác do domain kiểm tra. */
public record ApplyOperationsRequest(
        @Schema(description = "Version của sơ đồ client đang thấy. Cũ hơn version hiện tại vẫn được áp (thao tác nhắm "
                + "vào từng phần tử); lớn hơn thì 409.", example = "41")
        @NotNull @Positive Integer baseVersion,
        @Schema(description = "1 tới 1000 thao tác, áp lần lượt", types = "array", implementation = Object.class,
                example = "[{\"op\": \"node.update\", \"id\": \"n7\", \"set\": {\"x\": 320}}]")
        @NotNull JsonNode ops,
        @Schema(description = "Id client tự đặt, được gửi kèm sự kiện để client nhận ra thao tác của chính mình",
                example = "tab-3f2a")
        @Size(min = 1, max = 64) String clientId) {
}
