package com.diagramio.api.auth;

import com.diagramio.api.CurrentUser;
import com.diagramio.api.auth.dto.LoginRequest;
import com.diagramio.api.auth.dto.RefreshTokenRequest;
import com.diagramio.api.auth.dto.RegisterRequest;
import com.diagramio.api.auth.dto.TokenResponse;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.user.dto.UserResponse;
import com.diagramio.config.OpenApiConfig;
import com.diagramio.domain.auth.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth", description = "Đăng ký, đăng nhập, refresh token, đăng xuất")
public class AuthController {

    // B5 (ADR-0007): giới hạn tần suất (429) và bulkhead của phép băm mật khẩu (503), đều kèm Retry-After
    private static final String PER_ADDRESS = "Quá nhiều request từ cùng một địa chỉ client (đăng nhập và đăng ký dùng "
            + "chung giới hạn, mặc định 20 lần mỗi phút; refresh token 60 lần mỗi phút)";
    private static final String HASHING_BUSY = "Đang có quá nhiều phép băm mật khẩu chạy cùng lúc; thử lại sau "
            + "Retry-After giây";

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    @SecurityRequirements
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Đăng ký tài khoản mới")
    @ApiResponse(responseCode = "201", description = "Đã tạo tài khoản")
    @ApiResponse(responseCode = "400", description = "Thiếu trường, email sai định dạng, mật khẩu ngoài 8-72 ký tự",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "Email hoặc username đã tồn tại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = PER_ADDRESS,
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = HASHING_BUSY,
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return UserResponse.from(authService.register(request.username(), request.email(), request.password()));
    }

    @PostMapping("/login")
    @SecurityRequirements
    @Operation(summary = "Đăng nhập bằng email/mật khẩu, cấp access token và refresh token")
    @ApiResponse(responseCode = "200", description = "Cặp access token và refresh token")
    @ApiResponse(responseCode = "400", description = "Thiếu email hoặc mật khẩu",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Sai email hoặc mật khẩu",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = PER_ADDRESS + "; hoặc email này đã đăng nhập sai liên tiếp quá "
            + "nhiều lần (mặc định 5 lần, sau đó một lần mỗi 3 phút). Khi đó cả mật khẩu đúng cũng phải chờ; đăng nhập "
            + "đúng thì số lần sai được xóa. Email chưa đăng ký cũng bị đếm như vậy",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = HASHING_BUSY + "; lần thử này không bị tính là sai",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return TokenResponse.from(authService.login(request.email(), request.password()));
    }

    @PostMapping("/refresh-token")
    @SecurityRequirements
    @Operation(summary = "Đổi refresh token lấy cặp token mới (token cũ bị thu hồi)",
            description = "Token mới thuộc cùng phiên đăng nhập với token cũ. Gửi lại một token đã đổi (hoặc đã đăng "
                    + "xuất) nghĩa là có hai bên cùng cầm nó: mọi refresh token của phiên đó bị thu hồi, kể cả token "
                    + "mới nhất, và người dùng phải đăng nhập lại (OAuth 2.0 Security BCP). Hai request đồng thời cùng "
                    + "một token cũng vậy: client nên chỉ refresh một lần tại một thời điểm.")
    @ApiResponse(responseCode = "200", description = "Cặp token mới")
    @ApiResponse(responseCode = "400", description = "Thiếu refresh token",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Refresh token sai, hết hạn hoặc đã dùng (đã dùng thì cả phiên "
            + "đăng nhập bị thu hồi)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = PER_ADDRESS,
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Số giây nên chờ trước khi thử lại",
                    schema = @Schema(types = "integer")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public TokenResponse refreshToken(@Valid @RequestBody RefreshTokenRequest request) {
        return TokenResponse.from(authService.refresh(request.refreshToken()));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Đăng xuất: thu hồi refresh token hiện tại và mọi token cùng phiên đăng nhập",
            description = "Các phiên đăng nhập khác của người dùng (thiết bị khác) không bị ảnh hưởng. Access token đã "
                    + "cấp vẫn dùng được tới khi hết hạn (15 phút).")
    @ApiResponse(responseCode = "204", description = "Đã thu hồi refresh token của phiên")
    @ApiResponse(responseCode = "400", description = "Thiếu refresh token",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập (chỉ cầm token chia sẻ là chưa đủ)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    public void logout(@CurrentUser UUID userId, @Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(userId, request.refreshToken());
    }
}
