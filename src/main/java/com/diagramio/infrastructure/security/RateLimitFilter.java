package com.diagramio.infrastructure.security;

import com.diagramio.domain.ratelimit.RateLimit;
import com.diagramio.domain.ratelimit.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Giới hạn tần suất theo địa chỉ client cho đăng nhập, đăng ký, refresh token (B5, ADR-0007). Chạy trong chuỗi Spring
 * Security, sau firewall (đường dẫn đã chuẩn hóa) và trước controller: request bị chặn không tốn phép băm mật khẩu
 * nào, không đọc body. Mỗi endpoint một {@link RateLimit}; hai endpoint dùng chung một giới hạn thì chung bucket.
 *
 * <p>Địa chỉ client là {@code request.getRemoteAddr()}: {@code TrustedProxyHeaderFilter} đã lấy nó từ
 * {@code X-Forwarded-For} nếu request đến từ proxy tin cậy (Nginx), còn lại là địa chỉ của kết nối TCP.
 * {@code clientIpHeader} chỉ dành cho bộ đo (giả lập nhiều client từ một máy tạo tải): khi được đặt, header đó thắng.
 *
 * <p>Không đánh dấu @Component: filter được tạo trong SecurityConfig, như các filter xác thực.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    /** Ghi response 429 (khung JSON lỗi của API do tầng cấu hình cung cấp, kèm {@code Retry-After}). */
    @FunctionalInterface
    public interface RejectionWriter {
        void write(HttpServletRequest request, HttpServletResponse response, Duration retryAfter) throws IOException;
    }

    private final RateLimiter rateLimiter;
    private final Map<String, RateLimit> limitsByPath;
    private final String clientIpHeader;
    private final RejectionWriter rejectionWriter;

    public RateLimitFilter(RateLimiter rateLimiter, Map<String, RateLimit> limitsByPath, String clientIpHeader,
                           RejectionWriter rejectionWriter) {
        this.rateLimiter = rateLimiter;
        this.limitsByPath = Map.copyOf(limitsByPath);
        this.clientIpHeader = clientIpHeader == null || clientIpHeader.isBlank() ? null : clientIpHeader;
        this.rejectionWriter = rejectionWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !HttpMethod.POST.matches(request.getMethod()) || !limitsByPath.containsKey(path(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RateLimiter.Decision decision = rateLimiter.tryConsume(clientAddress(request), limitsByPath.get(path(request)));
        if (decision.allowed()) {
            chain.doFilter(request, response);
        } else {
            rejectionWriter.write(request, response, decision.retryAfter());
        }
    }

    private String clientAddress(HttpServletRequest request) {
        if (clientIpHeader != null) {
            String simulated = request.getHeader(clientIpHeader);
            if (simulated != null && !simulated.isBlank()) {
                return simulated.trim();
            }
        }
        return request.getRemoteAddr();
    }

    /** Đường dẫn trong ứng dụng, container đã chuẩn hóa (giải mã, bỏ tham số {@code ;...}). */
    private static String path(HttpServletRequest request) {
        String pathInfo = request.getPathInfo();
        return pathInfo == null ? request.getServletPath() : request.getServletPath() + pathInfo;
    }
}
