/**
 * 文件作用：合并环境变量（AiProperties）与数据库在线覆盖（ai_setting 单例行），解析当前生效的 AI 配置。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. 无在线覆盖行时直接使用 AiProperties 的 provider/baseUrl/model 与 effectiveApiKey()。
 * 2. 有覆盖行时 provider/baseUrl/model 取覆盖值；Key 优先解密数据库密文，没有密文或解密失败则回退环境变量 Key；
 *    覆盖行的 baseUrl 在使用时再过一次 AiBaseUrlPolicy 校验（防止保存后被改库绕过保存时校验），失败则整体回退环境变量配置。
 *    校验通过的在线配置返回 runtimeOverride=true，OpenAiCompatibleChatClient 会在建立连接时再次解析并校验公网地址、
 *    把连接固定到校验后的 IP（#165）；环境变量配置返回 runtimeOverride=false，不走公网地址固定，仍可指向本机服务。
 * 3. 每次 current() 都重新读取数据库，保存设置后下一次请求立即生效，无需重启。
 * 4. 解密失败只记录不含密文的告警日志并回退环境变量，不让接口 500。
 */
package com.campus.notes.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.campus.notes.ai.AiRuntimeConfig.ApiKeySource;
import com.campus.notes.ai.AiSettingsCipher;
import com.campus.notes.ai.AiSetting;
import com.campus.notes.ai.AiSettingMapper;

@Service
public class AiRuntimeConfigResolver implements AiConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(AiRuntimeConfigResolver.class);
    static final int SINGLETON_ID = 1;

    private final AiProperties properties;
    private final AiSettingMapper settingMapper;
    private final AiSettingsCipher cipher;
    private final AiBaseUrlPolicy baseUrlPolicy;

    public AiRuntimeConfigResolver(AiProperties properties, AiSettingMapper settingMapper,
                                   AiSettingsCipher cipher, AiBaseUrlPolicy baseUrlPolicy) {
        this.properties = properties;
        this.settingMapper = settingMapper;
        this.cipher = cipher;
        this.baseUrlPolicy = baseUrlPolicy;
    }

    @Override
    public AiRuntimeConfig current() {
        AiSetting saved = settingMapper.selectById(SINGLETON_ID);
        String environmentKey = properties.effectiveApiKey();
        if (saved == null) {
            return environmentConfig(environmentKey);
        }

        String runtimeBaseUrl = stripTrailingSlashes(normalize(saved.getBaseUrl()));
        try {
            // 使用时再校验一次：保存校验与真实请求之间存在 DNS rebinding / 直接改库的窗口。
            baseUrlPolicy.validateHttpsPublicUrl(runtimeBaseUrl);
        } catch (RuntimeException ex) {
            // baseUrl 属于管理员配置数据，记录具体地址便于排查；绝不记录任何 Key。
            log.warn("Stored AI base URL failed policy revalidation, falling back to environment configuration: baseUrl={}",
                    runtimeBaseUrl);
            return environmentConfig(environmentKey);
        }

        String runtimeKey = decryptSafely(saved.getApiKeyCiphertext());
        ApiKeySource source;
        String apiKey;
        if (!runtimeKey.isBlank()) {
            apiKey = runtimeKey;
            source = ApiKeySource.RUNTIME;
        } else if (!environmentKey.isBlank()
                && AiBaseUrlPolicy.sameOrigin(saved.getBaseUrl(), properties.getBaseUrl())) {
            // 环境变量 Key 只允许发往环境变量配置的同一个来源（协议+主机+端口），
            // 避免在线覆盖把 baseUrl 指向别处后把环境 Key 带出去。
            apiKey = environmentKey;
            source = ApiKeySource.ENVIRONMENT;
        } else {
            apiKey = "";
            source = ApiKeySource.NONE;
        }
        return new AiRuntimeConfig(
                normalize(saved.getProvider()),
                runtimeBaseUrl,
                normalize(saved.getModel()),
                apiKey,
                source,
                true,
                saved.getUpdatedAt());
    }

    private AiRuntimeConfig environmentConfig(String environmentKey) {
        return new AiRuntimeConfig(
                normalize(properties.getProvider()),
                stripTrailingSlashes(normalize(properties.getBaseUrl())),
                normalize(properties.getModel()),
                environmentKey,
                environmentKey.isBlank() ? ApiKeySource.NONE : ApiKeySource.ENVIRONMENT,
                false,
                null);
    }

    private String decryptSafely(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return "";
        }
        try {
            String plain = cipher.decrypt(ciphertext);
            return plain == null ? "" : plain;
        } catch (RuntimeException ex) {
            // 不记录密文/异常消息细节，避免敏感数据进入日志。
            log.warn("Stored AI API key could not be decrypted; falling back to environment configuration");
            return "";
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stripTrailingSlashes(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
