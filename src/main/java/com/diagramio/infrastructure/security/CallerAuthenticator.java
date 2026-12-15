package com.diagramio.infrastructure.security;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.share.ShareService;
import java.time.Instant;
import java.util.Optional;

/**
 * Đổi thông tin xác thực client gửi thành {@link Caller}: access token JWT ("Bearer ...") rồi token chia sẻ (link). Một
 * chỗ kiểm token duy nhất cho cả request HTTP (JwtAuthenticationFilter, ShareTokenAuthenticationFilter) và phiên
 * WebSocket (lúc CONNECT và mỗi lần kiểm tra lại, B8), nên hai đường luôn cho cùng một người gọi.
 *
 * <p>Token sai, hết hạn hay link đã thu hồi thì bị bỏ qua (người gọi thiếu phần đó), không ném lỗi: endpoint, hay lúc
 * SUBSCRIBE, mới quyết định 401/403 theo quyền cần có.
 */
public final class CallerAuthenticator {

    public static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final ShareService shareService;

    public CallerAuthenticator(JwtTokenProvider jwtTokenProvider, ShareService shareService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.shareService = shareService;
    }

    /** Người gọi và thời điểm access token hết hạn (null nếu không có token hợp lệ). */
    public record Authenticated(Caller caller, Instant expiresAt) {
    }

    /** Người dùng của header {@code Authorization: Bearer <JWT>}, nếu token hợp lệ. */
    public Optional<JwtTokenProvider.VerifiedToken> user(String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            return Optional.empty();
        }
        return jwtTokenProvider.parse(authorization.substring(BEARER_PREFIX.length()).trim());
    }

    /**
     * Gộp quyền của token chia sẻ vào {@code caller} (giữ userId đã đăng nhập, để owner mở link của chính mình vẫn là
     * owner và người sửa được ghi vào updated_by). Không có token, token sai hay đã thu hồi thì trả nguyên
     * {@code caller}.
     */
    public Caller withShareToken(Caller caller, String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            return caller;
        }
        return shareService.resolveShareToken(shareToken)
                .map(share -> new Caller(caller.userId(), share.sharedDiagramId(), share.shareRole()))
                .orElse(caller);
    }

    /** Cả hai bước, cho phiên WebSocket (B8). */
    public Authenticated authenticate(String authorization, String shareToken) {
        Optional<JwtTokenProvider.VerifiedToken> user = user(authorization);
        Caller caller = user.map(token -> Caller.user(token.userId())).orElse(Caller.anonymous());
        return new Authenticated(withShareToken(caller, shareToken),
                user.map(JwtTokenProvider.VerifiedToken::expiresAt).orElse(null));
    }
}
