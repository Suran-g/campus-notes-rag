-- 文件作用：创建 AI 用量计数表 ai_usage，按「用户 + 日期」记录每日调用次数，用于每日配额限制。
-- 所属层次：数据库迁移脚本（Flyway V9；V8 预留给 PR #52 的会话表，Flyway 允许跳号）
-- 代码逻辑：
-- 1. 每行一个 (user_id, usage_date) 组合，request_count 累加当日调用次数，UNIQUE KEY 防止并发下出现重复行。
-- 2. user_id = 0 是保留的特殊行，表示全站 GLOBAL 计数器（真实用户主键从 1 开始），用于全站每日总配额。
-- 3. 计数表存放在共享数据库中，跨应用重启（及单库部署的多实例）保持有效；Service 侧定期清理 7 天前的旧行。
CREATE TABLE `ai_usage` (
  `user_id`       BIGINT   NOT NULL COMMENT '用户 ID；0 表示全站 GLOBAL 计数行',
  `usage_date`    DATE     NOT NULL COMMENT '统计日期（按天归档）',
  `request_count` INT      NOT NULL DEFAULT 0 COMMENT '当日 AI 问答调用次数',
  PRIMARY KEY (`user_id`, `usage_date`),
  UNIQUE KEY `uk_ai_usage_user_date` (`user_id`, `usage_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 每日用量计数（用户 + 全站）';
