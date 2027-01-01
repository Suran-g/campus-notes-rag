/**
 * 文件作用：当前生效的 AI 配置快照（环境变量与在线覆盖合并后的结果），供模型调用与设置页展示。
 * 所属层次：业务层（Service 内部模型）
 * 代码逻辑：
 * 1. provider/baseUrl/model/apiKey 为生效值；apiKey 只在服务端内部流转，绝不直接写入 HTTP 响应。
 * 2. apiKeySource 标识生效 Key 的来源；runtimeOverride 表示是否存在在线覆盖行（连接测试中已通过公网 HTTPS 校验的草稿也置 true），
 *    OpenAiCompatibleChatClient 据此在连接阶段启用公网地址校验与 IP 固定（#165）。
 * 3. updatedAt 为在线配置最近保存时间，无在线覆盖时为 null。
 */
package com.campus.notes.ai;

import java.time.LocalDateTime;

public record AiRuntimeConfig(
        String provider,
        String baseUrl,
        String model,
        String apiKey,
        ApiKeySource apiKeySource,
        boolean runtimeOverride,
        LocalDateTime updatedAt) {

    public enum ApiKeySource {
        RUNTIME,
        ENVIRONMENT,
        NONE
    }

    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
