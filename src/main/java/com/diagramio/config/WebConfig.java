package com.diagramio.config;

import com.diagramio.api.CallerArgumentResolver;
import com.diagramio.api.RequestSizeLimitFilter;
import com.diagramio.api.TrustedProxyHeaderFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.util.unit.DataSize;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Cấu hình tầng web: CallerArgumentResolver (controller nhận Caller hoặc @CurrentUser UUID làm tham số), header chuyển
 * tiếp của proxy tin cậy và giới hạn kích thước body request.
 */
@Configuration
// Tiến trình worker xuất sơ đồ (profile worker, B6) không có web server
@ConditionalOnWebApplication
public class WebConfig implements WebMvcConfigurer {

    /**
     * Chặn body quá lớn trước mọi thứ khác, kể cả Spring Security và Jackson (xem RequestSizeLimitFilter). Mặc định
     * 4 MB: gấp đôi giới hạn 2 MB của data, chừa chỗ cho các trường khác và JSON có khoảng trắng.
     */
    /**
     * Áp dụng {@code Forwarded}, {@code X-Forwarded-*} chỉ với request đến từ proxy tin cậy, xóa chúng với mọi request
     * khác (thay cho {@code server.forward-headers-strategy=framework}, vốn tin mọi request). Mặc định chỉ tin
     * localhost; sau Nginx trong mạng Docker thì thêm dải địa chỉ của mạng đó (docker-compose.scale.yml).
     */
    @Bean
    public FilterRegistrationBean<TrustedProxyHeaderFilter> trustedProxyHeaderFilter(
            @Value("${diagramio.http.trusted-proxies:127.0.0.0/8,::1}") List<String> trustedProxies) {
        FilterRegistrationBean<TrustedProxyHeaderFilter> registration = new FilterRegistrationBean<>(
                new TrustedProxyHeaderFilter(trustedProxies));
        // Chỗ của ForwardedHeaderFilter khi Spring Boot tự đăng ký: trước mọi filter đọc địa chỉ, host, giao thức
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<RequestSizeLimitFilter> requestSizeLimitFilter(
            @Value("${diagramio.http.max-request-size:4MB}") DataSize maxRequestSize, ObjectMapper objectMapper) {
        FilterRegistrationBean<RequestSizeLimitFilter> registration = new FilterRegistrationBean<>(
                new RequestSizeLimitFilter(maxRequestSize.toBytes(), objectMapper));
        // Sau bộ lọc mã hóa ký tự và bộ đo thời gian request của Spring Boot, trước Spring Security (-100)
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CallerArgumentResolver());
    }
}
