/**
 * 文件作用：用本地可控 HTTP 桩验证 OpenAiCompatibleChatClient 的 #165 安全行为：禁止自动重定向、在线配置连接阶段校验并固定解析 IP。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 所有桩服务都绑定 127.0.0.1，不向任何外部公网地址发请求；成功响应使用固定 JSON。
 * 2. redirectResponseIsRejectedWithoutFollowing：环境变量配置（本地 HTTP 桩）返回 302/307/308 + Location 指向另一个本地桩，
 *    断言只收到明确的重定向错误、目标桩请求数为 0、重定向目标没有收到 Authorization，错误信息不回显 Key/地址。
 * 3. pinnedOnlineRequestAlsoRejectsRedirects：在线配置（runtimeOverride=true）使用测试专用回环解析器时同样不跟随 307 重定向。
 * 4. pinnedConnectionUsesValidatedAddressWhileKeepingOriginalHostHeader：在线配置的 baseUrl 主机名不可系统解析（pinned.invalid），
 *    测试解析器返回 127.0.0.1；断言请求成功到达本地桩、Host 头仍为原域名、Authorization 正常，证明连接使用解析器返回的 IP 并保留原主机名。
 * 5. dnsRebindingBetweenValidationAndConnectIsRejectedWithoutOpeningConnection：可注入 HostResolver 在“校验阶段”返回公网地址，
 *    在“连接阶段”返回回环地址；断言校验通过后真正连接时被拒绝，且本地监听端口没有收到任何 TCP 连接。
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpenAiCompatibleChatClientTest {

    private static final String SUCCESS_BODY =
            "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"OK\"}}]}";

    @ParameterizedTest
    @ValueSource(ints = {302, 307, 308})
    void redirectResponseIsRejectedWithoutFollowing(int status) throws Exception {
        try (StubServer target = new StubServer(200, SUCCESS_BODY, null);
             StubServer origin = new StubServer(status, "{}", target.baseUrl() + "/steal")) {
            AiRuntimeConfig config = config(origin.baseUrl(), false, "sk-redirect-secret");
            OpenAiCompatibleChatClient client = client(config, new AiBaseUrlPolicy());

            assertThatThrownBy(() -> client.chat(config, "system", "user", 8, 3))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                        assertThat(ex.getMessage())
                                .isEqualTo("AI 服务返回了重定向响应（HTTP " + status + "），已拒绝跟随");
                        assertThat(ex.getMessage())
                                .doesNotContain("sk-redirect-secret", "127.0.0.1", "steal");
                    });

            assertThat(origin.requests).hasValue(1);
            assertThat(origin.authorization.get()).isEqualTo("Bearer sk-redirect-secret");
            // 自动重定向被禁用：目标桩没有收到任何请求（更不会收到带 Key 的请求）
            assertThat(target.requests).hasValue(0);
            assertThat(target.authorization.get()).isNull();
        }
    }

    @Test
    void pinnedOnlineRequestAlsoRejectsRedirects() throws Exception {
        try (StubServer target = new StubServer(200, SUCCESS_BODY, null);
             StubServer origin = new StubServer(307, "{}",
                     "http://pinned.invalid:" + target.port() + "/steal")) {
            AiRuntimeConfig config = new AiRuntimeConfig(
                    "deepseek", "http://pinned.invalid:" + origin.port(), "model",
                    "sk-pinned-secret", AiRuntimeConfig.ApiKeySource.RUNTIME, true, null);
            OpenAiCompatibleChatClient client = client(config, loopbackPolicy());

            assertThatThrownBy(() -> client.chat(config, "system", "user", 8, 3))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                        assertThat(ex.getMessage())
                                .isEqualTo("AI 服务返回了重定向响应（HTTP 307），已拒绝跟随");
                        assertThat(ex.getMessage())
                                .doesNotContain("sk-pinned-secret", "pinned.invalid", "127.0.0.1");
                    });

            assertThat(origin.requests).hasValue(1);
            assertThat(target.requests).hasValue(0);
        }
    }

    @Test
    void pinnedConnectionUsesValidatedAddressWhileKeepingOriginalHostHeader() throws Exception {
        try (StubServer stub = new StubServer(200, SUCCESS_BODY, null)) {
            String host = "pinned.invalid";
            AiRuntimeConfig config = new AiRuntimeConfig(
                    "deepseek", "http://" + host + ":" + stub.port(), "model",
                    "sk-pinned-secret", AiRuntimeConfig.ApiKeySource.RUNTIME, true, null);
            AtomicInteger resolutions = new AtomicInteger();
            AiBaseUrlPolicy policy = new AiBaseUrlPolicy() {
                @Override
                public InetAddress[] resolvePublicAddresses(String rawHost) throws UnknownHostException {
                    resolutions.incrementAndGet();
                    assertThat(rawHost).isEqualTo(host);
                    return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
                }
            };
            OpenAiCompatibleChatClient client = client(config, policy);

            String answer = client.chat(config, "system", "user", 8, 3);

            // baseUrl 主机名 pinned.invalid 无法通过系统 DNS 解析；请求能到达 127.0.0.1 的桩说明建连使用了校验解析器返回的 IP
            assertThat(answer).isEqualTo("OK");
            assertThat(resolutions.get()).isGreaterThanOrEqualTo(1);
            assertThat(stub.requests).hasValue(1);
            // SNI/Host 仍为原域名：HTTP Host 头保持原主机名与端口
            assertThat(stub.hostHeader.get()).isEqualTo(host + ":" + stub.port());
            assertThat(stub.authorization.get()).isEqualTo("Bearer sk-pinned-secret");
        }
    }

    @Test
    void dnsRebindingBetweenValidationAndConnectIsRejectedWithoutOpeningConnection() throws Exception {
        try (LocalListener listener = new LocalListener()) {
            AtomicInteger resolutions = new AtomicInteger();
            AiBaseUrlPolicy policy = new AiBaseUrlPolicy(host -> {
                if (resolutions.incrementAndGet() == 1) {
                    // 保存/使用前校验时解析为公网地址，校验通过
                    return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
                }
                // 真正建连前 DNS 变成回环地址（模拟重绑定）
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            });
            String baseUrl = "https://rebind.example.com:" + listener.port();
            assertThat(policy.validateHttpsPublicUrl(baseUrl)).isEqualTo(baseUrl);

            AiRuntimeConfig config = new AiRuntimeConfig(
                    "deepseek", baseUrl, "model", "sk-rebind-secret",
                    AiRuntimeConfig.ApiKeySource.RUNTIME, true, null);
            OpenAiCompatibleChatClient client = client(config, policy);

            assertThatThrownBy(() -> client.chat(config, "system", "user", 8, 3))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                        assertThat(ex.getMessage()).isEqualTo("AI 服务请求失败，请稍后重试");
                        assertThat(ex.getMessage()).doesNotContain(
                                "sk-rebind-secret", "127.0.0.1", "rebind.example.com");
                    });

            // 连接阶段确实重新调用了校验解析器，且没有向本地监听端口发起 TCP 连接
            assertThat(resolutions.get()).isGreaterThanOrEqualTo(2);
            assertThat(listener.accepted()).isZero();
        }
    }

    private static OpenAiCompatibleChatClient client(AiRuntimeConfig config, AiBaseUrlPolicy policy) {
        return new OpenAiCompatibleChatClient(() -> config, new AiProperties(), policy);
    }

    private static AiRuntimeConfig config(String baseUrl, boolean runtimeOverride, String apiKey) {
        return new AiRuntimeConfig(
                "deepseek", baseUrl, "model", apiKey,
                runtimeOverride ? AiRuntimeConfig.ApiKeySource.RUNTIME
                        : AiRuntimeConfig.ApiKeySource.ENVIRONMENT,
                runtimeOverride, null);
    }

    /**
     * 测试专用策略：仅用于让 runtimeOverride 分支在本地回环桩上工作，绕过公网地址检查；
     * 真实公网校验由 AiBaseUrlPolicyTest 与 DNS 重绑定用例覆盖。
     */
    private static AiBaseUrlPolicy loopbackPolicy() {
        return new AiBaseUrlPolicy() {
            @Override
            public InetAddress[] resolvePublicAddresses(String rawHost) throws UnknownHostException {
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            }
        };
    }

    private static final class StubServer implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicReference<String> hostHeader = new AtomicReference<>();
        private final AtomicReference<String> authorization = new AtomicReference<>();

        private StubServer(int statusCode, String body, String location) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                requests.incrementAndGet();
                hostHeader.set(exchange.getRequestHeaders().getFirst("Host"));
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                if (location != null) {
                    exchange.getResponseHeaders().set("Location", location);
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(statusCode, bytes.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.start();
        }

        private String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private int port() {
            return server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** 只统计 TCP 连接、不响应 HTTP 的本地监听器，用来证明重绑定被拒绝时没有建立任何连接。 */
    private static final class LocalListener implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final AtomicInteger accepted = new AtomicInteger();
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final Thread thread;

        private LocalListener() throws IOException {
            serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            serverSocket.setSoTimeout(200);
            thread = new Thread(() -> {
                while (running.get()) {
                    try (Socket ignored = serverSocket.accept()) {
                        accepted.incrementAndGet();
                    } catch (SocketTimeoutException ex) {
                        // 继续等待；关闭时由 serverSocket.close() 结束循环
                    } catch (IOException ex) {
                        break;
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return serverSocket.getLocalPort();
        }

        private int accepted() {
            return accepted.get();
        }

        @Override
        public void close() throws IOException {
            running.set(false);
            serverSocket.close();
            try {
                thread.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
