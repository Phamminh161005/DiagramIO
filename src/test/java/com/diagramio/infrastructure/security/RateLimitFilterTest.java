package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.diagramio.infrastructure.ratelimit.LocalRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private static final RateLimit CREDENTIALS = new RateLimit("ip-credentials", 2, Duration.ofMinutes(1));
    private static final RateLimit REFRESH = new RateLimit("ip-refresh", 1, Duration.ofMinutes(1));
    private static final Map<String, RateLimit> LIMITS = Map.of(
            "/api/v1/auth/login", CREDENTIALS,
            "/api/v1/auth/register", CREDENTIALS,
            "/api/v1/auth/refresh-token", REFRESH);

    private final RateLimiter limiter = new LocalRateLimiter(1000, Duration.ofMinutes(1));
    private final List<Duration> rejections = new ArrayList<>();
    private final RateLimitFilter.RejectionWriter writer = (request, response, retryAfter) -> {
        rejections.add(retryAfter);
        response.setStatus(429);
    };

    @Test
    void loginAndRegisterShareOneBucketPerClientAddress() throws Exception {
        assertThat(run(post("/api/v1/auth/login", "203.0.113.7"))).isEqualTo(200);
        assertThat(run(post("/api/v1/auth/register", "203.0.113.7"))).isEqualTo(200);

        assertThat(run(post("/api/v1/auth/login", "203.0.113.7"))).isEqualTo(429);
        assertThat(rejections).singleElement().satisfies(retryAfter ->
                assertThat(retryAfter).isBetween(Duration.ofSeconds(29), Duration.ofSeconds(30)));

        // Địa chỉ khác, và giới hạn khác (refresh) của cùng địa chỉ, không bị ảnh hưởng
        assertThat(run(post("/api/v1/auth/login", "203.0.113.8"))).isEqualTo(200);
        assertThat(run(post("/api/v1/auth/refresh-token", "203.0.113.7"))).isEqualTo(200);
        assertThat(run(post("/api/v1/auth/refresh-token", "203.0.113.7"))).isEqualTo(429);
    }

    @Test
    void onlyPostsToTheLimitedPathsAreCounted() throws Exception {
        RateLimitFilter filter = filter(null);
        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest get = request("GET", "/api/v1/auth/login", "203.0.113.7");
            MockHttpServletRequest otherPost = request("POST", "/api/v1/diagrams", "203.0.113.7");
            MockHttpServletRequest logout = request("POST", "/api/v1/auth/logout", "203.0.113.7");
            for (HttpServletRequest request : List.of(get, otherPost, logout)) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                MockFilterChain chain = new MockFilterChain();
                filter.doFilter(request, response, chain);
                assertThat(chain.getRequest()).isSameAs(request);
            }
        }
        assertThat(rejections).isEmpty();
        assertThat(run(post("/api/v1/auth/login", "203.0.113.7"))).isEqualTo(200);
    }

    @Test
    void pathIsMatchedAfterTheContainerNormalizedIt() throws Exception {
        // Servlet path và path info do container tách ra (đã giải mã, bỏ ;tham-số): khác cách viết vẫn là một endpoint
        MockHttpServletRequest withPathInfo = request("POST", "/api/v1/auth/login", "203.0.113.7");
        withPathInfo.setServletPath("/api/v1");
        withPathInfo.setPathInfo("/auth/login");
        RateLimitFilter filter = filter(null);
        for (int i = 0; i < 2; i++) {
            filter.doFilter(withPathInfo, new MockHttpServletResponse(), new MockFilterChain());
        }

        assertThat(run(post("/api/v1/auth/login", "203.0.113.7"))).isEqualTo(429);
    }

    @Test
    void benchHeaderReplacesTheAddressOnlyWhenConfigured() throws Exception {
        RateLimitFilter withHeader = filter("X-Bench-Client-Ip");
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest request = post("/api/v1/auth/login", "127.0.0.1");
            request.addHeader("X-Bench-Client-Ip", "10.1.0." + i);
            assertThat(status(withHeader, request)).isEqualTo(200);
        }
        // Mỗi giá trị header là một client riêng; thiếu header thì dùng địa chỉ thật
        assertThat(status(withHeader, post("/api/v1/auth/login", "127.0.0.1"))).isEqualTo(200);

        // Không cấu hình header thì header bị bỏ qua: client không tự chọn được địa chỉ
        RateLimitFilter withoutHeader = filter(null);
        MockHttpServletRequest spoofed = post("/api/v1/auth/login", "127.0.0.1");
        spoofed.addHeader("X-Bench-Client-Ip", "10.1.0.99");
        assertThat(status(withoutHeader, spoofed)).isEqualTo(200);
        MockHttpServletRequest again = post("/api/v1/auth/login", "127.0.0.1");
        again.addHeader("X-Bench-Client-Ip", "10.1.0.100");
        assertThat(status(withoutHeader, again)).isEqualTo(429);
    }

    @Test
    void rejectedRequestNeverReachesTheController() throws Exception {
        RateLimitFilter filter = filter(null);
        run(post("/api/v1/auth/refresh-token", "203.0.113.7"));
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(post("/api/v1/auth/refresh-token", "203.0.113.7"), new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNull();
    }

    private int run(MockHttpServletRequest request) throws Exception {
        return status(filter(null), request);
    }

    private static int status(RateLimitFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    private RateLimitFilter filter(String clientIpHeader) {
        return new RateLimitFilter(limiter, LIMITS, clientIpHeader, writer);
    }

    private static MockHttpServletRequest post(String path, String remoteAddress) {
        return request("POST", path, remoteAddress);
    }

    private static MockHttpServletRequest request(String method, String path, String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setRemoteAddr(remoteAddress);
        return request;
    }
}
