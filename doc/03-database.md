# 03 数据库设计与规范

后端持久层是 MySQL 8 + MyBatis-Plus，表结构由 Flyway 管理，迁移脚本在 `backend/src/main/resources/db/migration/`。本文写清 11 张表的结构、索引为什么这么建、删除和并发怎么处理，以及改表要守什么规矩。

## 1. 实例与连接

| 项 | 本地开发 | 测试 | 生产（deploy） |
|---|---|---|---|
| 主机 | `localhost:3306` | `localhost:3306`（CI 为 service 容器） | `mysql:3306`，仅 Docker 内网可达 |
| 库名 | `campus_notes` | `campus_notes_test` | `campus_notes` |
| 账号 | `campus` / `campus123456`（可被 `MYSQL_PASSWORD` 覆盖） | 同左 | `campus`，密码来自 `deploy/.env` |
| 字符集 | `utf8mb4` / `utf8mb4_0900_ai_ci` | 同左 | 同左，服务端参数显式指定 |
| 时区 | 连接串 `serverTimezone=Asia/Shanghai` | 同左 | 容器 `TZ=Asia/Shanghai` |
| 迁移 | 启动时 Flyway 自动执行 | 启动时 Flyway 自动执行 | 启动时 Flyway 自动执行 |

连接串（`application.yml` 默认值）：

```text
jdbc:mysql://localhost:3306/campus_notes?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
```

生产由 `SPRING_DATASOURCE_URL` 覆盖成 `jdbc:mysql://mysql:3306/campus_notes?...`，见 `deploy/docker-compose.yml`。

注意：MySQL 的 `campus` 账号只有业务库权限；`root` 只用于建库、备份等管理操作，不写进应用配置。

## 2. ER 关系

```text
                         ┌──────────┐
                         │  user    │
                         └────┬─────┘
              ┌───────────────┼───────────────┬──────────────┐
              │               │               │              │
        ┌─────▼─────┐   ┌─────▼─────┐   ┌─────▼─────┐  ┌─────▼──────┐
        │  folder   │   │   note    │   │   tag     │  │ file_asset │
        │ (自引用)   │◄──│           │   │           │  └────────────┘
        └───────────┘   └─────┬─────┘   └─────┬─────┘
                              │               │
                    ┌─────────┼───────────────┘
                    │         │
              ┌─────▼─────┐   │   ┌─────────────┐
              │ note_tag  │───┘   │  note_link  │（source → target 自引用）
              └───────────┘       └─────────────┘
                    │
              ┌─────▼──────┐
              │ note_chunk │
              └────────────┘
```

关系说明：
- 另有全局单例表 `ai_setting`（不与 `user` 建外键，`updated_by` 仅作审计），保存管理员在线覆盖的 AI 配置，见 4.9。

- 一个用户有多个文件夹、标签、笔记、资料、分块、链接。
- `folder.parent_id` 自引用构成树，最深 5 层（应用层限制）。
- `note` 属于一个用户，可选属于一个文件夹；与 `tag` 通过 `note_tag` 多对多。
- `note_link` 是笔记之间的有向边（源 → 目标），由 `[[标题]]` 解析产生，同一对笔记只存一条。
- `note_chunk` 是笔记切块后的向量分片，一篇笔记 0–200 块。
- 所有外键都是 `RESTRICT`（MySQL 默认），没有级联删除。

## 3. 表总览

| 表 | 用途 | 主键 | 主要索引 | 迁移 |
|---|---|---|---|---|
| `user` | 账号、密码哈希、角色 | `user_id` | `uk_user_username(username)` | V1 |
| `folder` | 文件夹树 | `folder_id` | `uk_folder_user_parent_name(user_id,parent_key,name)`、`idx_folder_user_parent` | V2 |
| `tag` | 用户标签 | `tag_id` | `uk_tag_user_name(user_id,name)` | V2 |
| `note` | 笔记正文、版本、索引状态、软删标记 | `note_id` | `idx_note_user_deleted_updated`、`idx_note_user_folder` | V2 |
| `note_tag` | 笔记-标签关联 | `(note_id,tag_id)` | `idx_note_tag_tag(tag_id)` | V2 |
| `note_link` | 双链有向边 | `link_id` | `uk_note_link_source_target`、`idx_note_link_user`、`idx_note_link_target` | V3 |
| `note_chunk` | 切块与向量 | `chunk_id` | `uk_note_chunk_note_index(note_id,chunk_index)`、`idx_note_chunk_user`、`idx_note_chunk_note` | V4 |
| `file_asset` | 资料元数据（文件本体在磁盘） | `file_id` | `uk_file_asset_stored_name`、`idx_file_asset_user_created`、`idx_file_asset_user_sort` | V5、V6 |
| `ai_setting` | 在线 AI 全局配置覆盖（单行） | `setting_id` | PK / CHECK 单行 | V7 |
| `chat_session` | AI 问答会话（标题、检索条数） | `session_id` | `idx_chat_session_user_updated` | V8 |
| `chat_message` | 会话内的提问与回答（含来源 JSON） | `message_id` | `idx_chat_message_session` | V8 |

## 4. 表结构明细

### 4.1 user

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `user_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `username` | VARCHAR(50) | 否 | — | 登录名，全局唯一 |
| `password_hash` | VARCHAR(255) | 否 | — | BCrypt 摘要，不存明文 |
| `role` | VARCHAR(20) | 否 | `STUDENT` | 角色名，对应 `Role` 枚举（`STUDENT`/`ADMIN`） |
| `created_at` | DATETIME | 否 | `CURRENT_TIMESTAMP` | 创建时间 |
| `updated_at` | DATETIME | 否 | `CURRENT_TIMESTAMP ON UPDATE` | 更新时间 |

唯一索引 `uk_user_username(username)` 是注册查重和并发兜底的依据：应用先查重，并发插入时靠这个索引报 `DuplicateKeyException` 再转成 409。表使用 `utf8mb4_0900_ai_ci` 排序规则，比较不区分大小写，所以 `Alice` 和 `alice` 会被当成同一个用户名，注册、登录都是这个语义。

### 4.2 folder

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `folder_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户 |
| `parent_id` | BIGINT | 是 | NULL | 父文件夹，NULL 表示根目录 |
| `parent_key` | BIGINT 生成列 | 否 | 表达式 | `IFNULL(parent_id, 0)`，仅用于唯一索引 |
| `name` | VARCHAR(50) | 否 | — | 文件夹名 |
| `created_at` / `updated_at` | DATETIME | 否 | 同上 | 审计字段 |

索引：

- `uk_folder_user_parent_name(user_id, parent_key, name)`：同一用户、同一父目录下不允许重名。
- `idx_folder_user_parent(user_id, parent_id)`：按用户查目录树、校验父目录归属。

`parent_key` 是 MySQL 存储生成列，用来绕开“唯一索引里 NULL 不参与去重”的问题。如果直接用 `(user_id, parent_id, name)`，根目录（`parent_id IS NULL`）可以无限重名；换成 `IFNULL(parent_id, 0)` 后根目录也参与唯一约束。新增文件夹的判重查询用 `IS NULL` 匹配根目录，和这个索引配合。

### 4.3 tag

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `tag_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户 |
| `name` | VARCHAR(50) | 否 | — | 标签名 |
| `created_at` / `updated_at` | DATETIME | 否 | 同上 | 审计字段 |

`uk_tag_user_name(user_id, name)`：同一用户标签不重名，不同用户可以用同名标签。

### 4.4 note

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `note_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户 |
| `folder_id` | BIGINT | 是 | NULL | 所属文件夹，可为空 |
| `title` | VARCHAR(200) | 否 | — | 标题 |
| `content_md` | LONGTEXT | 是 | NULL | Markdown 正文 |
| `content_version` | INT | 否 | 1 | 乐观锁版本号，每次写 +1 |
| `index_status` | VARCHAR(20) | 否 | `PENDING` | `PENDING`/`PROCESSING`/`INDEXED`/`FAILED` |
| `is_deleted` | TINYINT | 否 | 0 | 软删除标记，1 表示已删除 |
| `created_at` / `updated_at` | DATETIME | 否 | 同上 | 审计字段 |

索引：

- `idx_note_user_deleted_updated(user_id, is_deleted, updated_at)`：列表查询固定按“用户 + 未删除 + 更新时间倒序”，这个联合索引覆盖过滤和排序。
- `idx_note_user_folder(user_id, folder_id)`：按文件夹筛选。
- 外键 `user_id`、`folder_id`。

注意：

- `index_status` 不是数据库枚举，是字符串状态机；只有 `INDEXED` 的笔记会进入语义检索。
- 索引状态更新时用 `setSql("updated_at = updated_at")` 避免把 `updated_at` 顶掉，列表排序才不会因为后台建索引而乱跳。
- 软删除只是置 `is_deleted=1`，行一直保留；所有查询必须带 `is_deleted = 0`。

### 4.5 note_tag

| 列 | 类型 | 空 | 说明 |
|---|---|---|---|
| `note_id` | BIGINT | 否 | 笔记 ID |
| `tag_id` | BIGINT | 否 | 标签 ID |

- 复合主键 `(note_id, tag_id)`，天然防重复。
- `idx_note_tag_tag(tag_id)`：按标签反查笔记（列表页按标签筛选）。
- 外键指向 `note`、`tag`，都是 RESTRICT。
- 更新笔记标签时是“先删后插”，在笔记事务内完成。

### 4.6 note_link

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `link_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户（冗余，便于隔离和查询） |
| `source_note_id` | BIGINT | 否 | — | 源笔记（写 `[[...]]` 的一侧） |
| `target_note_id` | BIGINT | 否 | — | 目标笔记 |
| `created_at` | DATETIME | 否 | `CURRENT_TIMESTAMP` | 创建时间 |

索引：

- `uk_note_link_source_target(source_note_id, target_note_id)`：同一源笔记对同一目标只存一条；前缀也能支持“查某篇笔记的出链”。
- `idx_note_link_user(user_id)`：按用户过滤。
- `idx_note_link_target(target_note_id)`：查反链“谁引用了我”。
- 外键同时约束源和目标。

数据特点：

- 每次保存笔记会先删该笔记的全部出链，再按正文重建。
- 笔记软删除时不会删除相关链接行，读取时通过“两端都未删除”过滤掉，属于已知行为。
- 目标笔记改名后旧链接不会自动更新，直到源笔记再次保存。

### 4.7 note_chunk

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `chunk_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户（冗余，检索时直接按用户过滤） |
| `note_id` | BIGINT | 否 | — | 所属笔记 |
| `chunk_index` | INT | 否 | — | 块在笔记中的序号，从 0 开始 |
| `heading` | TEXT | 是 | NULL | 标题路径，如 `第二章 > 2.1 线性表` |
| `content` | LONGTEXT | 否 | — | 块文本 |
| `embedding` | LONGTEXT | 否 | — | float 数组的 JSON 文本，长度固定为维度数 |
| `embedding_model` | VARCHAR(100) | 否 | — | 生成向量的模型名 |
| `embedding_dim` | INT | 否 | — | 向量维度 |
| `created_at` / `updated_at` | DATETIME | 否 | 同上 | 审计字段 |

索引：

- `uk_note_chunk_note_index(note_id, chunk_index)`：重建时“先删后插”，保证不会残留重复块。
- `idx_note_chunk_user(user_id)`：检索按用户读取全部分块。
- `idx_note_chunk_note(note_id)`：按笔记清理。
- 外键指向 `note`、`user`。

存储估算：维度 2560 的 float 数组序列化成 JSON 大约 30–50KB/块，一篇 200 块的笔记约 6–10MB，量级可接受，但导出和备份会变大，规划磁盘时算进去。

### 4.8 file_asset

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `file_id` | BIGINT AUTO_INCREMENT | 否 | — | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户 |
| `original_name` | VARCHAR(255) | 否 | — | 用户原始文件名，下载时回传 |
| `stored_name` | VARCHAR(100) | 否 | — | 磁盘文件名 `<UUID>.<ext>` |
| `content_type` | VARCHAR(255) | 否 | — | 上传时客户端声明的 MIME |
| `size_bytes` | BIGINT | 否 | — | 文件大小（字节） |
| `sort_order` | INT | 否 | `0` | 升序展示，值越小越靠前；V6 新增 |
| `created_at` | DATETIME | 否 | `CURRENT_TIMESTAMP` | 上传时间 |

索引：

- `uk_file_asset_stored_name(stored_name)`：磁盘文件名唯一。
- `idx_file_asset_user_created(user_id, created_at)`：历史索引，保留兼容。
- `idx_file_asset_user_sort(user_id, sort_order, file_id)`：列表按用户自定义顺序读取（V6）。
- 外键指向 `user`。

文件本体在磁盘 `uploads/<userId>/<stored_name>`，表里只有元数据；删除时先在事务内删记录，提交后再物理删除文件（失败只告警、重试幂等）。

排序约定：列表按 `sort_order ASC, file_id DESC`。V6 回填按 `created_at DESC, file_id DESC` 生成 0 起始序号，升级前后顺序不变；新上传取当前最小值减一，显示在最前面；重排把提交顺序写成 0..n-1；删除不重排、允许空洞。

### 4.9 ai_setting

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `setting_id` | TINYINT | 否 | — | 主键，固定为 1；CHECK 约束保证单行 |
| `provider` | VARCHAR(32) | 否 | — | `deepseek` / `glm` |
| `base_url` | VARCHAR(500) | 否 | — | OpenAI 兼容服务地址；在线配置仅允许公网 HTTPS |
| `model` | VARCHAR(100) | 否 | — | 模型名 |
| `api_key_ciphertext` | TEXT | 是 | NULL | `v1:<base64(iv+ciphertext+tag)>`，AES-256-GCM；NULL 表示不覆盖 Key |
| `api_key_updated_at` | DATETIME | 是 | NULL | 在线 Key 最近更新时间 |
| `updated_by` | BIGINT | 是 | NULL | 最后修改者 user_id（仅审计，不建外键） |
| `updated_at` | DATETIME | 否 | CURRENT_TIMESTAMP | 最后修改时间 |

- 该表没有外键；`setting_id` 的 `chk_ai_setting_singleton` 确保只有一行。删除该行即恢复环境变量配置。
- 明文 Key 不入库、不写日志、不出现在任何接口响应中；加密密钥为 `AI_SETTINGS_ENCRYPTION_KEY`，未配置时回退 `JWT_SECRET`。

### 4.10 chat_session

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `session_id` | BIGINT | 否 | AUTO_INCREMENT | 主键 |
| `user_id` | BIGINT | 否 | — | 归属用户，外键 `user(user_id)` |
| `title` | VARCHAR(50) | 否 | — | 首个问题的前 50 字（空白折叠） |
| `top_k` | INT | 否 | — | 该会话使用的检索条数，重新打开时回填 |
| `created_at` / `updated_at` | DATETIME | 否 | CURRENT_TIMESTAMP | `updated_at` 每轮问答后由应用更新，列表按它倒序 |

- `idx_chat_session_user_updated(user_id, updated_at DESC, session_id DESC)`：按用户列出会话并按最近活动排序。
- 每用户最多 50 个会话，超出在新建时拒绝（400），不会自动删除旧会话。

### 4.11 chat_message

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `message_id` | BIGINT | 否 | AUTO_INCREMENT | 主键 |
| `session_id` | BIGINT | 否 | — | 所属会话，外键 `chat_session(session_id)`，`ON DELETE CASCADE` |
| `role` | VARCHAR(16) | 否 | — | `user` / `assistant` |
| `content` | MEDIUMTEXT | 否 | — | 提问原文或回答文本（失败时为错误文案，≤500 字） |
| `sources` | JSON | 是 | NULL | 回答引用的来源 `[{noteId, title, heading, score}]`，仅展示用 |
| `status` | VARCHAR(16) | 否 | — | `done` / `error`；`error` 表示该次回答失败、可重试 |
| `created_at` | DATETIME | 否 | CURRENT_TIMESTAMP | 发送时间 |

- `idx_chat_message_session(session_id, message_id)`：按会话顺序读取消息。
- 每会话最多 200 条消息；重试会删除原 `status=error` 的 AI 消息再插入新的一对，而不是追加。
- 删除会话由应用在同一事务内先删消息再删会话；`sources` 里的 `noteId` 不建外键，笔记删除后来源仍可展示为历史记录。

## 5. 设计约定

### 主键

- 业务表单表主键使用 `BIGINT AUTO_INCREMENT`，MyBatis-Plus 实体标 `@TableId(type = IdType.AUTO)`。
- 例外：`note_tag` 是复合主键 `(note_id, tag_id)`，非自增；`NoteTag` 实体标 `@TableId(value = "note_id", type = IdType.INPUT)`，插入时由应用显式赋值。
- 没有雪花 ID、UUID 主键。原因是单库单实例、数据量小，自增主键简单、索引友好。
- 响应里统一序列化成字符串给前端，防止 JS 精度丢失；数据库和 Java 里仍是 `Long`。

### 审计字段

- 审计字段并不完全统一：`user`、`folder`、`tag`、`note`、`note_chunk` 有 `created_at` 和 `updated_at`，由数据库默认值维护；`note_link`、`file_asset` 只有 `created_at`；`note_tag` 没有时间字段。`file_asset.created_at` 由 `FileStorageService` 显式写入。
- 没有 `created_by`、`updated_by`：所有数据都按 `user_id` 隔离，操作人就是归属用户。
- `updated_at` 在索引状态变化时特意不更新（见 4.4）。

### 逻辑删除

- 只有 `note.is_deleted`，类型 `TINYINT`，0/1。
- 不是 MyBatis-Plus `@TableLogic`，是代码里手动加 `eq(Note::getIsDeleted, false)`。
- 新增查询、统计、关联查询时必须自己过滤，否则会把已删除笔记算进去。
- 其他表（folder、tag、note_tag、note_link、note_chunk、file_asset）都是物理删除。

### 乐观锁与并发

- 版本字段 `note.content_version`，应用层实现：更新/删除 SQL 带 `content_version = 请求版本`，成功后版本 +1；影响行数 0 视为冲突。
- 索引任务也用 `content_version` 做条件，保证旧任务不会覆盖新版本的索引结果。
- 没有使用数据库行锁或 `SELECT ... FOR UPDATE`；冲突时直接返回 409，由前端刷新重试。

### 外键

- 所有关联都建了外键，保证引用完整性。
- 没有 `ON DELETE CASCADE`：删除父行前必须由应用先处理子行（例如删笔记先清 `note_tag`、`note_chunk`）。
- 软删除的笔记行还在，所以其他笔记指向它的 `note_link` 不会触发外键错误。

### 唯一约束与并发

- 用户名、同父目录文件夹名、同用户标签名、同一对笔记链接、笔记分块序号都有唯一索引。
- 应用层先查重给友好提示，唯一索引负责兜住并发；捕获 `DuplicateKeyException` 转成 409。
- 唯一索引失败不要吞掉，必须映射成业务错误码。

### 类型与字符集

- 字符串统一 `utf8mb4`，支持 emoji 和生僻字；不要新建 `utf8`/`latin1` 的表。
- 时间用 `DATETIME`（不带时区），前后端统一按 `Asia/Shanghai` 解释。
- 正文和向量用 `LONGTEXT`；短文本按业务上限设 `VARCHAR`，不要一律 `TEXT`。
- 金额类字段目前没有；将来加 `DECIMAL`，不要用 `DOUBLE`。

## 6. 迁移规范（Flyway）

### 现状

- 位置：`backend/src/main/resources/db/migration/`
- 已执行：`V1__create_user.sql`、`V2__create_note_folder_tag.sql`、`V3__create_note_link.sql`、`V4__create_note_chunk.sql`、`V5__create_file_asset.sql`、`V6__add_file_asset_sort_order.sql`、`V7__create_ai_setting.sql`
- Flyway 在应用启动时自动执行，记录在 `flyway_schema_history` 表，校验和（checksum）会存下来。

### 必须遵守

1. **已执行过的脚本不能改**，改一个空格都会导致 checksum 校验失败、应用起不来。
2. 新变更新建脚本，命名 `V<下一个序号>__<小写下划线描述>.sql`，例如 `V8__add_note_pin.sql`。序号不能跳号也不能重复。
3. 一个脚本只做一件事（建表、加列、加索引分开），方便定位和回滚判断。
4. 脚本必须是幂等的思路：Flyway 保证只执行一次，但人工在测试库重放时要能看懂依赖顺序。
5. 每次迁移都要在本地和测试库先跑，再进生产；生产执行前备份数据库。
6. 生产禁止直接执行 DDL 绕过 Flyway，否则 `flyway_schema_history` 和实际结构不一致，下次启动会失败。
7. 大表加索引/改列要评估锁表时间，放到低峰期执行，必要时拆成“先加可空列 → 回填 → 加约束”多步。
8. 破坏性变更（删列、改名、改类型）不能一步到位，用 expand-contract：
   - 第一步：新增新列/新表，双写或回填；
   - 第二步：代码切到新结构并观察；
   - 第三步：确认无回滚需求后，再删除旧列。
9. 迁移脚本里不要写业务数据清理逻辑（删用户、删笔记），数据修复单独评审、单独执行。
10. Flyway 没有自动 down 脚本；回滚靠备份恢复或写反向迁移，不要假设能自动回退。

### 本地重建

测试环境可以随时推倒重来，生产不行：

```sql
DROP DATABASE IF EXISTS campus_notes;
CREATE DATABASE campus_notes CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
-- 重启后端，Flyway 会按 V1–V8 重建所有表
```

开发库被清空后，账号也要重建（`campus` 用户），否则后端连不上。

### 测试库

集成测试用 `campus_notes_test`，首次需要手动建库并授权：

```sql
CREATE DATABASE IF NOT EXISTS campus_notes_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
GRANT ALL PRIVILEGES ON campus_notes_test.* TO 'campus'@'%';
-- 账号宿主是 localhost 时改用 'campus'@'localhost'
FLUSH PRIVILEGES;
```

测试类上的 `@Transactional` 回滚的是数据，不回收 DDL；测试库结构和开发库保持一致即可，不用手动维护。

## 7. 常用排查 SQL

```sql
-- 最近注册的用户
SELECT user_id, username, role, created_at
FROM `user` ORDER BY user_id DESC LIMIT 20;

-- 每个用户的未删除笔记数
SELECT user_id, COUNT(*) AS notes
FROM note WHERE is_deleted = 0 GROUP BY user_id;

-- 索引状态分布（排查“检索没结果”）
SELECT index_status, COUNT(*) AS cnt
FROM note WHERE is_deleted = 0 GROUP BY index_status;

-- 某篇笔记的向量块情况
SELECT note_id, COUNT(*) AS chunks, MIN(embedding_dim) AS min_dim, MAX(embedding_dim) AS max_dim
FROM note_chunk WHERE note_id = 12 GROUP BY note_id;

-- 向量维度不是 2560 的脏数据
SELECT chunk_id, note_id, embedding_dim
FROM note_chunk WHERE embedding_dim <> 2560 LIMIT 50;

-- 悬挂链接（端点笔记被物理删除，正常不会出现）
SELECT l.link_id, l.source_note_id, l.target_note_id
FROM note_link l
LEFT JOIN note s ON s.note_id = l.source_note_id
LEFT JOIN note t ON t.note_id = l.target_note_id
WHERE s.note_id IS NULL OR t.note_id IS NULL;

-- 指向已软删除笔记的链接（预期内，读取时会过滤）
SELECT COUNT(*) FROM note_link l
JOIN note n ON n.note_id = l.target_note_id
WHERE n.is_deleted = 1;

-- 用户文件用量（排查配额）
SELECT user_id, COUNT(*) AS files, SUM(size_bytes) AS total_bytes
FROM file_asset GROUP BY user_id;

-- 迁移历史
SELECT installed_rank, version, description, success, installed_on
FROM flyway_schema_history ORDER BY installed_rank;

-- 各表数据量/占用空间
SELECT table_name, table_rows,
       ROUND(data_length / 1024 / 1024, 2) AS data_mb,
       ROUND(index_length / 1024 / 1024, 2) AS index_mb
FROM information_schema.tables
WHERE table_schema = 'campus_notes'
ORDER BY data_length DESC;
```

注意：`SELECT *` 查 `note` 会把 `content_md` 大字段带出来，排查列表问题时要选具体列。

## 8. 备份与恢复

- 生产备份命令（mysqldump + uploads 卷）见 [../deploy/README.md](../deploy/README.md) 第 7 节。
- 本地开发直接用 mysqldump 或复制数据目录都可以，前提是先停写。
- 恢复前先停后端，避免迁移和写入冲突；恢复后启动后端，Flyway 会校验版本是否匹配。
- 升级前必须同时备份数据库和 `uploads` 卷，两者要配套恢复，否则会出现“有记录没文件”或“有文件没记录”。
