package com.diagramio.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Chỉ tin {@code Forwarded}, {@code X-Forwarded-*} khi request đến từ một proxy tin cậy (B5, ADR-0007).
 *
 * <p>{@code ForwardedHeaderFilter} của Spring lấy địa chỉ client, host, giao thức từ các header này mà không hỏi ai gửi
 * chúng. Trước B5 thì không sao: không có gì dựa vào địa chỉ client. Giới hạn tần suất theo IP thì khác: client tự gửi
 * {@code X-Forwarded-For} giả là đổi được "địa chỉ" của mình sau mỗi request. Filter này áp dụng
 * {@code ForwardedHeaderFilter} khi địa chỉ của kết nối TCP nằm trong {@code trustedProxies} (Nginx của
 * docker-compose.scale.yml, bộ đo trên 127.0.0.1), và xóa hẳn các header đó với mọi request khác.
 *
 * <p>Proxy tin cậy phải ghi đè các header đó, không chuyển tiếp giá trị client gửi: Spring lấy giá trị đầu tiên của
 * {@code X-Forwarded-For} và ưu tiên {@code Forwarded}. deploy/nginx/server.conf đặt {@code X-Forwarded-For} bằng
 * địa chỉ Nginx thấy ({@code $remote_addr}) và bỏ {@code Forwarded}, nên địa chỉ app nhận từ Nginx là địa chỉ thật
 * của client.
 */
public class TrustedProxyHeaderFilter extends OncePerRequestFilter {

    private final List<IpAddressMatcher> trustedProxies;
    private final ForwardedHeaderFilter apply = new ForwardedHeaderFilter();
    private final ForwardedHeaderFilter strip = new ForwardedHeaderFilter();

    public TrustedProxyHeaderFilter(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies.stream().map(String::trim).filter(s -> !s.isEmpty())
                .map(IpAddressMatcher::new).toList();
        strip.setRemoveOnly(true);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        (trusted(request.getRemoteAddr()) ? apply : strip).doFilter(request, response, chain);
    }

    boolean trusted(String remoteAddress) {
        if (remoteAddress == null) {
            return false;
        }
        for (IpAddressMatcher proxy : trustedProxies) {
            if (proxy.matches(remoteAddress)) {
                return true;
            }
        }
        return false;
    }

    // Như ForwardedHeaderFilter: cả lượt dispatch bất đồng bộ và lượt dispatch lỗi cũng phải thấy cùng request đã bọc
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterNestedErrorDispatch(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws ServletException, IOException {
        doFilterInternal(request, response, chain);
    }
}
