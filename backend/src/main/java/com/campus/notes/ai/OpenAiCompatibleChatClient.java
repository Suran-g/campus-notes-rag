/**
 * 文件作用：用 Spring RestClient 实现 OpenAI 兼容协议的大模型对话调用，每次调用按当前生效配置构造请求。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. chat(system, user) 从 AiConfigProvider 读取当前生效配置（环境变量 + 在线覆盖），Key 缺失时报错提示在环境变量或设置页配置。
 * 2. 每次请求按配置的 baseUrl 与超时构建 RestClient，支持在线修改设置后无需重启；请求体包含 model、system/user 消息、temperature 与 max_tokens。
 * 3. 每次请求使用短生命周期的 Apache HttpClient 5 客户端：显式禁用自动重定向，3xx 一律转换为明确错误且不跟随 Location；
 *    在线配置（runtimeOverride）把连接阶段的 DNS 解析器绑定到 AiBaseUrlPolicy.resolvePublicAddresses：
 *    建连只使用连接时重新解析并校验为公网的地址（IP 固定），SNI/Host 仍为原域名，校验与连接之间的 DNS 变化不会访问内网/元数据地址（#165）。
 * 4. 以 Bearer 认证 POST /chat/completions；401/403、429 与其它 HTTP 状态分别转换为可读中文错误，网络异常统一降级，
 *    不回显上游响应体、Key、Location 或内部地址。
 * 5. 对响应做 null 与 choices/message 分层校验，非法响应抛 INTERNAL_ERROR，正常则返回首条 choice 的 content。
 * 6. chat(config, ..., maxTokens, timeoutSeconds) 供连接测试使用草稿配置；不写日志、不缓存请求内容。
 */
package com.campus.notes.ai;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class OpenAiCompatibleChatClient implements AiChatClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final double TEMPERATURE = 0.2;

    private final AiConfigProvider configProvider;
    private final AiProperties properties;
    private final AiBaseUrlPolicy baseUrlPolicy;

    public OpenAiCompatibleChatClient(AiConfigProvider configProvider, AiProperties properties,
                                      AiBaseUrlPolicy baseUrlPolicy) {
        this.configProvider = configProvider;
        this.properties = properties;
        this.baseUrlPolicy = baseUrlPolicy;
    }

    @Override
    public String chat(String systemPrompt, String userPrompt) {
        AiRuntimeConfig config = configProvider.current();
        if (config.apiKey() == null || config.apiKey().isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "AI 服务未配置，请在服务端环境变量或设置页中配置 API Key");
        }
        return chat(config, systemPrompt, userPrompt, properties.getMaxTokens(),
                properties.getTimeoutSeconds());
    }

    /**
     * 使用显式配置发起一次对话；连接测试会传入草稿配置，避免改动已保存的配置。
     */
    public String chat(AiRuntimeConfig config, String systemPrompt, String userPrompt,
                       int maxTokens, int timeoutSeconds) {
        if (config.apiKey() == null || config.apiKey().isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "AI 服务未配置，请在服务端环境变量或设置页中配置 API Key");
        }

        ChatRequest request = new ChatRequest(
                config.model(),
                List.of(new ChatMessage("system", systemPrompt),
                        new ChatMessage("user", userPrompt)),
                TEMPERATURE,
                maxTokens);
        ChatResponse response;
        // 每次请求使用独立的短生命周期客户端，请求结束后在 finally 中关闭，避免连接池/套接字泄漏
        CloseableHttpClient httpClient = buildHttpClient(config.runtimeOverride());
        try {
            HttpComponentsClientHttpRequestFactory requestFactory =
                    new HttpComponentsClientHttpRequestFactory(httpClient);
            requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
            requestFactory.setConnectionRequestTimeout(CONNECT_TIMEOUT);
            requestFactory.setReadTimeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)));
            RestClient restClient = RestClient.builder()
                    .baseUrl(config.baseUrl())
                    .requestFactory(requestFactory)
                    .build();
            response = restClient.post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + config.apiKey().trim())
                    .body(request)
                    .retrieve()
                    // 显式拒绝 3xx：不跟随 Location，不向重定向目标发送任何请求（更不会再带上 Authorization）
                    .onStatus(HttpStatusCode::is3xxRedirection, (req, res) -> {
                        throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                                "AI 服务返回了重定向响应（HTTP " + res.getStatusCode().value() + "），已拒绝跟随");
                    })
                    .body(ChatResponse.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "AI 服务认证失败，请检查 API Key");
            }
            if (status == 429) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "AI 服务请求过于频繁，请稍后重试");
            }
            if (status == 404) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "AI 服务地址或模型不存在（HTTP 404）");
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "AI 服务请求失败（HTTP " + status + "）");
        } catch (RestClientException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "AI 服务请求失败，请稍后重试");
        } finally {
            closeQuietly(httpClient);
        }

        if (response == null || response.choices() == null || response.choices().isEmpty()
                || response.choices().get(0) == null
                || response.choices().get(0).message() == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "AI 服务返回了无效响应，请稍后重试");
        }
        return response.choices().get(0).message().content();
    }

    /**
     * 构建本次请求使用的 HTTP 客户端：始终禁用自动重定向；在线覆盖/已验证草稿（runtimeOverride）额外启用连接阶段的
     * 公网地址校验解析器，使实际建连的 IP 就是本次校验通过的地址，而请求 URI 的 Host/SNI 仍保持原域名（#165）。
     */
    private CloseableHttpClient buildHttpClient(boolean pinPublicAddresses) {
        PoolingHttpClientConnectionManagerBuilder connectionManager =
                PoolingHttpClientConnectionManagerBuilder.create();
        if (pinPublicAddresses) {
            connectionManager.setDnsResolver(new DnsResolver() {
                @Override
                public InetAddress[] resolve(String host) throws UnknownHostException {
                    // 连接管理器拿到的是本次重新解析并校验为公网的地址，随后只用这些地址建连
                    return baseUrlPolicy.resolvePublicAddresses(host);
                }

                @Override
                public String resolveCanonicalHostname(String host) {
                    // 不做反向解析，避免绕过校验器的系统 DNS 查询；TLS/Host 校验仍使用请求 URI 的原主机名
                    return host;
                }
            });
        }
        HttpClientBuilder builder = HttpClients.custom()
                .setConnectionManager(connectionManager.build())
                // 显式关闭 HttpClient 的自动重定向（默认会跟随同协议 3xx）
                .disableRedirectHandling();
        if (!pinPublicAddresses) {
            // 环境变量配置保留旧 HttpURLConnection 的 JVM 系统代理等行为；在线配置不走代理，确保连接固定在校验后的公网 IP
            builder.useSystemProperties();
        }
        return builder.build();
    }

    private static void closeQuietly(CloseableHttpClient httpClient) {
        try {
            httpClient.close();
        } catch (IOException ignored) {
            // 请求响应已读取完毕；关闭连接池失败不影响结果，也不记录可能含内部地址的底层异常
        }
    }

    private record ChatRequest(String model, List<ChatMessage> messages, double temperature,
                               @JsonProperty("max_tokens") int maxTokens) {
    }

    private record ChatMessage(String role, String content) {
    }

    private record ChatResponse(List<Choice> choices) {
    }

    private record Choice(ChatMessage message) {
    }
}
