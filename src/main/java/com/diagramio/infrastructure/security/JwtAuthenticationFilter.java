package com.diagramio.infrastructure.security;

import com.diagramio.domain.access.Caller;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Đọc "Authorization: Bearer <JWT>". Token hợp lệ thì đặt người dùng hiện tại (principal = Caller.user(id)).
 *
 * <p>Filter này KHÔNG bao giờ tự từ chối request: thiếu hoặc sai token thì cho đi tiếp, việc trả 401
 * do SecurityConfig quyết định. Nhờ vậy endpoint công khai vẫn chạy và filter khác (X-Share-Token)
 * có thể gắn thêm mà không phải sửa filter này.
 *
 * <p>Token được kiểm bởi {@link CallerAuthenticator}, cùng chỗ với phiên WebSocket (B8).
 *
 * <p>Không đánh dấu @Component để Spring Boot không đăng ký nó lần thứ hai ngoài chuỗi security;
 * filter được tạo trong SecurityConfig.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final CallerAuthenticator authenticator;

    public JwtAuthenticationFilter(CallerAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        authenticator.user(request.getHeader(HttpHeaders.AUTHORIZATION))
                .ifPresent(token -> SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(Caller.user(token.userId()), null, List.of())));
        chain.doFilter(request, response);
    }
}
