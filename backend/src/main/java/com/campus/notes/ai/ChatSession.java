package com.campus.notes.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** AI 问答会话：归属一个用户，保存标题（首个问题）与检索条数，消息在 {@link ChatMessage}。 */
@Data
@TableName("chat_session")
public class ChatSession {

    @TableId(value = "session_id", type = IdType.AUTO)
    private Long sessionId;
    private Long userId;
    private String title;
    private Integer topK;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
