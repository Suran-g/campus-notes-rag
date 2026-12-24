-- 文件作用：创建 AI 问答的历史会话表 chat_session 与消息表 chat_message，使对话在切换页面或重新登录后仍可查看和继续。
-- 所属层次：数据库迁移脚本（Flyway V8）
-- 代码逻辑：
-- 1. chat_session 一行代表一次会话，归属 user；title 取首个问题前 50 字，top_k 记录该会话使用的检索条数。
-- 2. chat_message 保存会话内每条提问与回答；role 为 user / assistant，status 为 done / error（error 表示该次回答失败、可重试）。
-- 3. sources 以 JSON 保存回答引用的笔记来源（note_id / title / heading / score），只用于展示，不参与检索。
-- 4. idx_chat_session_user_updated 支持按用户列出会话并按最近活动排序；idx_chat_message_session 按会话顺序读取消息。
-- 5. 删除会话时由应用层在同一事务内删除其消息（ON DELETE CASCADE 作为兜底）。
CREATE TABLE `chat_session` (
  `session_id`  BIGINT       NOT NULL AUTO_INCREMENT,
  `user_id`     BIGINT       NOT NULL,
  `title`       VARCHAR(50)  NOT NULL,
  `top_k`       INT          NOT NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`session_id`),
  KEY `idx_chat_session_user_updated` (`user_id`, `updated_at` DESC, `session_id` DESC),
  CONSTRAINT `fk_chat_session_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `chat_message` (
  `message_id`  BIGINT       NOT NULL AUTO_INCREMENT,
  `session_id`  BIGINT       NOT NULL,
  `role`        VARCHAR(16)  NOT NULL,
  `content`     MEDIUMTEXT   NOT NULL,
  `sources`     JSON         NULL,
  `status`      VARCHAR(16)  NOT NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`message_id`),
  KEY `idx_chat_message_session` (`session_id`, `message_id`),
  CONSTRAINT `fk_chat_message_session` FOREIGN KEY (`session_id`) REFERENCES `chat_session` (`session_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
