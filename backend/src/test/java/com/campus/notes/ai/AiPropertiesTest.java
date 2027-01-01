/**
 * 文件作用：验证 AiProperties 在多供应商（deepseek/glm）配置下 effectiveApiKey() 的选取优先级与降级规则。
 * 所属层次：测试层（JUnit 测试）
 * 代码逻辑：
 * 1. 构造 AiProperties 后分别设置通用 apiKey、deepseekApiKey、glmApiKey，断言通用 Key 去除首尾空白后优先级最高。
 * 2. 断言通用 Key 为空时按 provider（忽略大小写与空格）选用对应供应商的专属 Key。
 * 3. 断言某个供应商 Key 缺失时绝不会回退去使用另一个供应商的 Key，避免跨供应商串用密钥。
 * 4. 断言所有 Key 均为空白时 effectiveApiKey() 返回空串表示未配置，并顺带校验 maxTokens 默认值为 1024。
 */
package com.campus.notes.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AiPropertiesTest {

    @Test
    void nonBlankGenericKeyHasHighestPrecedence() {
        AiProperties properties = new AiProperties();
        properties.setProvider("glm");
        properties.setApiKey("  generic-test-key  ");
        properties.setDeepseekApiKey("deepseek-test-key");
        properties.setGlmApiKey("glm-test-key");

        assertThat(properties.effectiveApiKey()).isEqualTo("generic-test-key");
    }

    @Test
    void selectedProviderKeyIsUsed() {
        AiProperties properties = new AiProperties();
        properties.setApiKey(null);
        properties.setDeepseekApiKey("deepseek-test-key");
        properties.setGlmApiKey("glm-test-key");

        properties.setProvider(" GLM ");
        assertThat(properties.effectiveApiKey()).isEqualTo("glm-test-key");

        properties.setProvider("deepseek");
        assertThat(properties.effectiveApiKey()).isEqualTo("deepseek-test-key");
    }

    @Test
    void neverFallsBackToTheOtherProvidersKey() {
        AiProperties properties = new AiProperties();
        properties.setApiKey(" ");
        properties.setGlmApiKey("glm-test-key");
        properties.setDeepseekApiKey("");

        properties.setProvider("deepseek");
        assertThat(properties.effectiveApiKey()).isEmpty();

        properties.setProvider("glm");
        properties.setDeepseekApiKey("deepseek-test-key");
        properties.setGlmApiKey(null);
        assertThat(properties.effectiveApiKey()).isEmpty();
    }

    @Test
    void allBlankKeysMeanUnconfigured() {
        AiProperties properties = new AiProperties();
        properties.setApiKey(" ");
        properties.setDeepseekApiKey(null);
        properties.setGlmApiKey(" ");

        assertThat(properties.effectiveApiKey()).isEmpty();
        assertThat(properties.getMaxTokens()).isEqualTo(1024);
    }

    @Test
    void dailyQuotaDefaultsAreUser200Global2000() {
        AiProperties properties = new AiProperties();

        assertThat(properties.getDailyUserLimit()).isEqualTo(200);
        assertThat(properties.getDailyGlobalLimit()).isEqualTo(2000);

        // 0 = 不限制，仅验证 setter 通道正常工作
        properties.setDailyUserLimit(0);
        properties.setDailyGlobalLimit(0);
        assertThat(properties.getDailyUserLimit()).isZero();
        assertThat(properties.getDailyGlobalLimit()).isZero();
    }
}
