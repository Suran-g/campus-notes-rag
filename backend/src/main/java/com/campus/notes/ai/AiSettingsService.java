/**
 * 文件作用：AI 配置的业务服务：查询生效配置（掩码展示）、管理员在线修改/清除覆盖、校验参数并测试连接。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. get 读取 AiRuntimeConfigResolver 的结果，返回 provider/baseUrl/model、configured、固定掩码与 Key 来源；不返回明文 Key；
 *    baseUrl 只对 ADMIN 返回真实地址，非管理员返回空字符串，避免向普通用户暴露内网/服务拓扑。
 * 2. update 校验 provider/baseUrl/model/Key（baseUrl 仅允许公网 HTTPS），按需加密保存新 Key、保持或清除 Key；修改 baseUrl 来源时必须同时提供新 Key 或清除 Key，写审计日志（只记录操作者与变更字段，不记录 Key）。方法加了 @Transactional。
 * 3. clear 删除单例覆盖行，恢复环境变量配置，同样写审计日志。
 * 4. testConnection 允许用草稿 provider/model 向当前 baseUrl 发一次最小请求；只有请求显式传入 apiKey 时才允许替换 baseUrl，且草稿 baseUrl 必须是公网 HTTPS。失败包装为可读错误，不回显上游响应体。
 * 5. 每次保存/清除后重新读取生效配置，保证下一次模型调用立即使用新配置（无需重启）。
 */
package com.campus.notes.ai;

import java.time.LocalDateTime;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.campus.notes.ai.AiRuntimeConfig.ApiKeySource;
import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.ai.dto.AiSettingsTestRequest;
import com.campus.notes.ai.dto.AiSettingsUpdateRequest;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.auth.AuthUser;

@Service
public class AiSettingsService {

    private static final Logger log = LoggerFactory.getLogger(AiSettingsService.class);
    static final String MASK = "••••••••";
    static final int TEST_MAX_TOKENS = 8;
    static final int TEST_TIMEOUT_SECONDS = 15;

    private final AiConfigProvider configProvider;
    private final AiSettingMapper settingMapper;
    private final AiSettingsCipher cipher;
    private final OpenAiCompatibleChatClient chatClient;
    private final AiBaseUrlPolicy baseUrlPolicy;

    public AiSettingsService(AiConfigProvider configProvider, AiSettingMapper settingMapper,
                             AiSettingsCipher cipher, OpenAiCompatibleChatClient chatClient,
                             AiBaseUrlPolicy baseUrlPolicy) {
        this.configProvider = configProvider;
        this.settingMapper = settingMapper;
        this.cipher = cipher;
        this.chatClient = chatClient;
        this.baseUrlPolicy = baseUrlPolicy;
    }

    public AiSettingsResponse get(AuthUser actor) {
        return toResponse(configProvider.current(), actor);
    }

    @Transactional
    public AiSettingsResponse update(AuthUser actor, AiSettingsUpdateRequest request) {
        String provider = AiSettingsValidator.provider(request.provider());
        String baseUrl = baseUrlPolicy.validateHttpsPublicUrl(request.baseUrl());
        String model = AiSettingsValidator.model(request.model());
        String rawKey = request.apiKey() == null ? "" : request.apiKey().trim();
        boolean clear = Boolean.TRUE.equals(request.clearApiKey());
        if (clear && !rawKey.isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "apiKey 与 clearApiKey 不能同时设置");
        }
        String newKey = rawKey.isBlank() ? null : AiSettingsValidator.apiKey(rawKey);
        AiRuntimeConfig current = configProvider.current();
        boolean originChanged = !AiBaseUrlPolicy.sameOrigin(current.baseUrl(), baseUrl);
        if (originChanged && newKey == null && !clear) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "修改服务地址的协议、主机或端口时，需要同时填写新的 API Key 或清除在线 Key");
        }

        AiSetting saved = settingMapper.selectById(AiRuntimeConfigResolver.SINGLETON_ID);
        boolean inserting = saved == null;
        AiSetting next = inserting ? new AiSetting() : saved;
        next.setSettingId(AiRuntimeConfigResolver.SINGLETON_ID);
        next.setProvider(provider);
        next.setBaseUrl(baseUrl);
        next.setModel(model);
        boolean keyChanged = false;
        if (clear) {
            next.setApiKeyCiphertext(null);
            next.setApiKeyUpdatedAt(null);
            keyChanged = true;
        } else if (newKey != null) {
            next.setApiKeyCiphertext(cipher.encrypt(newKey));
            next.setApiKeyUpdatedAt(LocalDateTime.now());
            keyChanged = true;
        }
        next.setUpdatedBy(actor.userId());
        next.setUpdatedAt(LocalDateTime.now());
        if (inserting) {
            settingMapper.insert(next);
        } else {
            settingMapper.updateById(next);
        }
        log.info("AI settings updated by userId={} username={} provider={} model={} apiKeyChanged={} runtimeOverride={}",
                actor.userId(), actor.username(), provider, model, keyChanged, true);
        return toResponse(configProvider.current(), actor);
    }

    public AiSettingsResponse clear(AuthUser actor) {
        int deleted = settingMapper.deleteById(AiRuntimeConfigResolver.SINGLETON_ID);
        log.info("AI settings override cleared by userId={} username={} removed={}",
                actor.userId(), actor.username(), deleted > 0);
        return toResponse(configProvider.current(), actor);
    }

    public void testConnection(AuthUser actor, AiSettingsTestRequest request) {
        AiRuntimeConfig current = configProvider.current();
        String provider = isBlank(request.provider())
                ? current.provider()
                : AiSettingsValidator.provider(request.provider());
        String model = isBlank(request.model())
                ? current.model()
                : AiSettingsValidator.model(request.model());
        String explicitKey = isBlank(request.apiKey())
                ? null
                : AiSettingsValidator.apiKey(request.apiKey());
        String requestedBaseUrl = isBlank(request.baseUrl())
                ? null
                : stripTrailingSlashes(request.baseUrl());
        String currentBaseUrl = stripTrailingSlashes(current.baseUrl());
        String baseUrl;
        String apiKey;
        boolean validatedDraftBaseUrl = false;
        if (requestedBaseUrl == null || requestedBaseUrl.equals(currentBaseUrl)) {
            // 测试当前生效配置（环境变量配置允许是本机 HTTP 地址）；不把 Key 发往其它地址。
            baseUrl = currentBaseUrl;
            apiKey = explicitKey == null ? current.apiKey() : explicitKey;
        } else {
            if (explicitKey == null) {
                throw new BusinessException(ErrorCode.PARAM_INVALID,
                        "未提供 API Key 时只能测试当前生效的 AI 服务地址");
            }
            baseUrl = baseUrlPolicy.validateHttpsPublicUrl(requestedBaseUrl);
            apiKey = explicitKey;
            validatedDraftBaseUrl = true;
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请先填写 API Key");
        }

        AiRuntimeConfig candidate = new AiRuntimeConfig(
                provider, baseUrl, model, apiKey, ApiKeySource.RUNTIME,
                // 在线覆盖或本次已通过公网 HTTPS 校验的草稿地址，都需要客户端在连接阶段固定校验后的 IP（#165）
                current.runtimeOverride() || validatedDraftBaseUrl,
                current.updatedAt());
        try {
            chatClient.chat(candidate, "You are a connection check. Reply with OK.", "ping",
                    TEST_MAX_TOKENS, TEST_TIMEOUT_SECONDS);
        } catch (BusinessException ex) {
            throw new BusinessException(ex.getErrorCode(), "连接测试失败：" + ex.getMessage());
        } catch (RuntimeException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "连接测试失败，请稍后重试");
        }
        log.info("AI connection test succeeded by userId={} username={} provider={} model={}",
                actor.userId(), actor.username(), provider, model);
    }

    private AiSettingsResponse toResponse(AiRuntimeConfig config, AuthUser actor) {
        boolean configured = config.configured();
        boolean admin = actor != null && "ADMIN".equalsIgnoreCase(actor.role());
        return new AiSettingsResponse(
                config.provider(),
                admin ? config.baseUrl() : "",
                config.model(),
                configured,
                configured ? MASK : "",
                config.apiKeySource().name().toLowerCase(Locale.ROOT),
                config.runtimeOverride(),
                actor != null && "ADMIN".equalsIgnoreCase(actor.role()),
                config.updatedAt());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String stripTrailingSlashes(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
