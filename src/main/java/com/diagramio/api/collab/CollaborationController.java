package com.diagramio.api.collab;

import com.diagramio.api.ConditionalRequests;
import com.diagramio.api.collab.dto.ApplyOperationsRequest;
import com.diagramio.api.collab.dto.ApplyOperationsResponse;
import com.diagramio.api.collab.dto.OperationsSinceResponse;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.collab.CollaborationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cộng tác theo thao tác (B8, ADR-0010): sửa sơ đồ bằng từng thao tác trên phần tử và bắt kịp các thao tác đã lỡ.
 * Sự kiện tới qua WebSocket (STOMP, {@code /api/v1/ws}, topic {@code /topic/diagrams/{id}}).
 */
@RestController
@RequestMapping("/api/v1/diagrams/{id}")
@Tag(name = "Collaboration", description = "Sửa sơ đồ theo thao tác trên từng phần tử, bắt kịp thao tác đã lỡ. "
        + "Sự kiện thời gian thực: WebSocket STOMP tại /api/v1/ws, gửi Authorization: Bearer <token> hoặc "
        + "X-Share-Token trong khung CONNECT, rồi SUBSCRIBE /topic/diagrams/{id}.")
@ApiResponse(responseCode = "401", description = "Chưa đăng nhập và không có link",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "403", description = "Không đủ quyền với sơ đồ",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "404", description = "Không tìm thấy sơ đồ",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
public class CollaborationController {

    private final CollaborationService collaborationService;

    public CollaborationController(CollaborationService collaborationService) {
        this.collaborationService = collaborationService;
    }

    @PatchMapping("/content")
    @Operation(summary = "Sửa sơ đồ bằng một lô thao tác",
            description = "Owner hoặc người có link edit. Thao tác: node.add {node}, node.update {id, set, unset}, "
                    + "node.remove {id} (xóa luôn các edge nối vào), edge.add {edge: id, source, target}, "
                    + "edge.update {id, set, unset}, edge.remove {id}. Áp lần lượt lên bản mới nhất, version tăng 1; "
                    + "hai người sửa hai phần tử khác nhau không bao giờ nhận 409, sửa cùng một trường thì lần áp "
                    + "sau thắng. Thao tác lên phần tử không còn (hay add trùng id) chỉ bị từ chối riêng nó, trong "
                    + "rejected. Thao tác sai cấu trúc, hay nội dung sau khi áp vượt 2 MB: 400, không ghi gì.")
    @ApiResponse(responseCode = "200", description = "Đã áp; ETag là của version mới",
            headers = @Header(name = HttpHeaders.ETAG, description = "W/\"<version>\"",
                    schema = @Schema(types = "string")))
    @ApiResponse(responseCode = "400", description = "Thao tác sai cấu trúc, hoặc sơ đồ sau khi áp vượt 2 MB",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "baseVersion lớn hơn version hiện tại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<ApplyOperationsResponse> applyOperations(@PathVariable UUID id,
                                                                   @Valid @RequestBody ApplyOperationsRequest request,
                                                                   Caller caller) {
        CollaborationService.OperationsResult result = collaborationService.applyOperations(id,
                request.baseVersion(), request.ops(), request.clientId(), caller);
        return ResponseEntity.ok()
                .eTag(ConditionalRequests.diagramEtag(result.version()))
                .body(ApplyOperationsResponse.from(result));
    }

    @GetMapping("/ops")
    @Operation(summary = "Các thao tác sau một version",
            description = "Owner hoặc người có link (view/edit), hay tài khoản bất kỳ với sơ đồ công khai; khách vô "
                    + "danh 401 kể cả với sơ đồ công khai (như WebSocket, lịch sử phiên bản). Cho client "
                    + "lỡ sự kiện (thấy version nhảy cóc) bắt kịp: áp các lô theo thứ tự là tới version hiện tại. "
                    + "410 khi không bắt kịp được bằng nhật ký (có PUT hay khôi phục ở giữa, lô đã quá cũ, hoặc "
                    + "tổng dung lượng lớn hơn cả sơ đồ): tải lại sơ đồ.")
    @ApiResponse(responseCode = "200", description = "Các lô thao tác sau since, theo thứ tự version")
    @ApiResponse(responseCode = "400", description = "since âm hoặc lớn hơn version hiện tại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "410", description = "Không bắt kịp được bằng nhật ký, tải lại sơ đồ",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public OperationsSinceResponse operationsSince(@PathVariable UUID id,
                                                   @Parameter(description = "Version client đang có", example = "41")
                                                   @RequestParam int since,
                                                   Caller caller) {
        return OperationsSinceResponse.from(collaborationService.operationsSince(id, since, caller));
    }
}
