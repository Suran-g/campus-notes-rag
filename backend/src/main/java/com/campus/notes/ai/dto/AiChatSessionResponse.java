/**
 * 文件作用：会话详情，包含会话元信息与按顺序排列的全部消息。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：messages 按 message_id 升序；前端据此重建对话并支持在失败消息上重试。
 */
package com.campus.notes.ai.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDateTime;
import java.util.List;

public record AiChatSessionResponse(
        @JsonSerialize(using = ToStringSerializer.class) Long sessionId,
        String title,
        Integer topK,
        List<AiChatMessageResponse> messages,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
