/**
 * 文件作用：验证 AI 配置服务的脱敏展示、在线更新加密/保留/清除 Key、参数校验、清除覆盖与连接测试。
 * 所属层次：测试层（JUnit 测试）
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.campus.notes.ai.dto.AiSettingsResponse;
import com.campus.notes.ai.dto.AiSettingsTestRequest;
import com.campus.notes.ai.dto.AiSettingsUpdateRequest;
import com.campus.notes.auth.AuthUser;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;

@ExtendWith(MockitoExtension.class)
class AiSettingsServiceTest {

    private static final AuthUser ADMIN = new AuthUser(1L, "admin", "ADMIN");
    private static final AuthUser STUDENT = new AuthUser(2L, "alice", "STUDENT");

    @Mock
    AiConfigProvider configProvider;

    @Mock
    AiSettingMapper settingMapper;

    @Mock
    OpenAiCompatibleChatClient chatClient;

    private final AiSettingsCipher cipher = new AiSettingsCipher("service-test-secret");
    private final AiBaseUrlPolicy baseUrlPolicy = new AiBaseUrlPolicy(host -> {
        boolean literal = host.matches("[0-9.]+") || host.contains(":");
        if (literal) {
            return InetAddress.getAllByName(host);
        }
        return new InetAddress[] { InetAddress.getByName("93.184.216.34") };
    });
    private AiSettingsService service;

    @BeforeEach
    void setUp() {
        service = new AiSettingsService(
                configProvider, settingMapper, cipher, chatClient, baseUrlPolicy);
    }

    @Test
    void getReturnsMaskedKeySourceAndPermissionWithoutLeakingTheKey() {
        when(configProvider.current()).thenReturn(runtimeConfig("sk-real-secret-value", true));

        AiSettingsResponse adminResponse = service.get(ADMIN);
        AiSettingsResponse studentResponse = service.get(STUDENT);

        assertThat(adminResponse.configured()).isTrue();
        assertThat(adminResponse.apiKeyMasked()).isEqualTo(AiSettingsService.MASK);
        assertThat(adminResponse.apiKeyMasked()).doesNotContain("real-secret");
        assertThat(adminResponse.apiKeySource()).isEqualTo("runtime");
        assertThat(adminResponse.runtimeOverride()).isTrue();
        assertThat(adminResponse.canEdit()).isTrue();
        assertThat(adminResponse.baseUrl()).isEqualTo(runtimeConfig("sk-real-secret-value", true).baseUrl());
        assertThat(studentResponse.canEdit()).isFalse();
        assertThat(studentResponse.baseUrl()).isEmpty();
        assertThat(studentResponse.apiKeySource()).isEqualTo("runtime");
    }

    @Test
    void getWithNoKeyReportsUnconfiguredAndEmptyMask() {
        when(configProvider.current()).thenReturn(new AiRuntimeConfig(
                "deepseek", "https://api.deepseek.com", "deepseek-chat", "",
                AiRuntimeConfig.ApiKeySource.NONE, false, null));

        AiSettingsResponse response = service.get(STUDENT);

        assertThat(response.configured()).isFalse();
        assertThat(response.apiKeyMasked()).isEmpty();
        assertThat(response.apiKeySource()).isEqualTo("none");
    }

    @Test
    void updateEncryptsNewKeyAndStripsBaseUrlTrailingSlash() {
        when(settingMapper.selectById(1)).thenReturn(null);
        when(configProvider.current()).thenReturn(runtimeConfig("sk-new-key-value", true));

        AiSettingsResponse response = service.update(ADMIN, new AiSettingsUpdateRequest(
                " DeepSeek ", "https://api.example.com/v1/", " model-x ", " sk-new-key-value ", null));

        ArgumentCaptor<AiSetting> captor = ArgumentCaptor.forClass(AiSetting.class);
        verify(settingMapper).insert(captor.capture());
        AiSetting saved = captor.getValue();
        assertThat(saved.getSettingId()).isEqualTo(1);
        assertThat(saved.getProvider()).isEqualTo("deepseek");
        assertThat(saved.getBaseUrl()).isEqualTo("https://api.example.com/v1");
        assertThat(saved.getModel()).isEqualTo("model-x");
        assertThat(saved.getApiKeyCiphertext())
                .isNotNull()
                .doesNotContain("sk-new-key-value")
                .startsWith("v1:");
        assertThat(cipher.decrypt(saved.getApiKeyCiphertext())).isEqualTo("sk-new-key-value");
        assertThat(saved.getApiKeyUpdatedAt()).isNotNull();
        assertThat(saved.getUpdatedBy()).isEqualTo(1L);
        assertThat(response.configured()).isTrue();
        assertThat(response.apiKeyMasked()).doesNotContain("sk-new-key-value");
        verify(settingMapper, never()).updateById(any(AiSetting.class));
    }

    @Test
    void updateWithoutKeyKeepsExistingCiphertext() {
        String existingCiphertext = cipher.encrypt("sk-existing");
        AiSetting existing = existingSetting(existingCiphertext);
        LocalDateTime originalKeyTime = existing.getApiKeyUpdatedAt();
        when(settingMapper.selectById(1)).thenReturn(existing);
        when(configProvider.current()).thenReturn(runtimeConfig("sk-existing", true));

        service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.deepseek.com", "deepseek-chat-v2", "", false));

        ArgumentCaptor<AiSetting> captor = ArgumentCaptor.forClass(AiSetting.class);
        verify(settingMapper).updateById(captor.capture());
        assertThat(captor.getValue().getApiKeyCiphertext()).isEqualTo(existingCiphertext);
        assertThat(captor.getValue().getApiKeyUpdatedAt()).isEqualTo(originalKeyTime);
        assertThat(captor.getValue().getProvider()).isEqualTo("deepseek");
        assertThat(captor.getValue().getUpdatedBy()).isEqualTo(1L);
    }

    @Test
    void updateRejectsOriginChangeWithoutNewKeyOrClear() {
        when(configProvider.current()).thenReturn(runtimeConfig("sk-existing", true));

        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.example.com/v1", "deepseek-chat", null, false)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).contains("API Key");
                });

        verifyNoInteractions(settingMapper);
    }

    @Test
    void updateAllowsOriginChangeWhenKeyIsExplicitlyCleared() {
        AiSetting existing = existingSetting(cipher.encrypt("sk-existing"));
        when(configProvider.current()).thenReturn(runtimeConfig("sk-existing", true));
        when(settingMapper.selectById(1)).thenReturn(existing);

        service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.example.com/v1", "deepseek-chat", null, true));

        ArgumentCaptor<AiSetting> captor = ArgumentCaptor.forClass(AiSetting.class);
        verify(settingMapper).updateById(captor.capture());
        assertThat(captor.getValue().getApiKeyCiphertext()).isNull();
        assertThat(captor.getValue().getBaseUrl()).isEqualTo("https://api.example.com/v1");
    }

    @Test
    void updateRejectsPrivateOrInsecureBaseUrl() {
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "http://93.184.216.34", "m", "sk-abc", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://127.0.0.1/v1", "m", "sk-abc", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://169.254.169.254/latest", "m", "sk-abc", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(settingMapper, configProvider);
    }

    @Test
    void updateCanClearStoredKey() {
        AiSetting existing = existingSetting(cipher.encrypt("sk-existing"));
        when(settingMapper.selectById(1)).thenReturn(existing);
        when(configProvider.current()).thenReturn(runtimeConfig("", true));

        AiSettingsResponse response = service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.deepseek.com", "deepseek-chat", null, true));

        ArgumentCaptor<AiSetting> captor = ArgumentCaptor.forClass(AiSetting.class);
        verify(settingMapper).updateById(captor.capture());
        assertThat(captor.getValue().getApiKeyCiphertext()).isNull();
        assertThat(captor.getValue().getApiKeyUpdatedAt()).isNull();
        assertThat(response.configured()).isFalse();
    }

    @Test
    void updateRejectsAmbiguousKeyOperationsAndInvalidFields() {
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.deepseek.com", "m", "sk-abc", true)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).contains("不能同时设置");
                });
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "unknown", "https://api.deepseek.com", "m", null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "ftp://api.example.com", "m", null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://user:pass@api.example.com", "m", null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.update(ADMIN, new AiSettingsUpdateRequest(
                "deepseek", "https://api.example.com", "m", "sk key with spaces", null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(settingMapper, configProvider);
    }

    @Test
    void clearRemovesOverrideAndReturnsEnvironmentConfiguration() {
        when(settingMapper.deleteById(1)).thenReturn(1);
        when(configProvider.current()).thenReturn(new AiRuntimeConfig(
                "deepseek", "https://api.deepseek.com", "deepseek-chat", "env-key",
                AiRuntimeConfig.ApiKeySource.ENVIRONMENT, false, null));

        AiSettingsResponse response = service.clear(ADMIN);

        assertThat(response.runtimeOverride()).isFalse();
        assertThat(response.apiKeySource()).isEqualTo("environment");
        verify(settingMapper).deleteById(1);
    }

    @Test
    void testConnectionUsesDraftProviderAndModelWithSavedKeyForCurrentBaseUrl() {
        when(configProvider.current()).thenReturn(runtimeConfig("saved-secret", false));
        when(chatClient.chat(any(AiRuntimeConfig.class), anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("OK");

        service.testConnection(ADMIN, new AiSettingsTestRequest(
                "glm", null, "draft-model", null));

        ArgumentCaptor<AiRuntimeConfig> captor = ArgumentCaptor.forClass(AiRuntimeConfig.class);
        verify(chatClient).chat(captor.capture(), anyString(), anyString(), eq(8), eq(15));
        assertThat(captor.getValue().provider()).isEqualTo("glm");
        assertThat(captor.getValue().baseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(captor.getValue().model()).isEqualTo("draft-model");
        assertThat(captor.getValue().apiKey()).isEqualTo("saved-secret");
        verifyNoInteractions(settingMapper);
    }

    @Test
    void testConnectionUsesExplicitKeyWithDraftBaseUrl() {
        when(configProvider.current()).thenReturn(runtimeConfig("saved-secret", false));
        when(chatClient.chat(any(AiRuntimeConfig.class), anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("OK");

        service.testConnection(ADMIN, new AiSettingsTestRequest(
                "glm", "https://draft.example.com/v1/", "draft-model", "sk-draft-key"));

        ArgumentCaptor<AiRuntimeConfig> captor = ArgumentCaptor.forClass(AiRuntimeConfig.class);
        verify(chatClient).chat(captor.capture(), anyString(), anyString(), eq(8), eq(15));
        assertThat(captor.getValue().baseUrl()).isEqualTo("https://draft.example.com/v1");
        assertThat(captor.getValue().apiKey()).isEqualTo("sk-draft-key");
        // 已通过公网 HTTPS 策略校验的草稿地址需要启用连接阶段公网 IP 固定（#165）
        assertThat(captor.getValue().runtimeOverride()).isTrue();
        verifyNoInteractions(settingMapper);
    }

    @Test
    void testConnectionRejectsDifferentBaseUrlWithoutExplicitKey() {
        when(configProvider.current()).thenReturn(runtimeConfig("saved-secret", false));

        assertThatThrownBy(() -> service.testConnection(ADMIN, new AiSettingsTestRequest(
                null, "https://draft.example.com/v1", null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).contains("未提供 API Key");
                });
        verifyNoInteractions(chatClient);
    }

    @Test
    void testConnectionAllowsTestingCurrentHttpLocalConfigWithSavedKey() {
        AiRuntimeConfig local = new AiRuntimeConfig(
                "deepseek", "http://127.0.0.1:11434", "local-model", "saved-secret",
                AiRuntimeConfig.ApiKeySource.ENVIRONMENT, false, null);
        when(configProvider.current()).thenReturn(local);
        when(chatClient.chat(any(AiRuntimeConfig.class), anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("OK");

        service.testConnection(ADMIN, new AiSettingsTestRequest(
                null, "http://127.0.0.1:11434/", null, null));

        ArgumentCaptor<AiRuntimeConfig> captor = ArgumentCaptor.forClass(AiRuntimeConfig.class);
        verify(chatClient).chat(captor.capture(), anyString(), anyString(), eq(8), eq(15));
        assertThat(captor.getValue().baseUrl()).isEqualTo("http://127.0.0.1:11434");
        assertThat(captor.getValue().apiKey()).isEqualTo("saved-secret");
        // 环境变量配置允许本机 HTTP 服务，不做公网地址固定
        assertThat(captor.getValue().runtimeOverride()).isFalse();
    }

    @Test
    void testConnectionRejectsPrivateBaseUrlEvenWithExplicitKey() {
        when(configProvider.current()).thenReturn(runtimeConfig("saved-secret", false));

        assertThatThrownBy(() -> service.testConnection(ADMIN, new AiSettingsTestRequest(
                "deepseek", "https://127.0.0.1/v1", "m", "sk-draft-key")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verifyNoInteractions(chatClient);
    }

    @Test
    void testConnectionRequiresSomeKey() {
        when(configProvider.current()).thenReturn(runtimeConfig("", false));

        assertThatThrownBy(() -> service.testConnection(ADMIN, new AiSettingsTestRequest(
                null, null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).contains("API Key");
                });
        verifyNoInteractions(chatClient);
    }

    @Test
    void testConnectionWrapsUpstreamErrorsWithoutEchoingTheKey() {
        when(configProvider.current()).thenReturn(runtimeConfig("saved-secret", false));
        when(chatClient.chat(any(AiRuntimeConfig.class), anyString(), anyString(), anyInt(), anyInt()))
                .thenThrow(new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "AI 服务认证失败，请检查 API Key"));

        assertThatThrownBy(() -> service.testConnection(ADMIN, new AiSettingsTestRequest(
                null, null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getMessage()).startsWith("连接测试失败：");
                    assertThat(ex.getMessage()).doesNotContain("saved-secret");
                });
    }

    private static AiRuntimeConfig runtimeConfig(String apiKey, boolean runtimeOverride) {
        return new AiRuntimeConfig(
                "deepseek", "https://api.deepseek.com", "deepseek-chat", apiKey,
                apiKey.isBlank() ? AiRuntimeConfig.ApiKeySource.NONE : AiRuntimeConfig.ApiKeySource.RUNTIME,
                runtimeOverride, runtimeOverride ? LocalDateTime.now() : null);
    }

    private AiSetting existingSetting(String ciphertext) {
        AiSetting existing = new AiSetting();
        existing.setSettingId(1);
        existing.setProvider("deepseek");
        existing.setBaseUrl("https://api.deepseek.com");
        existing.setModel("deepseek-chat");
        existing.setApiKeyCiphertext(ciphertext);
        existing.setApiKeyUpdatedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        existing.setUpdatedBy(1L);
        existing.setUpdatedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        return existing;
    }
}
