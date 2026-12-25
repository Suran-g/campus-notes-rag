/**
 * 文件作用：从 HTTP 请求解析客户端来源 IP，供登录/注册/验证码接口按 IP 限流使用。
 * 所属层次：基础设施（统一响应/异常处理/请求追踪/限流）
 * 代码逻辑：
 * 1. 只有当 TCP 对端地址（getRemoteAddr）命中 app.trusted-proxies 配置的受信代理（精确 IP 或 CIDR）时，才读取代理头；
 *    否则一律返回对端地址，客户端伪造的 X-Forwarded-For / X-Real-IP 不产生任何影响。
 * 2. 受信代理场景下按 X-Forwarded-For 从右向左遍历：跳过仍属于受信代理的中间跳，取第一个非受信地址作为客户端；
 *    这与 Nginx $proxy_add_x_forwarded_for 的"追加"语义一致，客户端自带并放在最左侧的伪造条目不会被采信。
 * 3. 遇到无法解析的条目即停止向左遍历，使用最后一个合法地址；全部为受信地址时取最左侧一跳。
 * 4. 没有 X-Forwarded-For 时才使用 X-Real-IP（单层代理覆盖写入），同样仅在受信代理场景生效。
 * 5. 地址比较与 CIDR 匹配只做字面解析，不对任何头字段做 DNS 解析。
 */
package com.campus.notes.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

@Component
public class ClientIpResolver {

    private final List<IpAddressMatcher> trustedProxies;

    public ClientIpResolver(@Value("${app.trusted-proxies:}") String trustedProxies) {
        this.trustedProxies = parseTrustedProxies(trustedProxies);
    }

    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String remote = normalizeAddress(request.getRemoteAddr());
        if (remote == null || !isTrusted(remote)) {
            return remote == null ? "unknown" : remote;
        }
        String forwarded = firstNonBlankHeader(request, "X-Forwarded-For");
        if (forwarded != null) {
            return resolveForwardedChain(forwarded, remote);
        }
        String realIp = normalizeAddress(firstNonBlankHeader(request, "X-Real-IP"));
        return realIp != null ? realIp : remote;
    }

    private String resolveForwardedChain(String forwarded, String remote) {
        String[] hops = forwarded.split(",");
        String candidate = remote;
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = normalizeAddress(hops[i]);
            if (hop == null) {
                break;
            }
            candidate = hop;
            if (!isTrusted(hop)) {
                break;
            }
        }
        return candidate;
    }

    private boolean isTrusted(String address) {
        for (IpAddressMatcher matcher : trustedProxies) {
            if (matcher.matches(address)) {
                return true;
            }
        }
        return false;
    }

    private static List<IpAddressMatcher> parseTrustedProxies(String value) {
        List<IpAddressMatcher> matchers = new ArrayList<>();
        if (value == null) {
            return matchers;
        }
        for (String raw : value.split(",")) {
            String entry = raw.trim();
            if (entry.isEmpty()) {
                continue;
            }
            try {
                matchers.add(new IpAddressMatcher(entry));
            } catch (IllegalArgumentException ignored) {
                // 非法的受信代理条目直接忽略，宁可少信任也不放宽
            }
        }
        return List.copyOf(matchers);
    }

    /**
     * 统一地址字面形式：去空白、去方括号、去 IPv6 zone id、IPv4-mapped IPv6 还原为点分形式、统一小写。
     * 不是合法 IP 字面量时返回 null（不会触发 DNS 解析）。
     */
    static String normalizeAddress(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) {
            value = value.substring(0, zone);
        }
        String lower = value.toLowerCase(Locale.ROOT);
        String mappedV4 = "::ffff:";
        if (lower.startsWith(mappedV4) && lower.length() > mappedV4.length()) {
            String tail = lower.substring(mappedV4.length());
            if (tail.indexOf(':') < 0 && tail.indexOf('.') > 0) {
                value = tail;
            }
        } else {
            value = lower;
        }
        try {
            new IpAddressMatcher(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return value;
    }

    private static String firstNonBlankHeader(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
