/**
 * 文件作用：验证 AI 配置解析优先级：在线覆盖优先于环境变量，Key 解密失败或为空时回退环境变量。
 * 所属层次：测试层（JUnit 测试）
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AiRuntimeConfigResolverTest {

    @Mock
    AiSettingMapper settingMapper;

    private final AiProperties properties = new AiProperties();
    private final AiSettingsCipher cipher = new AiSettingsCipher("resolver-test-secret");
    private final AiBaseUrlPolicy baseUrlPolicy = new AiBaseUrlPolicy(
            host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")});
    private AiRuntimeConfigResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new AiRuntimeConfigResolver(properties, settingMapper, cipher, baseUrlPolicy);
    }

    @Test
    void usesEnvironmentWhenNoRuntimeOverrideExists() {
        properties.setProvider(" glm ");
        properties.setBaseUrl("https://open.bigmodel.cn/api/paas/v4/");
        properties.setModel(" glm-4.5 ");
        properties.setGlmApiKey("env-glm-key");
        when(settingMapper.selectById(1)).thenReturn(null);

        AiRuntimeConfig config = resolver.current();

        assertThat(config.provider()).isEqualTo("glm");
        assertThat(config.baseUrl()).isEqualTo("https://open.bigmodel.cn/api/paas/v4");
        assertThat(config.model()).isEqualTo("glm-4.5");
        assertThat(config.apiKey()).isEqualTo("env-glm-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.ENVIRONMENT);
        assertThat(config.runtimeOverride()).isFalse();
        assertThat(config.configured()).isTrue();
    }

    @Test
    void runtimeOverrideTakesPrecedenceWithDecryptedKey() {
        properties.setProvider("deepseek");
        properties.setApiKey("env-key-should-not-win");
        LocalDateTime updatedAt = LocalDateTime.of(2026, 12, 22, 10, 0);
        AiSetting saved = setting("https://api.example.com/v1/", "model-online",
                cipher.encrypt("runtime-secret-key"));
        saved.setUpdatedAt(updatedAt);
        when(settingMapper.selectById(1)).thenReturn(saved);

        AiRuntimeConfig config = resolver.current();

        assertThat(config.provider()).isEqualTo("deepseek");
        assertThat(config.baseUrl()).isEqualTo("https://api.example.com/v1");
        assertThat(config.model()).isEqualTo("model-online");
        assertThat(config.apiKey()).isEqualTo("runtime-secret-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.RUNTIME);
        assertThat(config.runtimeOverride()).isTrue();
        assertThat(config.updatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void runtimeRowWithoutKeyFallsBackToEnvironmentKey() {
        properties.setApiKey("env-key");
        properties.setBaseUrl("https://api.example.com");
        when(settingMapper.selectById(1)).thenReturn(setting("https://api.example.com", "m", null));

        AiRuntimeConfig config = resolver.current();

        assertThat(config.apiKey()).isEqualTo("env-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.ENVIRONMENT);
        assertThat(config.runtimeOverride()).isTrue();
    }

    @Test
    void runtimeRowWithoutKeyDoesNotSendEnvironmentKeyToDifferentOrigin() {
        properties.setApiKey("env-key");
        properties.setBaseUrl("https://api.deepseek.com");
        when(settingMapper.selectById(1)).thenReturn(setting("https://api.example.com", "m", null));

        AiRuntimeConfig config = resolver.current();

        assertThat(config.apiKey()).isEmpty();
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.NONE);
        assertThat(config.configured()).isFalse();
        assertThat(config.runtimeOverride()).isTrue();
    }

    @Test
    void envKeyIsNotReusedWhenOnlySchemeChanges() {
        properties.setApiKey("env-key");
        properties.setBaseUrl("https://api.example.com");
        when(settingMapper.selectById(1)).thenReturn(setting("http://api.example.com", "m", null));

        AiRuntimeConfig config = resolver.current();

        // http 的覆盖地址在使用时校验失败，整体回退环境变量配置（环境 Key 仍只发往环境配置的地址）。
        assertThat(config.baseUrl()).isEqualTo("https://api.example.com");
        assertThat(config.apiKey()).isEqualTo("env-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.ENVIRONMENT);
    }

    @Test
    void runtimeRowFailingBaseUrlRevalidationFallsBackToEnvironment() {
        AiBaseUrlPolicy rejectingPolicy = new AiBaseUrlPolicy(host -> {
            throw new java.net.UnknownHostException(host);
        });
        resolver = new AiRuntimeConfigResolver(properties, settingMapper, cipher, rejectingPolicy);
        properties.setProvider("glm");
        properties.setBaseUrl("https://open.bigmodel.cn/api/paas/v4");
        properties.setModel("glm-4.5");
        properties.setApiKey("env-key");
        when(settingMapper.selectById(1)).thenReturn(
                setting("https://unresolvable.invalid/v1", "model-online", cipher.encrypt("runtime-secret")));

        AiRuntimeConfig config = resolver.current();

        assertThat(config.baseUrl()).isEqualTo("https://open.bigmodel.cn/api/paas/v4");
        assertThat(config.model()).isEqualTo("glm-4.5");
        assertThat(config.apiKey()).isEqualTo("env-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.ENVIRONMENT);
        assertThat(config.runtimeOverride()).isFalse();
    }

    @Test
    void unreadableCiphertextFallsBackWithoutBreakingRequests() {
        properties.setApiKey("env-key");
        properties.setBaseUrl("https://api.example.com");
        when(settingMapper.selectById(1)).thenReturn(
                setting("https://api.example.com", "m", "v1:this-is-not-valid"));

        AiRuntimeConfig config = resolver.current();

        assertThat(config.apiKey()).isEqualTo("env-key");
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.ENVIRONMENT);
    }

    @Test
    void noKeysAnywhereMeansUnconfigured() {
        when(settingMapper.selectById(1)).thenReturn(setting("https://api.example.com", "m", null));

        AiRuntimeConfig config = resolver.current();

        assertThat(config.configured()).isFalse();
        assertThat(config.apiKeySource()).isEqualTo(AiRuntimeConfig.ApiKeySource.NONE);
    }

    private static AiSetting setting(String baseUrl, String model, String keyCiphertext) {
        AiSetting setting = new AiSetting();
        setting.setSettingId(1);
        setting.setProvider("deepseek");
        setting.setBaseUrl(baseUrl);
        setting.setModel(model);
        setting.setApiKeyCiphertext(keyCiphertext);
        return setting;
    }
}
