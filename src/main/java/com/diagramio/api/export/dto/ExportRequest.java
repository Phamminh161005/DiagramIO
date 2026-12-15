package com.diagramio.api.export.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

public record ExportRequest(
        @Schema(description = "Định dạng file", allowableValues = {"svg", "png", "pdf", "json"}, example = "png")
        @NotBlank
        String format) {
}
