package com.diagramio.domain.auth;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.TooManyRequestsException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.diagramio.domain.user.User;
import com.diagramio.domain.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Nghiệp vụ xác thực: đăng ký, đăng nhập, refresh (rotation), đăng xuất.
 *
 * <p>Bảo vệ tài nguyên (B5, ADR-0007): đăng nhập sai liên tiếp bị giới hạn theo email ({@code loginFailureLimit});
 * refresh token đã thu hồi mà bị gửi lại thì cả họ token bị thu hồi.
 */
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    // Logger của JDK (domain chỉ dùng Java thuần); Spring Boot chuyển nó sang Logback như mọi log khác
    private static final System.Logger LOG = System.getLogger(AuthService.class.getName());
    private static final String INVALID_REFRESH = "Invalid or expired refresh token";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordHasher passwordHasher;
    private final TokenIssuer tokenIssuer;
    private final TransactionRunner transactionRunner;
    private final Duration refreshTokenTtl;
    private final Clock clock;
    private final RateLimiter rateLimiter;
    private final RateLimit loginFailureLimit;

    public AuthService(UserRepository userRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       PasswordHasher passwordHasher,
                       TokenIssuer tokenIssuer,
                       TransactionRunner transactionRunner,
                       Duration refreshTokenTtl,
                       Clock clock,
                       RateLimiter rateLimiter,
                       RateLimit loginFailureLimit) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordHasher = passwordHasher;
        this.tokenIssuer = tokenIssuer;
        this.transactionRunner = transactionRunner;
        this.refreshTokenTtl = refreshTokenTtl;
        this.clock = clock;
        this.rateLimiter = rateLimiter;
        this.loginFailureLimit = loginFailureLimit;
    }

    public User register(String username, String email, String rawPassword) {
        String normalizedEmail = normalizeEmail(email);
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new ConflictException("Email is already registered");
        }
        if (userRepository.existsByUsername(username)) {
            throw new ConflictException("Username is already taken");
        }
        User user = new User(UUID.randomUUID(), username, normalizedEmail, passwordHasher.hash(rawPassword),
                clock.instant());
        return userRepository.insert(user);
    }

    /**
     * Mỗi lần thử lấy một token trong bucket của email TRƯỚC khi kiểm tra mật khẩu, nên hết token thì bị từ chối (429)
     * mà không tốn phép băm nào, kể cả khi nhiều request của cùng email chạy song song. Đăng nhập đúng đưa bucket về
     * đầy: chỉ các lần sai liên tiếp bị đếm. Lần thử mà mật khẩu chưa kịp được kiểm tra (quá nhiều phép băm đang chạy,
     * lỗi CSDL) thì được trả lại token. Email không tồn tại cũng bị đếm như mọi email khác, để 429 không lộ email nào
     * đã đăng ký; khóa của bucket là bản băm của email.
     */
    public AuthTokens login(String email, String rawPassword) {
        String normalizedEmail = normalizeEmail(email);
        String attemptsKey = hash(normalizedEmail);
        RateLimiter.Decision attempt = rateLimiter.tryConsume(attemptsKey, loginFailureLimit);
        if (!attempt.allowed()) {
            throw new TooManyRequestsException("Too many failed login attempts for this account, try again later",
                    attempt.retryAfter());
        }
        Optional<User> user;
        try {
            // Cùng một thông báo cho sai email và sai mật khẩu, để không lộ email nào đã đăng ký
            user = userRepository.findByEmail(normalizedEmail)
                    .filter(u -> passwordHasher.matches(rawPassword, u.passwordHash()));
        } catch (RuntimeException notChecked) {
            rateLimiter.refund(attemptsKey, loginFailureLimit);
            throw notChecked;
        }
        if (user.isEmpty()) {
            throw new UnauthorizedException("Invalid email or password");
        }
        rateLimiter.reset(attemptsKey, loginFailureLimit);
        return issueTokens(user.get(), UUID.randomUUID());
    }

    /**
     * Đổi refresh token lấy cặp token mới; token cũ bị thu hồi ngay (rotation), token mới thuộc cùng họ.
     * Thu hồi token cũ và lưu token mới nằm trong một transaction: lỗi giữa chừng thì không mất cả hai.
     *
     * <p>Token đã thu hồi mà bị gửi lại (đã dùng để refresh, hoặc đã đăng xuất) nghĩa là có hai bên cùng cầm nó: thu
     * hồi mọi token còn dùng được của họ, kể cả token mới nhất trong tay người dùng thật, rồi trả 401 (OAuth 2.0
     * Security BCP). Hai request đồng thời cùng một token cũng vậy: câu UPDATE có điều kiện chỉ để một request thắng,
     * request thua thu hồi cả họ (gồm token request kia vừa nhận). Việc thu hồi họ được commit trước khi trả 401.
     */
    public AuthTokens refresh(String rawRefreshToken) {
        String tokenHash = hash(rawRefreshToken);
        Rotation rotation = transactionRunner.inTransaction(() -> rotate(tokenHash));
        if (rotation.tokens() == null) {
            throw new UnauthorizedException(INVALID_REFRESH);
        }
        return rotation.tokens();
    }

    /**
     * Kết thúc phiên đăng nhập của refresh token được gửi lên: thu hồi cả họ của nó, chỉ khi token thuộc người đang
     * đăng nhập. Token không tồn tại hoặc của người khác thì bỏ qua.
     */
    public void logout(UUID userId, String rawRefreshToken) {
        refreshTokenRepository.findByTokenHash(hash(rawRefreshToken))
                .filter(t -> t.userId().equals(userId))
                .ifPresent(t -> refreshTokenRepository.revokeFamily(t.familyId()));
    }

    private Rotation rotate(String tokenHash) {
        RefreshToken current = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new UnauthorizedException(INVALID_REFRESH));
        if (current.revoked()) {
            return reused(current);
        }
        if (!current.isUsable(clock.instant())) {
            throw new UnauthorizedException(INVALID_REFRESH);
        }
        if (!refreshTokenRepository.revoke(current.id())) {
            return reused(current);
        }
        User user = userRepository.findById(current.userId())
                .orElseThrow(() -> new UnauthorizedException(INVALID_REFRESH));
        return new Rotation(issueTokens(user, current.familyId()));
    }

    private Rotation reused(RefreshToken token) {
        int revoked = refreshTokenRepository.revokeFamily(token.familyId());
        LOG.log(System.Logger.Level.WARNING,
                "Refresh token reused for user {0}: revoked {1} active token(s) of family {2}",
                token.userId(), revoked, token.familyId());
        return Rotation.REUSED;
    }

    /** Kết quả trong transaction của refresh: cặp token mới, hoặc không có gì khi token bị dùng lại. */
    private record Rotation(AuthTokens tokens) {
        static final Rotation REUSED = new Rotation(null);
    }

    private AuthTokens issueTokens(User user, UUID familyId) {
        String rawRefreshToken = generateRefreshToken();
        Instant expiresAt = clock.instant().plus(refreshTokenTtl);
        refreshTokenRepository.insert(new RefreshToken(UUID.randomUUID(), user.id(), hash(rawRefreshToken), familyId,
                expiresAt, false));
        return new AuthTokens(tokenIssuer.issueAccessToken(user), rawRefreshToken);
    }

    private static String generateRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
