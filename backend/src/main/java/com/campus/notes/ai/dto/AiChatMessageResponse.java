/**
 * 文件作用：会话详情中的单条消息。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：role 为 user / assistant；status 为 done / error；assistant 且 done 时 sources 非空；content 对 user 是提问原文，对 assistant 是回答或错误信息。
 */
package com.campus.notes.ai.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDateTime;
import java.util.List;

public record AiChatMessageResponse(
        @JsonSerialize(using = ToStringSerializer.class) Long messageId,
        String role,
        String content,
        List<AiSourceResponse> sources,
        String status,
        LocalDateTime createdAt) {
}
