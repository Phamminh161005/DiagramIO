package com.diagramio.api.export;

import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.export.dto.ExportJobResponse;
import com.diagramio.api.export.dto.ExportRequest;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.export.ExportFile;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportJob;
import com.diagramio.domain.export.ExportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Xuất sơ đồ ra SVG, PNG, PDF, JSON (B6, ADR-0008). Mặc định bất đồng bộ (asynchronous request-reply): tạo job nhận
 * 202 kèm {@code Location} của job, hỏi trạng thái tới khi {@code done}, rồi tải file. Bản đồng bộ (vẽ ngay trong
 * request) chỉ bật khi {@code diagramio.export.mode=sync}, để đo so sánh.
 */
@RestController
@Tag(name = "Export", description = "Xuất sơ đồ ra SVG, PNG, PDF, JSON qua hàng đợi và worker riêng")
@ApiResponse(responseCode = "401", description = "Chưa đăng nhập và không có link của sơ đồ (khách xem sơ đồ công "
        + "khai cũng phải đăng nhập mới xuất được)",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "403", description = "Không đủ quyền với sơ đồ",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "404", description = "Không tìm thấy sơ đồ hoặc job, hoặc chế độ xuất này đang tắt",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
public class ExportController {

    private static final String RETRY_AFTER = Long.toString(ExportService.POLL_AFTER.toSeconds());

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    @PostMapping("/api/v1/diagrams/{id}/exports")
    @Operation(summary = "Yêu cầu xuất sơ đồ (bất đồng bộ)",
            description = "Xếp một job vào hàng đợi rồi trả ngay. Nội dung sơ đồ được chép vào job lúc này, nên file "
                    + "đúng version hiện tại dù sơ đồ đổi sau. Hỏi trạng thái ở Location (gợi ý mỗi Retry-After giây). "
                    + "Người xem được sơ đồ và có tài khoản hoặc link của sơ đồ.")
    @ApiResponse(responseCode = "202", description = "Đã nhận, job đang chờ", headers = {
            @Header(name = HttpHeaders.LOCATION, description = "Đường dẫn trạng thái job",
                    schema = @Schema(types = "string")),
            @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi hỏi trạng thái",
                    schema = @Schema(types = "integer"))})
    @ApiResponse(responseCode = "400", description = "format không phải svg, png, pdf, json",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = "Đã có quá nhiều job của bạn đang chờ (mặc định 5); thử lại khi "
            + "một job xong",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<ExportJobResponse> request(@PathVariable("id") UUID diagramId,
                                                     @Valid @RequestBody ExportRequest request, Caller caller) {
        ExportJob job = exportService.request(diagramId, caller, ExportFormat.parse(request.format()));
        URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/exports/{jobId}").buildAndExpand(job.id()).toUri();
        return ResponseEntity.accepted().location(location).header(HttpHeaders.RETRY_AFTER, RETRY_AFTER)
                .body(ExportJobResponse.from(job, downloadUrl(job)));
    }

    @GetMapping("/api/v1/exports/{jobId}")
    @Operation(summary = "Trạng thái một job xuất",
            description = "Ai xuất được sơ đồ thì xem được job của sơ đồ đó (kiểm tra lại quyền mỗi lần hỏi).")
    @ApiResponse(responseCode = "200", description = "Trạng thái; khi done có downloadUrl, khi failed có error. Job "
            + "chưa xong thì có Retry-After",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi hỏi lại",
                    schema = @Schema(types = "integer")))
    public ResponseEntity<ExportJobResponse> status(@PathVariable("jobId") UUID jobId, Caller caller) {
        ExportJob job = exportService.status(jobId, caller);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (!job.status().isFinished()) {
            response.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER);
        }
        return response.body(ExportJobResponse.from(job, downloadUrl(job)));
    }

    @GetMapping("/api/v1/exports/{jobId}/file")
    @Operation(summary = "Tải file của một job đã xong")
    @ApiResponse(responseCode = "200", description = "File (image/svg+xml, image/png, application/pdf hoặc "
            + "application/json), kèm Content-Disposition", content = @Content(mediaType = "application/octet-stream",
            schema = @Schema(types = "string", format = "binary")))
    @ApiResponse(responseCode = "409", description = "Job chưa xong hoặc đã thất bại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<byte[]> file(@PathVariable("jobId") UUID jobId, Caller caller) {
        return download(exportService.file(jobId, caller));
    }

    @GetMapping("/api/v1/diagrams/{id}/export")
    @Operation(summary = "Xuất sơ đồ ngay trong request (đồng bộ, để so sánh)",
            description = "Chỉ bật khi diagramio.export.mode=sync: vẽ trong luồng xử lý request, cách làm trước B6. "
                    + "Chế độ mặc định (bất đồng bộ) trả 404, dùng POST /api/v1/diagrams/{id}/exports.")
    @ApiResponse(responseCode = "200", description = "File, kèm Content-Disposition",
            content = @Content(mediaType = "application/octet-stream",
                    schema = @Schema(types = "string", format = "binary")))
    @ApiResponse(responseCode = "400", description = "format không phải svg, png, pdf, json",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<byte[]> exportNow(@PathVariable("id") UUID diagramId,
                                            @Parameter(description = "svg, png, pdf hoặc json")
                                            @RequestParam("format") String format,
                                            Caller caller) {
        return download(exportService.exportNow(diagramId, caller, ExportFormat.parse(format)));
    }

    private static ResponseEntity<byte[]> download(ExportFile file) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.format().contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(file.content());
    }

    private static String downloadUrl(ExportJob job) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/exports/{jobId}/file").buildAndExpand(job.id()).toUriString();
    }
}
