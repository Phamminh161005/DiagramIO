package com.diagramio.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.ServiceUnavailableException;
import com.diagramio.domain.exception.TooManyRequestsException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.diagramio.domain.user.User;
import com.diagramio.domain.user.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-22T10:00:00Z");
    private static final User USER = new User(UUID.randomUUID(), "uet", "uet@gmail.com", "hashed:secret",
            NOW.minus(Duration.ofDays(30)));
    private static final RateLimit LOGIN_FAILURES = new RateLimit("login-email", 5, Duration.ofMinutes(15));

    private UserRepository userRepository;
    private RefreshTokenRepository refreshTokenRepository;
    private CountingRateLimiter rateLimiter;
    private AuthService authService;

    // Bộ băm giả: đếm số lần kiểm tra mật khẩu, và có thể bị cho từ chối như bulkhead đầy
    private int passwordChecks;
    private RuntimeException hasherFailure;

    // Runner giả: chạy thẳng khối code, đồng thời ghi lại để kiểm tra transaction được dùng đúng chỗ. Khối code kết
    // thúc bình thường thì transaction thật được commit, ném exception thì rollback
    private int transactionsStarted;
    private int transactionsCommitted;
    private boolean insideTransaction;
    private final List<Boolean> refreshTokenSavedInsideTransaction = new ArrayList<>();
    private final TransactionRunner recordingTransaction = new TransactionRunner() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            transactionsStarted++;
            insideTransaction = true;
            try {
                T result = work.get();
                transactionsCommitted++;
                return result;
            } finally {
                insideTransaction = false;
            }
        }
    };

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        refreshTokenRepository = mock(RefreshTokenRepository.class);
        rateLimiter = new CountingRateLimiter();
        PasswordHasher passwordHasher = new PasswordHasher() {
            @Override
            public String hash(String rawPassword) {
                return "hashed:" + rawPassword;
            }

            @Override
            public boolean matches(String rawPassword, String passwordHash) {
                passwordChecks++;
                if (hasherFailure != null) {
                    throw hasherFailure;
                }
                return passwordHash.equals("hashed:" + rawPassword);
            }
        };
        TokenIssuer tokenIssuer = user -> "access-for-" + user.username();
        authService = new AuthService(userRepository, refreshTokenRepository, passwordHasher, tokenIssuer,
                recordingTransaction, Duration.ofDays(7), Clock.fixed(NOW, ZoneOffset.UTC), rateLimiter,
                LOGIN_FAILURES);

        when(userRepository.insert(any())).thenAnswer(inv -> inv.getArgument(0));
        when(refreshTokenRepository.insert(any())).thenAnswer(inv -> {
            refreshTokenSavedInsideTransaction.add(insideTransaction);
            return inv.getArgument(0);
        });
        when(refreshTokenRepository.revoke(any())).thenAnswer(inv -> {
            refreshTokenSavedInsideTransaction.add(insideTransaction);
            return true;
        });
        when(refreshTokenRepository.revokeFamily(any())).thenAnswer(inv -> {
            refreshTokenSavedInsideTransaction.add(insideTransaction);
            return 1;
        });
    }

    // ---- register ----

    @Test
    void registerHashesPasswordAndNormalizesEmail() {
        User created = authService.register("minh", "  Minh@Gmail.COM ", "secret123");

        assertThat(created.id()).isNotNull();
        assertThat(created.email()).isEqualTo("minh@gmail.com");
        assertThat(created.passwordHash()).isEqualTo("hashed:secret123");
        assertThat(created.createdAt()).isEqualTo(NOW);
        verify(userRepository).insert(created);   // thêm mới bằng một câu INSERT, không qua merge
        verify(userRepository, never()).save(any());
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(userRepository.existsByEmail("uet@gmail.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.register("other", "uet@gmail.com", "secret123"))
                .isInstanceOf(ConflictException.class);
        verify(userRepository, never()).insert(any());
    }

    @Test
    void registerRejectsDuplicateUsername() {
        when(userRepository.existsByUsername("uet")).thenReturn(true);

        assertThatThrownBy(() -> authService.register("uet", "new@gmail.com", "secret123"))
                .isInstanceOf(ConflictException.class);
    }

    // ---- login ----

    @Test
    void loginReturnsTokensAndStoresOnlyHashOfRefreshToken() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        AuthTokens tokens = authService.login("UET@gmail.com", "secret");

        assertThat(tokens.accessToken()).isEqualTo("access-for-uet");
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).insert(saved.capture());
        assertThat(saved.getValue().tokenHash())
                .isNotEqualTo(tokens.refreshToken())
                .isEqualTo(AuthService.hash(tokens.refreshToken()));
        assertThat(saved.getValue().userId()).isEqualTo(USER.id());
        assertThat(saved.getValue().expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
        assertThat(saved.getValue().revoked()).isFalse();
        assertThat(saved.getValue().familyId()).isNotNull();
    }

    @Test
    void everyLoginStartsANewTokenFamily() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        authService.login("uet@gmail.com", "secret");
        authService.login("uet@gmail.com", "secret");

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository, times(2)).insert(saved.capture());
        assertThat(saved.getAllValues().get(0).familyId()).isNotEqualTo(saved.getAllValues().get(1).familyId());
    }

    @Test
    void loginRejectsWrongPassword() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        assertThatThrownBy(() -> authService.login("uet@gmail.com", "wrong"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository, never()).insert(any());
    }

    @Test
    void loginRejectsUnknownEmail() {
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login("nobody@gmail.com", "secret"))
                .isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void loginDoesNotNeedTransaction() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        authService.login("uet@gmail.com", "secret");

        assertThat(transactionsStarted).isZero(); // chỉ ghi một lần
    }

    // ---- login: giới hạn số lần sai theo email (B5) ----

    @Test
    void blocksTheSixthWrongPasswordBeforeCheckingIt() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> authService.login("uet@gmail.com", "wrong"))
                    .isInstanceOf(UnauthorizedException.class);
        }
        assertThat(passwordChecks).isEqualTo(5);

        assertThatThrownBy(() -> authService.login("uet@gmail.com", "wrong"))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        e -> assertThat(e.retryAfter()).isEqualTo(CountingRateLimiter.RETRY_AFTER));
        // Bị chặn trước khi tốn phép băm nào, và không đụng CSDL
        assertThat(passwordChecks).isEqualTo(5);
        verify(userRepository, times(5)).findByEmail(any());
    }

    @Test
    void blockedAccountRejectsEvenTheRightPasswordUntilTheBucketRefills() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));
        rateLimiter.exhaust(AuthService.hash("uet@gmail.com"), LOGIN_FAILURES);

        // Đúng mật khẩu cũng chờ: cho qua thì kẻ dò cứ thử tiếp, lần đoán trúng là vào được (ADR-0007)
        assertThatThrownBy(() -> authService.login("uet@gmail.com", "secret"))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(passwordChecks).isZero();
        verify(refreshTokenRepository, never()).insert(any());
    }

    @Test
    void successfulLoginForgetsEarlierFailures() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> authService.login("uet@gmail.com", "wrong"))
                    .isInstanceOf(UnauthorizedException.class);
        }

        authService.login("uet@gmail.com", "secret");

        assertThat(rateLimiter.remaining(AuthService.hash("uet@gmail.com"), LOGIN_FAILURES)).isEqualTo(5);
    }

    @Test
    void unknownEmailsAreCountedLikeRegisteredOnes() {
        // 429 không được lộ email nào đã đăng ký: email không tồn tại cũng bị chặn sau 5 lần
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> authService.login("nobody@gmail.com", "secret"))
                    .isInstanceOf(UnauthorizedException.class);
        }

        assertThatThrownBy(() -> authService.login("nobody@gmail.com", "secret"))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void attemptsAreCountedPerNormalizedEmailUnderItsHash() {
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(" UET@Gmail.com ", "x")).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> authService.login("uet@gmail.com", "x")).isInstanceOf(UnauthorizedException.class);

        // Một bucket cho cả hai cách viết, và khóa không chứa email (khóa nằm trên Redis khi chạy nhiều instance)
        assertThat(rateLimiter.keys()).containsExactly("login-email:" + AuthService.hash("uet@gmail.com"));
        assertThat(rateLimiter.remaining(AuthService.hash("uet@gmail.com"), LOGIN_FAILURES)).isEqualTo(3);
    }

    @Test
    void attemptRejectedByTheHashingBulkheadIsGivenBack() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));
        hasherFailure = new ServiceUnavailableException("busy");

        assertThatThrownBy(() -> authService.login("uet@gmail.com", "secret"))
                .isSameAs(hasherFailure);

        // Mật khẩu chưa được kiểm tra: lần thử này không bị tính là sai
        assertThat(rateLimiter.remaining(AuthService.hash("uet@gmail.com"), LOGIN_FAILURES)).isEqualTo(5);
    }

    @Test
    void attemptFailingOnTheDatabaseIsGivenBack() {
        RuntimeException databaseDown = new IllegalStateException("database down");
        when(userRepository.findByEmail("uet@gmail.com")).thenThrow(databaseDown);

        assertThatThrownBy(() -> authService.login("uet@gmail.com", "secret")).isSameAs(databaseDown);

        assertThat(rateLimiter.remaining(AuthService.hash("uet@gmail.com"), LOGIN_FAILURES)).isEqualTo(5);
    }

    // ---- refresh ----

    @Test
    void refreshRevokesOldTokenAndIssuesNewOneInTheSameFamily() {
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), false);
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));

        AuthTokens tokens = authService.refresh("old-token");

        assertThat(tokens.refreshToken()).isNotEqualTo("old-token");
        verify(refreshTokenRepository).revoke(stored.id());
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).insert(saved.capture());
        assertThat(saved.getValue().id()).isNotEqualTo(stored.id());
        assertThat(saved.getValue().tokenHash()).isEqualTo(AuthService.hash(tokens.refreshToken()));
        assertThat(saved.getValue().familyId()).isEqualTo(stored.familyId());
        assertThat(saved.getValue().revoked()).isFalse();
        verify(refreshTokenRepository, never()).revokeFamily(any());
    }

    @Test
    void refreshRevokesAndSavesInsideOneTransaction() {
        storedToken("old-token", NOW.plusSeconds(60), false);
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));

        authService.refresh("old-token");

        assertThat(transactionsStarted).isEqualTo(1);
        // cả hai lần ghi (thu hồi token cũ, lưu token mới) đều nằm trong transaction
        assertThat(refreshTokenSavedInsideTransaction).containsExactly(true, true);
    }

    @Test
    void reusingARevokedTokenRevokesTheWholeFamily() {
        // Token đã đổi một lần mà bị gửi lại: hai bên cùng cầm nó, không biết bên nào là chủ
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), true);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);

        verify(refreshTokenRepository).revokeFamily(stored.familyId());
        verify(refreshTokenRepository, never()).revoke(any());
        verify(refreshTokenRepository, never()).insert(any());
        // Thu hồi họ nằm trong transaction, transaction đó được commit (không rollback vì 401), rồi mới trả 401
        assertThat(transactionsStarted).isEqualTo(1);
        assertThat(transactionsCommitted).isEqualTo(1);
        assertThat(refreshTokenSavedInsideTransaction).containsExactly(true);
    }

    @Test
    void reusingAnExpiredRevokedTokenStillRevokesTheFamily() {
        RefreshToken stored = storedToken("old-token", NOW.minusSeconds(1), true);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);

        verify(refreshTokenRepository).revokeFamily(stored.familyId());
    }

    @Test
    void refreshLosingTheRevokeRaceRevokesTheFamilyAndIssuesNothing() {
        // Hai request cùng một token: request kia đã thu hồi trước, câu UPDATE có điều kiện không đổi dòng nào. Bên
        // thua thu hồi cả họ, gồm token bên thắng vừa nhận
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), false);
        when(refreshTokenRepository.revoke(any())).thenReturn(false);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository).revokeFamily(stored.familyId());
        assertThat(transactionsCommitted).isEqualTo(1);
        verify(refreshTokenRepository, never()).insert(any());
        verify(userRepository, never()).findById(any());
    }

    @Test
    void refreshRejectsExpiredTokenWithoutTouchingTheFamily() {
        storedToken("old-token", NOW.minusSeconds(1), false);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository, never()).revoke(any());
        verify(refreshTokenRepository, never()).revokeFamily(any());
    }

    @Test
    void refreshRejectsUnknownToken() {
        when(refreshTokenRepository.findByTokenHash(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.refresh("made-up"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository, never()).revokeFamily(any());
    }

    // ---- logout ----

    @Test
    void logoutRevokesTheFamilyOfOwnToken() {
        RefreshToken stored = storedToken("my-token", NOW.plusSeconds(60), false);

        authService.logout(USER.id(), "my-token");

        // Cả họ: token cũ hơn của cùng phiên mà bị gửi lại sau đó cũng không đổi được token mới
        verify(refreshTokenRepository).revokeFamily(stored.familyId());
    }

    @Test
    void logoutIgnoresTokenOfAnotherUser() {
        storedToken("my-token", NOW.plusSeconds(60), false);

        authService.logout(UUID.randomUUID(), "my-token");

        verify(refreshTokenRepository, never()).revoke(any());
        verify(refreshTokenRepository, never()).revokeFamily(any());
    }

    @Test
    void logoutWithUnknownTokenDoesNothing() {
        when(refreshTokenRepository.findByTokenHash(any())).thenReturn(Optional.empty());

        authService.logout(USER.id(), "made-up");

        verify(refreshTokenRepository, never()).revoke(any());
        verify(refreshTokenRepository, never()).revokeFamily(any());
    }

    private RefreshToken storedToken(String rawToken, Instant expiresAt, boolean revoked) {
        RefreshToken token = new RefreshToken(UUID.randomUUID(), USER.id(), AuthService.hash(rawToken),
                UUID.randomUUID(), expiresAt, revoked);
        when(refreshTokenRepository.findByTokenHash(AuthService.hash(rawToken))).thenReturn(Optional.of(token));
        return token;
    }

    /** Bucket không nạp lại theo thời gian: đủ để kiểm tra lấy, trả, đặt lại token. */
    private static final class CountingRateLimiter implements RateLimiter {

        static final Duration RETRY_AFTER = Duration.ofMinutes(3);

        private final Map<String, Long> remaining = new HashMap<>();
        private final Set<String> keys = new HashSet<>();

        @Override
        public Decision tryConsume(String key, RateLimit limit) {
            String bucket = limit.name() + ':' + key;
            keys.add(bucket);
            long left = remaining.getOrDefault(bucket, limit.capacity());
            if (left < 1) {
                return Decision.rejected(RETRY_AFTER);
            }
            remaining.put(bucket, left - 1);
            return Decision.ALLOWED;
        }

        @Override
        public void refund(String key, RateLimit limit) {
            remaining.computeIfPresent(limit.name() + ':' + key, (k, left) -> Math.min(limit.capacity(), left + 1));
        }

        @Override
        public void reset(String key, RateLimit limit) {
            remaining.remove(limit.name() + ':' + key);
        }

        void exhaust(String key, RateLimit limit) {
            remaining.put(limit.name() + ':' + key, 0L);
        }

        long remaining(String key, RateLimit limit) {
            return remaining.getOrDefault(limit.name() + ':' + key, limit.capacity());
        }

        Set<String> keys() {
            return keys;
        }
    }
}
