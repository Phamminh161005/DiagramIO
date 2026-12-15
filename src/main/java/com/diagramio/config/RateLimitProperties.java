package com.diagramio.config;

import com.diagramio.domain.ratelimit.RateLimit;
import java.time.Duration;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Giới hạn tần suất (B5, ADR-0007), {@code diagramio.rate-limit.*}. Mỗi giới hạn là một token bucket: tối đa
 * {@code capacity} lần, nạp lại đều, đầy sau {@code period}.
 *
 * @param enabled               tắt thì không giới hạn gì (bộ đo dùng để có cấu hình "trước B5")
 * @param clientIpHeader        chỉ cho bộ đo: lấy địa chỉ client từ header này (giả lập nhiều client từ một máy tạo
 *                              tải). Để trống ở mọi môi trường thật: client tự đặt header thì tự đổi được địa chỉ
 * @param credentialsPerIp      đăng nhập và đăng ký (mỗi lần một phép băm BCrypt), theo địa chỉ client
 * @param refreshPerIp          đổi refresh token (không băm mật khẩu, client gọi định kỳ), theo địa chỉ client
 * @param loginFailuresPerEmail đăng nhập sai liên tiếp theo email (đăng nhập đúng thì bucket về đầy)
 * @param maxLocalBuckets       số bucket tối đa giữ trong JVM (chế độ một instance, và khi Redis không dùng được)
 */
@ConfigurationProperties("diagramio.rate-limit")
public record RateLimitProperties(@DefaultValue("true") boolean enabled,
                                  @DefaultValue("") String clientIpHeader,
                                  Limit credentialsPerIp,
                                  Limit refreshPerIp,
                                  Limit loginFailuresPerEmail,
                                  @DefaultValue("100000") long maxLocalBuckets) {

    public RateLimitProperties {
        // Mặc định như application.yml; chỉ đặt một trong hai trường (vd. capacity) thì trường kia giữ mặc định
        credentialsPerIp = Limit.orDefault(credentialsPerIp, 20, Duration.ofMinutes(1));
        refreshPerIp = Limit.orDefault(refreshPerIp, 60, Duration.ofMinutes(1));
        loginFailuresPerEmail = Limit.orDefault(loginFailuresPerEmail, 5, Duration.ofMinutes(15));
    }

    /** Sức chứa và chu kỳ nạp đầy của một bucket. */
    public record Limit(Long capacity, Duration period) {

        static Limit orDefault(Limit limit, long capacity, Duration period) {
            if (limit == null) {
                return new Limit(capacity, period);
            }
            return new Limit(limit.capacity() != null ? limit.capacity() : capacity,
                    limit.period() != null ? limit.period() : period);
        }

        RateLimit named(String name) {
            return new RateLimit(name, capacity, period);
        }
    }

    public RateLimit credentialsLimit() {
        return credentialsPerIp.named("ip-credentials");
    }

    public RateLimit refreshLimit() {
        return refreshPerIp.named("ip-refresh");
    }

    public RateLimit loginFailureLimit() {
        return loginFailuresPerEmail.named("login-email");
    }

    /** Chu kỳ nạp đầy dài nhất: bucket trong JVM không dùng tới lâu hơn mức này thì đã đầy, bỏ được. */
    Duration longestPeriod() {
        return Stream.of(credentialsPerIp, refreshPerIp, loginFailuresPerEmail).map(Limit::period)
                .max(Duration::compareTo).orElseThrow();
    }
}
