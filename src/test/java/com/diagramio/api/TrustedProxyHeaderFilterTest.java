package com.diagramio.api;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TrustedProxyHeaderFilterTest {

    private final TrustedProxyHeaderFilter filter =
            new TrustedProxyHeaderFilter(List.of("127.0.0.0/8", " ::1 ", "172.16.0.0/12", ""));

    @Test
    void trustedProxyGivesTheClientAddressHostAndScheme() throws Exception {
        MockHttpServletRequest request = request("172.18.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.7");
        request.addHeader("X-Forwarded-Host", "diagram.example:8443");
        request.addHeader("X-Forwarded-Proto", "https");

        HttpServletRequest seen = pass(request);

        assertThat(seen.getRemoteAddr()).isEqualTo("203.0.113.7");
        assertThat(seen.getServerName()).isEqualTo("diagram.example");
        assertThat(seen.getServerPort()).isEqualTo(8443);
        assertThat(seen.getScheme()).isEqualTo("https");
        assertThat(seen.getRequestURL().toString()).isEqualTo("https://diagram.example:8443/api/v1/auth/login");
    }

    @Test
    void otherClientsCannotChooseTheirAddressOrHost() throws Exception {
        MockHttpServletRequest request = request("203.0.113.9");
        request.addHeader("X-Forwarded-For", "198.51.100.1");
        request.addHeader("Forwarded", "for=198.51.100.2;host=evil.example;proto=https");
        request.addHeader("X-Forwarded-Host", "evil.example");
        request.addHeader("X-Forwarded-Proto", "https");

        HttpServletRequest seen = pass(request);

        assertThat(seen.getRemoteAddr()).isEqualTo("203.0.113.9");
        assertThat(seen.getServerName()).isEqualTo("localhost");
        assertThat(seen.getScheme()).isEqualTo("http");
        // Header bị xóa hẳn: phần sau (ghép shareUrl...) cũng không đọc được
        assertThat(seen.getHeader("X-Forwarded-For")).isNull();
        assertThat(seen.getHeader("Forwarded")).isNull();
        assertThat(seen.getHeader("X-Forwarded-Host")).isNull();
    }

    @Test
    void loopbackIsTrustedInBothAddressFamilies() throws Exception {
        for (String loopback : List.of("127.0.0.1", "0:0:0:0:0:0:0:1")) {
            MockHttpServletRequest request = request(loopback);
            request.addHeader("X-Forwarded-For", "203.0.113.7");
            assertThat(pass(request).getRemoteAddr()).as(loopback).isEqualTo("203.0.113.7");
        }
    }

    @Test
    void trustedProxyWithoutHeadersKeepsTheConnectionAddress() throws Exception {
        assertThat(pass(request("127.0.0.1")).getRemoteAddr()).isEqualTo("127.0.0.1");
    }

    @Test
    void addressesOutsideTheConfiguredRangesAreNotTrusted() {
        assertThat(filter.trusted("172.16.0.1")).isTrue();
        assertThat(filter.trusted("172.31.255.255")).isTrue();
        assertThat(filter.trusted("172.32.0.1")).isFalse();
        assertThat(filter.trusted("10.0.0.1")).isFalse();
        assertThat(filter.trusted(null)).isFalse();
    }

    private HttpServletRequest pass(MockHttpServletRequest request) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return (HttpServletRequest) chain.getRequest();
    }

    private static MockHttpServletRequest request(String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr(remoteAddress);
        return request;
    }
}
