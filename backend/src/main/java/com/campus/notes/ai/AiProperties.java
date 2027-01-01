package com.campus.notes.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

// @ConfigurationProperties：Spring Boot 提供的批量外部配置绑定注解。
@ConfigurationProperties(prefix = "ai")
// prefix = "ai"：告诉 Spring Boot 只盯着配置文件/环境变量里以 ai.（或
// AI_）开头的那一组配置。SpringBoot启动时，会把这组配置逐个匹配到类的属性上，并调用对应的set方法进行设置
// 类型安全与集中管理：像 timeoutSeconds 和 maxTokens 会自动从字符串转成 int；所有 AI
// 相关配置都收拢在一个类里，其他业务类（如 OpenAiCompatibleChatClient）只需要注入这一个 AiProperties
// 对象就行，不用到处写 @Value。
public class AiProperties {

    // 给所有属性都设置了默认值
    private String provider = "deepseek";
    private String baseUrl = "https://api.deepseek.com";
    private String model = "deepseek-chat";
    private String apiKey = "";
    private String deepseekApiKey = "";
    private String glmApiKey = "";
    private int timeoutSeconds = 120;
    private int maxTokens = 1024;
    /** 单用户每日 AI 问答配额；0 = 不限制。 */
    private int dailyUserLimit = 200;
    /** 全站每日 AI 问答总配额；0 = 不限制。 */
    private int dailyGlobalLimit = 2000;
    /** AES-GCM 加密在线保存的 AI Key；留空时回退 jwt.secret。 */
    private String settingsEncryptionKey = "";

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getDeepseekApiKey() {
        return deepseekApiKey;
    }

    public void setDeepseekApiKey(String deepseekApiKey) {
        this.deepseekApiKey = deepseekApiKey;
    }

    public String getGlmApiKey() {
        return glmApiKey;
    }

    public void setGlmApiKey(String glmApiKey) {
        this.glmApiKey = glmApiKey;
    }

    public String effectiveApiKey() {
        // 判断是否为空否则返回trim后的字符串
        String genericKey = nonBlankKey(apiKey);

        // 有主key则直接返回主key
        if (genericKey != null) {
            return genericKey;
        }

        // 否则校验provider是否为glm
        // equalsIgnoreCase: 忽略大小写比较字符串
        boolean useGlm = provider != null && "glm".equalsIgnoreCase(provider.trim());

        // provider为空或者不为glm则返回空字符串
        if (!useGlm && (provider == null || provider.isBlank()
                || !"deepseek".equalsIgnoreCase(provider.trim()))) {
            return "";
        }

        // 按厂商取出对应的 Key，是否为glm则返回glmApiKey，否则返回deepseekApiKey
        String providerKey = nonBlankKey(useGlm ? glmApiKey : deepseekApiKey);
        // 保底返回空串
        return providerKey == null ? "" : providerKey;
    }

    // nonBlankKey：判断字符串是否为空或长度为 0，是就返回null，否则返回trim()后的字符串
    private static String nonBlankKey(String key) {
        // isblank()：判断字符串是否为空或长度为 0
        return key == null || key.isBlank() ? null : key.trim();
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

    public int getDailyUserLimit() {
        return dailyUserLimit;
    }

    public void setDailyUserLimit(int dailyUserLimit) {
        this.dailyUserLimit = dailyUserLimit;
    }

    public int getDailyGlobalLimit() {
        return dailyGlobalLimit;
    }

    public void setDailyGlobalLimit(int dailyGlobalLimit) {
        this.dailyGlobalLimit = dailyGlobalLimit;
    }

    public String getSettingsEncryptionKey() {
        return settingsEncryptionKey;
    }

    public void setSettingsEncryptionKey(String settingsEncryptionKey) {
        this.settingsEncryptionKey = settingsEncryptionKey;
    }
}
