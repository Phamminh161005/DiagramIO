package com.diagramio.infrastructure.security;

import com.diagramio.domain.access.Caller;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Đọc "X-Share-Token: <token>". Token hợp lệ thì đặt principal là Caller có quyền view/edit trên đúng
 * sơ đồ của link. Chạy sau filter JWT: nếu đã đăng nhập thì gộp userId vào Caller, nhờ vậy owner mở link
 * của chính mình vẫn giữ quyền owner và người sửa đăng nhập được ghi vào updated_by.
 *
 * <p>Giống filter JWT, filter này không tự từ chối request: thiếu, sai hoặc token đã thu hồi thì cho đi
 * tiếp, endpoint tự trả 401/403. Không có header thì giữ nguyên principal Caller.user của filter JWT.
 */
public class ShareTokenAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Share-Token";

    private final CallerAuthenticator authenticator;

    public ShareTokenAuthenticationFilter(CallerAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = request.getHeader(HEADER);
        if (token != null && !token.isBlank()) {
            Caller current = currentCaller();
            Caller caller = authenticator.withShareToken(current, token);
            if (!caller.equals(current)) {
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(caller, null, List.of()));
            }
        }
        chain.doFilter(request, response);
    }

    /** Caller.user do filter JWT đặt vào trước đó, Caller.anonymous() nếu chưa đăng nhập. */
    private static Caller currentCaller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof Caller caller
                ? Caller.user(caller.userId())
                : Caller.anonymous();
    }
}
