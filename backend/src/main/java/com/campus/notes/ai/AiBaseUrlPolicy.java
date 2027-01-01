/**
 * 文件作用：校验在线配置可用的 AI 服务地址，阻止把已保存的 API Key 发往非预期主机，并降低 SSRF 风险。
 * 所属层次：业务层（安全策略）
 * 代码逻辑：
 * 1. 在线保存/连接测试只接受 https 绝对地址：不能带 userinfo、查询参数、片段，长度 1–500，去掉末尾斜杠。
 * 2. 拒绝 localhost/*.localhost/*.local/*.internal/*.home.arpa 等主机名。
 * 3. 通过可注入的 HostResolver 解析主机，任一解析结果落在回环、私网、链路本地、CGNAT、组播、保留或 IPv6 ULA 等非公网地址就拒绝；
 *    内嵌 IPv4 的 IPv6 过渡前缀（NAT64 64:ff9b::/96、64:ff9b:1::/48、6to4 2002::/16、Teredo 2001::/32）同样拒绝。
 * 4. resolvePublicAddresses() 供 HTTP 客户端在建立连接时再次调用：使用同一 Resolver 重新解析并校验，只有全部为公网地址才返回，
 *    客户端用返回的地址建连（SNI/Host 仍为原域名），消除“校验时解析公网、连接时 DNS 变成内网”的重绑定窗口（#165）。
 * 5. sameOrigin() 以 scheme + host + 生效端口比较来源，用于判断修改 baseUrl 时是否必须重新提供 API Key。
 * 6. 解析主机名的 DNS 查询可能带来失败（不可解析时直接拒绝）；环境变量配置不走此策略，仍可指向本机服务。
 */
package com.campus.notes.ai;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

import org.springframework.stereotype.Component;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;

@Component
public class AiBaseUrlPolicy {

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final HostResolver resolver;

    public AiBaseUrlPolicy() {
        this(InetAddress::getAllByName);
    }

    AiBaseUrlPolicy(HostResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * 校验在线配置/连接测试草稿的 baseUrl：只允许公网 HTTPS 地址，返回规范化后的值。
     */
    public String validateHttpsPublicUrl(String value) {
        String normalized = clean(value);
        if (normalized.isEmpty() || normalized.length() > 500) {
            throw invalid("AI 服务地址长度需为 1–500 个字符");
        }
        URI uri = parse(normalized);
        if (uri == null) {
            throw invalid("AI 服务地址格式不合法");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw invalid("AI 服务地址仅支持 https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("AI 服务地址缺少主机名");
        }
        if (uri.getUserInfo() != null) {
            throw invalid("AI 服务地址不能包含用户名或密码");
        }
        if (uri.getQuery() != null || uri.getFragment() != null) {
            throw invalid("AI 服务地址不能包含查询参数或片段");
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw invalid("AI 服务地址端口不合法");
        }

        String host = stripBrackets(uri.getHost()).toLowerCase(Locale.ROOT);
        if (isBlockedHostname(host)) {
            throw invalid("AI 服务地址不允许指向本机或内网");
        }

        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException | SecurityException ex) {
            addresses = null;
        }
        if (addresses == null || addresses.length == 0) {
            throw invalid("AI 服务地址无法解析");
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw invalid("AI 服务地址不允许指向本机、内网或元数据地址");
            }
        }
        return normalized;
    }

    /**
     * 连接阶段复核并解析主机：仅返回全部为公网地址的解析结果，任何本机/内网/保留地址、被禁止的主机名或解析失败
     * 都抛 UnknownHostException，不返回任何可用地址，供 HTTP 客户端在真正建连前拒绝并固定 IP（#165）。
     */
    public InetAddress[] resolvePublicAddresses(String rawHost) throws UnknownHostException {
        String host = stripBrackets(rawHost == null ? "" : rawHost.trim()).toLowerCase(Locale.ROOT);
        if (host.isEmpty() || isBlockedHostname(host)) {
            throw new UnknownHostException("Host is not allowed");
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException | SecurityException ex) {
            throw new UnknownHostException("Host cannot be resolved");
        }
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException("Host cannot be resolved");
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new UnknownHostException("Host resolves to a non-public address");
            }
        }
        return addresses;
    }

    /** 比较两个 baseUrl 的 scheme、host 与生效端口是否一致；任一方无法解析时返回 false。 */
    public static boolean sameOrigin(String left, String right) {
        String leftOrigin = originOf(left);
        String rightOrigin = originOf(right);
        return leftOrigin != null && leftOrigin.equals(rightOrigin);
    }

    static String originOf(String baseUrl) {
        String value = clean(baseUrl);
        if (value.isEmpty()) {
            return null;
        }
        URI uri = parse(value);
        if (uri == null || uri.getScheme() == null || uri.getHost() == null || uri.getHost().isBlank()) {
            return null;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if (port == -1) {
            port = scheme.equals("https") ? 443 : scheme.equals("http") ? 80 : -1;
        }
        if (port == -1) {
            return null;
        }
        return scheme + "://" + stripBrackets(uri.getHost()).toLowerCase(Locale.ROOT) + ":" + port;
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isPublicIpv4(bytes, 0);
        }
        if (bytes.length != 16) {
            return false;
        }
        boolean ipv4Mapped = true;
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                ipv4Mapped = false;
                break;
            }
        }
        if (ipv4Mapped && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
            return isPublicIpv4(bytes, 12);
        }
        // 已废弃的 IPv4-compatible IPv6（::a.b.c.d）也按 IPv4 规则检查。
        boolean ipv4Compatible = true;
        for (int i = 0; i < 12; i++) {
            if (bytes[i] != 0) {
                ipv4Compatible = false;
                break;
            }
        }
        if (ipv4Compatible) {
            return isPublicIpv4(bytes, 12);
        }
        // IPv6 过渡技术前缀会内嵌 IPv4 地址（可指向回环/内网），一律视为不可信。
        if ((bytes[0] & 0xff) == 0x00 && (bytes[1] & 0xff) == 0x64
                && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b) {
            // NAT64：64:ff9b::/96 与 64:ff9b:1::/48（两者的前 32 位均为 0064:ff9b）。
            return false;
        }
        int first16 = ((bytes[0] & 0xff) << 8) | (bytes[1] & 0xff);
        if (first16 == 0x2002) {
            // 6to4：2002::/16。
            return false;
        }
        if (first16 == 0x2001 && bytes[2] == 0 && bytes[3] == 0) {
            // Teredo：2001::/32。
            return false;
        }
        int first = bytes[0] & 0xff;
        if ((first & 0xfe) == 0xfc) {
            return false;
        }
        if (first == 0xfe && (bytes[1] & 0xc0) == 0x80) {
            return false;
        }
        return first != 0xff;
    }

    private static boolean isPublicIpv4(byte[] bytes, int offset) {
        int a = bytes[offset] & 0xff;
        int b = bytes[offset + 1] & 0xff;
        int c = bytes[offset + 2] & 0xff;
        if (a == 0 || a == 10 || a == 127) {
            return false;
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return false;
        }
        if (a == 169 && b == 254) {
            return false;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return false;
        }
        if (a == 192 && b == 168) {
            return false;
        }
        if (a == 192 && b == 0 && (c == 0 || c == 2)) {
            return false;
        }
        if (a == 198 && (b == 18 || b == 19)) {
            return false;
        }
        if (a == 198 && b == 51 && c == 100) {
            return false;
        }
        if (a == 203 && b == 0 && c == 113) {
            return false;
        }
        return a < 224;
    }

    private static String clean(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isBlockedHostname(String host) {
        return host.equals("localhost")
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")
                || host.endsWith(".home.arpa");
    }

    private static URI parse(String value) {
        try {
            URI uri = new URI(value);
            // 拒绝 "https://host/../.." 之类的路径穿越式拼接歧义。
            if (uri.getRawPath() != null && uri.getRawPath().contains("..")) {
                return null;
            }
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.PARAM_INVALID, message);
    }
}
