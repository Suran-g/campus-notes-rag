/**
 * 文件作用：会话列表项，供前端展示历史会话。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：sessionId 以字符串输出避免 Long 精度丢失；messageCount 为会话内消息条数；updatedAt 用于按最近活动排序展示。
 */
package com.campus.notes.ai.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDateTime;

public record AiChatSessionSummaryResponse(
        @JsonSerialize(using = ToStringSerializer.class) Long sessionId,
        String title,
        Integer topK,
        long messageCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
