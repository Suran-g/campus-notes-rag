/**
 * 文件作用：AI 配置查询/更新接口的响应体，展示生效配置、Key 是否已配置与来源，但永不返回明文 Key。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：
 * 1. provider/baseUrl/model/configured 为生效值；apiKeyMasked 在已配置时是固定掩码，不与真实 Key 有任何关联；
 *    baseUrl 仅 ADMIN 可见真实地址，非管理员的响应中恒为空字符串，避免泄露内部服务拓扑。
 * 2. apiKeySource 取值 runtime/environment/none，说明 Key 来自在线配置、环境变量还是未配置。
 * 3. runtimeOverride 表示是否存在在线覆盖；canEdit 只在当前登录用户为 ADMIN 时为 true。
 * 4. updatedAt 为在线覆盖最近保存时间，无覆盖时为 null。
 */
package com.campus.notes.ai.dto;

import java.time.LocalDateTime;

public record AiSettingsResponse(
        String provider,
        String baseUrl,
        String model,
        boolean configured,
        String apiKeyMasked,
        String apiKeySource,
        boolean runtimeOverride,
        boolean canEdit,
        LocalDateTime updatedAt) {
}
