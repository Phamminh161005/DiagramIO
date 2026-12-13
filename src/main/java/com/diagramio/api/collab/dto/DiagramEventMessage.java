package com.diagramio.api.collab.dto;

import com.diagramio.api.RawJsonSerializer;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.util.UUID;

/**
 * Tin gửi tới {@code /topic/diagrams/{id}} (B8, ADR-0010):
 * <ul>
 *   <li>{@code ops}: trạng thái {@code version} = trạng thái {@code version - 1} + {@code ops}. Không có {@code ops}
 *       (lô quá lớn) thì lấy bằng {@code GET /api/v1/diagrams/{id}/ops?since=}.</li>
 *   <li>{@code replaced}: nội dung bị thay cả (PUT, khôi phục phiên bản), tải lại sơ đồ.</li>
 *   <li>{@code deleted}: sơ đồ đã bị xóa.</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DiagramEventMessage(
        String type,
        UUID diagramId,
        Integer version,
        @JsonSerialize(using = RawJsonSerializer.class) String ops,
        UUID actorId,
        String clientId) {
}
