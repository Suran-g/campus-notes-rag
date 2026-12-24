/**
 * 文件作用：删除会话的响应体。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：deleted 固定为 true；会话不存在或不属于当前用户时接口返回 404 而不是本对象。
 */
package com.campus.notes.ai.dto;

public record AiChatSessionDeleteResponse(boolean deleted) {
}
