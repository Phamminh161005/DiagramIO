package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Bảo vệ phần đăng nhập (B5, ADR-0007) qua HTTP, với giới hạn theo địa chỉ thấp (3 lần mỗi giờ) và giới hạn số lần sai
 * theo email như thật (5 lần mỗi 15 phút).
 *
 * <p>Test gọi app từ 127.0.0.1, một proxy tin cậy theo mặc định, nên app lấy địa chỉ client từ {@code X-Forwarded-For}
 * như khi đứng sau Nginx: mỗi test (và mỗi "client" trong một test) dùng một địa chỉ riêng, các bucket không lẫn nhau.
 */
@TestPropertySource(properties = {
        "diagramio.rate-limit.credentials-per-ip.capacity=3",
        "diagramio.rate-limit.credentials-per-ip.period=1h",
        "diagramio.rate-limit.refresh-per-ip.capacity=3",
        "diagramio.rate-limit.refresh-per-ip.period=1h"})
class RateLimitE2eTest extends E2eTestBase {

    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger(1);

    // ------------------------------------------------------------------ theo địa chỉ client

    @Test
    void credentialsLimitIsSharedByLoginAndRegisterPerClientAddress() {
        String client = newAddress();
        String user = "r" + uniq();
        String email = user + "@e2e.test";

        assertStatus(from(client, post(API + "/auth/register")
                .json(obj("username", user, "email", email, "password", PASSWORD))), 201);
        assertStatus(from(client, post(API + "/auth/login").json(obj("email", email, "password", PASSWORD))), 200);
        assertError(from(client, post(API + "/auth/login").json(obj("email", email, "password", "wrong-pass"))), 401);

        Res blocked = from(client, post(API + "/auth/login").json(obj("email", email, "password", PASSWORD)));

        assertError(blocked, 429);
        assertThat(blocked.json().path("error").asText()).isEqualTo("Too Many Requests");
        assertThat(blocked.json().path("message").asText()).isEqualTo("Too many requests, try again later");
        assertThat(blocked.json().path("path").asText()).isEqualTo(API + "/auth/login");
        // Một token mỗi 20 phút
        assertThat(Long.parseLong(blocked.header("Retry-After"))).isBetween(1L, 1200L);
        // Bucket chung: đăng ký cũng bị chặn; client khác thì không
        assertError(from(client, post(API + "/auth/register")
                .json(obj("username", "x" + uniq(), "email", uniq() + "@e2e.test", "password", PASSWORD))), 429);
        assertStatus(from(newAddress(), post(API + "/auth/login")
                .json(obj("email", email, "password", PASSWORD))), 200);
    }

    @Test
    void blockedClientStillReachesEveryOtherEndpoint() {
        String client = newAddress();
        Actor actor = freshUser();
        for (int i = 0; i < 3; i++) {
            from(client, post(API + "/auth/login").json(obj("email", actor.email(), "password", PASSWORD)));
        }
        assertError(from(client, post(API + "/auth/login")
                .json(obj("email", actor.email(), "password", PASSWORD))), 429);

        assertStatus(from(client, get(API + "/users/me").bearer(actor.accessToken())), 200);
        assertStatus(from(client, post(API + "/diagrams").bearer(actor.accessToken())
                .json(obj("title", "Still works", "diagramType", "UML"))), 201);
        assertStatus(from(client, get(API + "/health")), 200);
    }

    @Test
    void refreshTokenHasItsOwnLimitPerClientAddress() {
        String client = newAddress();
        Actor actor = freshUser();
        String refresh = actor.refreshToken();
        for (int i = 0; i < 3; i++) {
            Res rotated = from(client, post(API + "/auth/refresh-token").json(obj("refreshToken", refresh)));
            assertStatus(rotated, 200);
            refresh = rotated.json().path("refreshToken").asText();
        }

        Res blocked = from(client, post(API + "/auth/refresh-token").json(obj("refreshToken", refresh)));

        assertError(blocked, 429);
        assertThat(blocked.header("Retry-After")).isNotNull();
        // Bị chặn trước khi tới phần xử lý: token chưa bị dùng, vẫn đổi được từ địa chỉ khác
        assertStatus(from(newAddress(), post(API + "/auth/refresh-token").json(obj("refreshToken", refresh))), 200);
        // Giới hạn đăng nhập của cùng địa chỉ là bucket khác, vẫn còn nguyên
        assertStatus(from(client, post(API + "/auth/login").json(obj("email", actor.email(), "password", PASSWORD))),
                200);
    }

    // ------------------------------------------------------------------ số lần sai theo email

    @Test
    void sixthWrongPasswordForAnEmailIsBlockedWhateverTheAddress() {
        Actor victim = freshUser();
        for (int i = 0; i < 5; i++) {
            assertError(loginFrom(newAddress(), victim.email(), "wrong-pass-" + i), 401);
        }

        Res blocked = loginFrom(newAddress(), victim.email(), "wrong-pass-6");

        assertError(blocked, 429);
        assertThat(blocked.json().path("message").asText())
                .isEqualTo("Too many failed login attempts for this account, try again later");
        // Một lần thử mỗi 3 phút sau khi bị chặn
        assertThat(Long.parseLong(blocked.header("Retry-After"))).isBetween(1L, 180L);
        // Đúng mật khẩu cũng phải chờ (ADR-0007: cái giá của việc chặn dò mật khẩu)
        assertError(loginFrom(newAddress(), victim.email(), PASSWORD), 429);
        // Email viết khác (hoa thường, khoảng trắng) vẫn là cùng một tài khoản
        assertError(loginFrom(newAddress(), "  " + victim.email().toUpperCase() + " ", PASSWORD), 429);
        // Phiên đã đăng nhập không bị ảnh hưởng
        assertStatus(get(API + "/users/me").bearer(victim.accessToken()).send(), 200);
    }

    @Test
    void successfulLoginForgetsEarlierFailures() {
        Actor user = freshUser();
        for (int i = 0; i < 4; i++) {
            assertError(loginFrom(newAddress(), user.email(), "wrong-pass"), 401);
        }
        assertStatus(loginFrom(newAddress(), user.email(), PASSWORD), 200);

        for (int i = 0; i < 5; i++) {
            assertError(loginFrom(newAddress(), user.email(), "wrong-pass"), 401);
        }
        assertError(loginFrom(newAddress(), user.email(), "wrong-pass"), 429);
    }

    @Test
    void unknownEmailIsBlockedJustLikeARegisteredOne() {
        // 429 không cho biết email nào đã đăng ký
        String unknown = "nobody-" + uniq() + "@e2e.test";
        for (int i = 0; i < 5; i++) {
            assertError(loginFrom(newAddress(), unknown, PASSWORD), 401);
        }
        assertError(loginFrom(newAddress(), unknown, PASSWORD), 429);
    }

    // ------------------------------------------------------------------ helpers

    /** Như registerAndLogin(), từ một địa chỉ riêng: 127.0.0.1 chỉ có 3 lần mỗi giờ như mọi địa chỉ khác. */
    private Actor freshUser() {
        String client = newAddress();
        String user = "r" + uniq();
        String email = user + "@e2e.test";
        Res registered = from(client, post(API + "/auth/register")
                .json(obj("username", user, "email", email, "password", PASSWORD)));
        assertStatus(registered, 201);
        Res login = loginFrom(client, email, PASSWORD);
        assertStatus(login, 200);
        return new Actor(registered.json().path("id").asText(), email, user,
                login.json().path("accessToken").asText(), login.json().path("refreshToken").asText(), null);
    }

    private Res loginFrom(String client, String email, String password) {
        return from(client, post(API + "/auth/login").json(obj("email", email, "password", password)));
    }

    /** Gửi request như thể Nginx chuyển tiếp từ client có địa chỉ {@code client}. */
    private static Res from(String client, Req request) {
        return request.header("X-Forwarded-For", client).send();
    }

    /** Địa chỉ trong dải dành cho tài liệu (RFC 5737), mỗi lần một địa chỉ mới. */
    private static String newAddress() {
        int n = NEXT_ADDRESS.getAndIncrement();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }
}
