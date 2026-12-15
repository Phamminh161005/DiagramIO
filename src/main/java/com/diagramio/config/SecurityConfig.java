package com.diagramio.config;

import com.diagramio.api.GlobalExceptionHandler;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import com.diagramio.domain.share.ShareService;
import com.diagramio.infrastructure.security.CallerAuthenticator;
import com.diagramio.infrastructure.security.JwtAuthenticationFilter;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import com.diagramio.infrastructure.security.RateLimitFilter;
import com.diagramio.infrastructure.security.ShareTokenAuthenticationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Bảo mật: stateless, endpoint công khai được mở, còn lại phải xác thực.
 * /api/v1/shares/** công khai để xem sơ đồ qua link chia sẻ; GET /api/v1/diagrams/* công khai cho sơ đồ public.
 * Người gọi được xác định bởi filter JWT rồi filter X-Share-Token (link chia sẻ); hai filter không tự
 * từ chối, request chưa xác thực vào endpoint cần đăng nhập sẽ nhận 401 dạng JSON.
 *
 * <p>Đăng nhập, đăng ký, refresh token qua giới hạn tần suất theo địa chỉ client trước tiên (B5, ADR-0007): request
 * vượt giới hạn nhận 429 ngay, không tốn phép băm mật khẩu hay truy vấn nào. Đăng nhập và đăng ký dùng chung một
 * bucket vì cả hai đều tốn một phép băm BCrypt.
 *
 * <p>Actuator (health, prometheus) chỉ được mở trên cổng quản trị riêng, cổng này chỉ nghe localhost
 * (application.yml). Khi cổng quản trị khác cổng API, {@link EndpointRequest} chỉ khớp request đến cổng
 * quản trị, nên cổng API không lộ thêm gì. Cho Actuator dùng chung cổng API là cấu hình sai, có hai lớp chặn:
 * Spring Boot từ chối khởi động vì management.server.address đã được đặt; nếu bỏ cả địa chỉ thì mọi endpoint
 * Actuator bị chặn ở đây, kể cả với người đã đăng nhập. ManagementEndpointsE2eTest kiểm tra cấu hình này.
 */
@Configuration
// Tiến trình worker xuất sơ đồ (profile worker, B6) không có web server
@ConditionalOnWebApplication
public class SecurityConfig {

    private static final String[] MANAGEMENT_ENDPOINTS = {"health", "prometheus"};

    private static final String[] PUBLIC_ENDPOINTS = {
            "/api/v1/health",
            "/api/v1/auth/register",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh-token",
            "/api/v1/shares/**",
            // Bắt tay WebSocket (B8): xác thực trong khung STOMP CONNECT (StompAccessInterceptor), vì trình duyệt không
            // đặt được header Authorization cho bước bắt tay; khách vô danh bị từ chối ở CONNECT
            WebSocketConfig.ENDPOINT,
            "/v3/api-docs/**",
            "/v3/api-docs.yaml",
            "/swagger-ui.html",
            "/swagger-ui/**"
    };

    /** Kiểm token cho cả filter HTTP và phiên WebSocket (B8): một chỗ duy nhất. */
    @Bean
    public CallerAuthenticator callerAuthenticator(JwtTokenProvider jwtTokenProvider, ShareService shareService) {
        return new CallerAuthenticator(jwtTokenProvider, shareService);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   CallerAuthenticator callerAuthenticator,
                                                   ObjectMapper objectMapper,
                                                   Environment environment,
                                                   RateLimiter rateLimiter,
                                                   RateLimitProperties rateLimits)
            throws Exception {
        boolean separateManagementPort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint(jsonUnauthorizedEntryPoint(objectMapper)))
                .authorizeHttpRequests(auth -> {
                    if (separateManagementPort) {
                        auth.requestMatchers(EndpointRequest.to(MANAGEMENT_ENDPOINTS)).permitAll();
                    } else {
                        auth.requestMatchers(EndpointRequest.toAnyEndpoint()).denyAll();
                    }
                    auth.requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/v1/diagrams/*").permitAll()
                            .anyRequest().authenticated();
                })
                .addFilterBefore(new JwtAuthenticationFilter(callerAuthenticator),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(rateLimitFilter(rateLimiter, rateLimits, objectMapper), JwtAuthenticationFilter.class)
                .addFilterAfter(new ShareTokenAuthenticationFilter(callerAuthenticator),
                        JwtAuthenticationFilter.class);
        return http.build();
    }

    private static RateLimitFilter rateLimitFilter(RateLimiter rateLimiter, RateLimitProperties rateLimits,
                                                   ObjectMapper objectMapper) {
        RateLimit credentials = rateLimits.credentialsLimit();
        Map<String, RateLimit> limitsByPath = Map.of(
                "/api/v1/auth/login", credentials,
                "/api/v1/auth/register", credentials,
                "/api/v1/auth/refresh-token", rateLimits.refreshLimit());
        return new RateLimitFilter(rateLimiter, limitsByPath, rateLimits.clientIpHeader(),
                (request, response, retryAfter) -> writeError(objectMapper, request, response,
                        HttpStatus.TOO_MANY_REQUESTS, "Too many requests, try again later",
                        GlobalExceptionHandler.retryAfterSeconds(retryAfter)));
    }

    /** Trả 401 cùng khung JSON với GlobalExceptionHandler. */
    private static AuthenticationEntryPoint jsonUnauthorizedEntryPoint(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeError(objectMapper, request, response,
                HttpStatus.UNAUTHORIZED, "Authentication required", 0);
    }

    /**
     * Lỗi do filter trả thẳng, cùng khung JSON với GlobalExceptionHandler. {@code retryAfterSeconds} > 0 thì kèm
     * {@code Retry-After}.
     */
    private static void writeError(ObjectMapper objectMapper, HttpServletRequest request, HttpServletResponse response,
                                   HttpStatus status, String message, long retryAfterSeconds) throws IOException {
        response.setStatus(status.value());
        if (retryAfterSeconds > 0) {
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        }
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getOutputStream(), new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), message, request.getRequestURI()));
    }
}
