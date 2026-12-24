/**
 * 文件作用：AI 问答接口的响应体，返回模型回答正文、引用的笔记来源以及本轮所属的会话信息
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：
 * 1. sessionId 为本轮对话所属的会话（新建或已有），前端据此在后续提问时传入。
 * 2. status 为 done 或 error：AI 服务调用失败时接口仍返回 200，answer 为 null、errorMessage 为可读原因，
 *    该失败回答同样已记录到会话中，可用 assistantMessageId 重试。
 * 3. answer 为模型生成的回答文本，由业务层保证非空白并截断到最大长度；sources 与回答中 [1][2] 引用编号一一对应。
 * 4. 无检索结果时 answer 为固定提示语且 sources 为空列表。
 */
package com.campus.notes.ai.dto;

import java.util.List;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

public record AiChatResponse(
        @JsonSerialize(using = ToStringSerializer.class) Long sessionId,
        String status,
        String answer,
        List<AiSourceResponse> sources,
        String errorMessage,
        @JsonSerialize(using = ToStringSerializer.class) Long assistantMessageId) {

    public static final String STATUS_DONE = "done";
    public static final String STATUS_ERROR = "error";

    /** 仅含回答与来源的简化形式，供不关心会话的调用方（如单元测试）使用。 */
    public AiChatResponse(String answer, List<AiSourceResponse> sources) {
        this(null, STATUS_DONE, answer, sources, null, null);
    }
}
