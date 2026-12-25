/**
 * 文件作用：验证 ClientIpResolver 只在受信代理场景下采信代理头，并且按 X-Forwarded-For 从右向左解析真实客户端。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 未配置受信代理时，任何伪造的 X-Forwarded-For / X-Real-IP 都不改变结果，一律返回 TCP 对端地址。
 * 2. 对端地址不在受信列表时同样忽略代理头（例如内网其他机器直连后端）。
 * 3. 对端为受信代理时，XFF 取最右侧的非受信条目：客户端伪造的最左侧条目被忽略；多级受信代理被跳过。
 * 4. 无 XFF 时回退 X-Real-IP；畸形条目、空白头、null 请求与 IPv4-mapped IPv6 对端地址均有确定行为。
 */
package com.campus.notes.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private static final String PROXY = "10.0.0.1";

    @Test
    void ignoresProxyHeadersWhenNoTrustedProxyConfigured() {
        ClientIpResolver resolver = new ClientIpResolver("");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.5");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Real-IP", "198.51.100.8");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.5");
    }

    @Test
    void ignoresProxyHeadersFromUntrustedPeer() {
        ClientIpResolver resolver = new ClientIpResolver(PROXY + ", 192.0.2.0/24");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Real-IP", "198.51.100.8");

        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.2");
    }

    @Test
    void usesRightmostForwardedEntryWhenPeerIsTrusted() {
        ClientIpResolver resolver = new ClientIpResolver(PROXY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "198.51.100.7, 203.0.113.10");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    void ignoresSpoofedLeftmostEntry() {
        ClientIpResolver resolver = new ClientIpResolver(PROXY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        // 客户端自带 X-Forwarded-For，Nginx 追加真实地址到最右侧
        request.addHeader("X-Forwarded-For", "1.1.1.1, 2.2.2.2, 203.0.113.10");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    void skipsTrustedIntermediateHops() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8, 127.0.0.1, ::1");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.10, 10.0.0.9");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    void fallsBackToRealIpHeaderWithoutForwardedFor() {
        ClientIpResolver resolver = new ClientIpResolver(PROXY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Real-IP", "203.0.113.10");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    void returnsPeerWhenAllHopsAreTrustedOrHeadersBlank() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "   ");
        request.addHeader("X-Real-IP", "");

        assertThat(resolver.resolve(request)).isEqualTo(PROXY);

        request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "10.0.0.5, 10.0.0.9");
        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.5");
    }

    @Test
    void stopsAtMalformedEntry() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "1.1.1.1, not-an-ip, 203.0.113.10");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");

        request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Real-IP", "unknown");
        assertThat(resolver.resolve(request)).isEqualTo(PROXY);
    }

    @Test
    void normalizesIpv4MappedIpv6PeerAndCidrEntries() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("::ffff:10.0.0.1");
        request.addHeader("X-Forwarded-For", "2001:DB8::1");

        assertThat(resolver.resolve(request)).isEqualTo("2001:db8::1");
    }

    @Test
    void ignoresInvalidTrustedProxyEntries() {
        ClientIpResolver resolver = new ClientIpResolver("not-a-network, 10.0.0.0/8");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "203.0.113.10");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    void toleratesNullRequest() {
        assertThat(new ClientIpResolver("").resolve(null)).isEqualTo("unknown");
    }
}
