package com.campus.notes.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 会话内的一条消息：用户提问或 AI 回答；status 为 done / error，sources 为回答引用来源的 JSON。 */
@Data
@TableName("chat_message")
public class ChatMessage {

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_ERROR = "error";

    @TableId(value = "message_id", type = IdType.AUTO)
    private Long messageId;
    private Long sessionId;
    private String role;
    private String content;
    /** JSON 数组：[{noteId, title, heading, score}]，仅用于展示。 */
    private String sources;
    private String status;
    private LocalDateTime createdAt;
}
