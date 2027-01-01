/**
 * 文件作用：验证在线 AI 地址策略：只允许公网 HTTPS、拒绝内网/回环/元数据地址、同源判断与 DNS 解析失败处理。
 * 所属层次：测试层（JUnit 测试）
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.junit.jupiter.api.Test;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;

class AiBaseUrlPolicyTest {

    private static final InetAddress PUBLIC_ADDRESS = address("93.184.216.34");

    private final AiBaseUrlPolicy publicPolicy =
            new AiBaseUrlPolicy(host -> new InetAddress[] {PUBLIC_ADDRESS});

    @Test
    void acceptsPublicHttpsUrlAndStripsTrailingSlashes() {
        assertThat(publicPolicy.validateHttpsPublicUrl(" https://api.example.com/v1/// "))
                .isEqualTo("https://api.example.com/v1");
        assertThat(publicPolicy.validateHttpsPublicUrl("https://api.example.com"))
                .isEqualTo("https://api.example.com");
    }

    @Test
    void acceptsPublicIpLiteralWithoutDns() {
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy();

        assertThat(policy.validateHttpsPublicUrl("https://93.184.216.34/v1"))
                .isEqualTo("https://93.184.216.34/v1");
    }

    @Test
    void rejectsNonHttpsAndMalformedUrls() {
        for (String url : new String[] {
                "http://93.184.216.34",
                "ftp://93.184.216.34",
                "https://user:pass@api.example.com",
                "https://api.example.com?key=1",
                "https://api.example.com#frag",
                "https://api.example.com/../admin",
                "not-a-url",
                "https://",
        }) {
            assertThatThrownBy(() -> publicPolicy.validateHttpsPublicUrl(url))
                    .as(url)
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        }
    }

    @Test
    void rejectsLocalHostnamesBeforeResolution() {
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy(host -> {
            throw new AssertionError("local hostnames must be rejected before DNS");
        });

        for (String url : new String[] {
                "https://localhost/v1",
                "https://foo.localhost/v1",
                "https://printer.local/v1",
                "https://metadata.google.internal/computeMetadata",
                "https://x.home.arpa/v1",
        }) {
            assertThatThrownBy(() -> policy.validateHttpsPublicUrl(url))
                    .as(url)
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        }
    }

    @Test
    void rejectsPrivateLoopbackLinkLocalAndMetadataIpLiterals() {
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy();

        for (String url : new String[] {
                "https://127.0.0.1/v1",
                "https://10.1.2.3/v1",
                "https://172.16.0.1/v1",
                "https://192.168.1.1/v1",
                "https://169.254.169.254/latest/meta-data",
                "https://100.64.0.1/v1",
                "https://0.0.0.0/v1",
                "https://[::1]/v1",
                "https://[fc00::1]/v1",
                "https://[fe80::1]/v1",
                "https://[::ffff:127.0.0.1]/v1",
                "https://[64:ff9b::7f00:1]/v1",
                "https://[64:ff9b:1::7f00:1]/v1",
                "https://[2002:7f00:1::]/v1",
                "https://[2001:0:1:2::]/v1",
        }) {
            assertThatThrownBy(() -> policy.validateHttpsPublicUrl(url))
                    .as(url)
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        }
    }

    @Test
    void rejectsHostnamesResolvingToPrivateOrMixedAddresses() {
        AiBaseUrlPolicy privatePolicy =
                new AiBaseUrlPolicy(host -> new InetAddress[] {address("10.0.0.5")});
        AiBaseUrlPolicy mixedPolicy = new AiBaseUrlPolicy(
                host -> new InetAddress[] {PUBLIC_ADDRESS, address("192.168.1.20")});

        assertThatThrownBy(() -> privatePolicy.validateHttpsPublicUrl("https://internal.example.com"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("内网"));
        assertThatThrownBy(() -> mixedPolicy.validateHttpsPublicUrl("https://mixed.example.com"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("内网"));
    }

    @Test
    void rejectsUnresolvableHosts() {
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy(host -> {
            throw new UnknownHostException(host);
        });

        assertThatThrownBy(() -> policy.validateHttpsPublicUrl("https://missing.example.com"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("无法解析"));
    }

    @Test
    void resolvePublicAddressesReturnsAllInjectedPublicAddresses() throws Exception {
        InetAddress second = address("93.184.216.35");
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy(
                host -> new InetAddress[] {PUBLIC_ADDRESS, second});

        assertThat(policy.resolvePublicAddresses(" API.Example.com "))
                .containsExactly(PUBLIC_ADDRESS, second);
    }

    @Test
    void resolvePublicAddressesRejectsBlockedHostnamesWithoutDnsLookup() {
        AiBaseUrlPolicy policy = new AiBaseUrlPolicy(host -> {
            throw new AssertionError("blocked hostnames must be rejected before DNS");
        });

        for (String host : new String[] {"localhost", "foo.localhost", "printer.local",
                "metadata.google.internal", "x.home.arpa", "", "   "}) {
            assertThatThrownBy(() -> policy.resolvePublicAddresses(host))
                    .as(host)
                    .isInstanceOf(UnknownHostException.class);
        }
    }

    @Test
    void resolvePublicAddressesRejectsPrivateMixedEmptyAndUnresolvableResults() {
        AiBaseUrlPolicy privatePolicy =
                new AiBaseUrlPolicy(host -> new InetAddress[] {address("10.0.0.5")});
        AiBaseUrlPolicy mixedPolicy = new AiBaseUrlPolicy(
                host -> new InetAddress[] {PUBLIC_ADDRESS, address("192.168.1.20")});
        AiBaseUrlPolicy metadataPolicy =
                new AiBaseUrlPolicy(host -> new InetAddress[] {address("169.254.169.254")});
        AiBaseUrlPolicy emptyPolicy = new AiBaseUrlPolicy(host -> new InetAddress[0]);
        AiBaseUrlPolicy unknownPolicy = new AiBaseUrlPolicy(host -> {
            throw new UnknownHostException(host);
        });

        for (AiBaseUrlPolicy policy : new AiBaseUrlPolicy[] {
                privatePolicy, mixedPolicy, metadataPolicy, emptyPolicy, unknownPolicy}) {
            assertThatThrownBy(() -> policy.resolvePublicAddresses("api.example.com"))
                    .isInstanceOf(UnknownHostException.class);
        }
    }

    @Test
    void sameOriginComparesSchemeHostAndEffectivePortOnly() {
        assertThat(AiBaseUrlPolicy.sameOrigin("https://API.Example.com:443/v1", "https://api.example.com/v2"))
                .isTrue();
        assertThat(AiBaseUrlPolicy.sameOrigin("https://api.example.com", "https://api.example.com/"))
                .isTrue();
        assertThat(AiBaseUrlPolicy.sameOrigin("http://api.example.com", "https://api.example.com"))
                .isFalse();
        assertThat(AiBaseUrlPolicy.sameOrigin("https://api.example.com", "https://api.example.com:8443"))
                .isFalse();
        assertThat(AiBaseUrlPolicy.sameOrigin("https://a.example.com", "https://b.example.com"))
                .isFalse();
        assertThat(AiBaseUrlPolicy.sameOrigin(null, "https://api.example.com")).isFalse();
        assertThat(AiBaseUrlPolicy.sameOrigin(" ", "https://api.example.com")).isFalse();
    }

    private static InetAddress address(String value) {
        try {
            return InetAddress.getByName(value);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
