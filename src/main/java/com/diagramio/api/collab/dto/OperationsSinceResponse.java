package com.diagramio.api.collab.dto;

import com.diagramio.api.RawJsonSerializer;
import com.diagramio.domain.collab.DiagramOperationLog;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Các lô thao tác sau mốc {@code since}, theo thứ tự version: áp lần lượt là tới {@code version}. */
public record OperationsSinceResponse(
        @Schema(description = "Version hiện tại của sơ đồ", example = "45") int version,
        List<Batch> batches) {

    /** Một lần PATCH: trạng thái {@code version} = trạng thái {@code version - 1} + {@code ops}. */
    public record Batch(
            @Schema(example = "44") int version,
            @JsonSerialize(using = RawJsonSerializer.class)
            @Schema(description = "Các thao tác đã áp của lần PATCH, dạng như trong request",
                    types = "array", implementation = Object.class)
            String ops,
            UUID actorId,
            String clientId,
            Instant createdAt) {
    }

    public static OperationsSinceResponse from(DiagramOperationLog.History history) {
        return new OperationsSinceResponse(history.currentVersion(), history.entries().stream()
                .map(e -> new Batch(e.version(), e.ops().json(), e.actorId(), e.clientId(), e.createdAt()))
                .toList());
    }
}
