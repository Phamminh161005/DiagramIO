package com.diagramio.infrastructure.security;

import com.diagramio.domain.auth.TokenIssuer;
import com.diagramio.domain.user.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

/**
 * Tạo và kiểm tra access token (JWT ký HMAC; jjwt chọn HS256/384/512 theo độ dài khóa).
 * subject = id người dùng.
 */
@Component
public class JwtTokenProvider implements TokenIssuer {

    private final SecretKey key;
    private final Duration accessTokenTtl;
    private final Clock clock;

    public JwtTokenProvider(JwtProperties properties, Clock clock) {
        // Khóa ngắn hơn 32 byte bị jjwt từ chối ngay khi khởi động (WeakKeyException)
        this.key = Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
        this.accessTokenTtl = Duration.ofMinutes(properties.accessTokenMinutes());
        this.clock = clock;
    }

    @Override
    public String issueAccessToken(User user) {
        Instant now = clock.instant();
        return Jwts.builder()
                .subject(user.id().toString())
                .claim("username", user.username())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessTokenTtl)))
                .signWith(key)
                .compact();
    }

    /** Id người dùng nếu token hợp lệ (đúng chữ ký, chưa hết hạn); rỗng trong mọi trường hợp khác. */
    public Optional<UUID> parseUserId(String token) {
        return parse(token).map(VerifiedToken::userId);
    }

    /**
     * Id người dùng và thời điểm hết hạn nếu token hợp lệ; rỗng trong mọi trường hợp khác. Phiên WebSocket (B8) dùng
     * thời điểm hết hạn để tự đóng khi token hết hạn.
     */
    public Optional<VerifiedToken> parse(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .clock(() -> Date.from(clock.instant()))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            if (claims.getSubject() == null) {
                return Optional.empty();
            }
            Date expiration = claims.getExpiration();
            return Optional.of(new VerifiedToken(UUID.fromString(claims.getSubject()),
                    expiration == null ? null : expiration.toInstant()));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Access token đã kiểm tra: người dùng và thời điểm hết hạn (null nếu token không có hạn). */
    public record VerifiedToken(UUID userId, Instant expiresAt) {
    }
}
