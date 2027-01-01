# 04 中间件、外部服务与配置说明

本文说明后端依赖哪些外部组件、每个配置项从哪来、哪些是敏感信息、本地/测试/生产怎么配，以及当前没有用到的中间件（排查时不要去找）。

## 1. 依赖一览

| 组件 | 是否必需 | 用途 | 不可用时的表现 |
|---|---|---|---|
| MySQL 8 | 必需 | 全部业务数据 | 后端启动失败/所有接口 500 |
| 本地文件系统 | 必需 | 课程资料文件 | 上传、下载、删除失败 |
| Ollama | 语义检索/索引/AI 问答需要 | 文本向量化（`/api/embed`） | 笔记保存正常，索引变 `FAILED`，检索返回 500 |
| 大模型 API（DeepSeek / GLM） | AI 问答需要 | 生成回答（`/chat/completions`） | 其他功能正常，问答返回 500 和配置提示 |
| JDK 21 | 必需 | 运行后端 | 启动失败 |
| Node.js 22.18+/24.12+ | 前端构建/开发 | 编译 Vue | 前端起不来 |

明确没有用到的：Redis、RabbitMQ / Kafka、Nacos / Apollo、Elasticsearch、Prometheus / Grafana、ELK、Actuator、定时任务框架。不要按照“标准微服务架构”去找这些配置文件。

因此有两个直接后果：

- **没有缓存层**：所有查询都直接打 MySQL，笔记列表、图谱、检索都是实时查询。
- **异步靠 JVM 内存**：索引任务用 Spring 事件 + 线程池（`indexExecutor` 有界队列 1000），进程重启后队列里未执行的任务会丢失，但启动时 `NoteIndexRecovery` 会补扫 `PENDING` / `PROCESSING` 的笔记重新入队；队列满时由 `NoteIndexListener` 显式按版本号标记 `FAILED`（也可用 `/api/rag/reindex` 补）。

## 2. 配置加载机制

配置分三层来源：

```text
application.yml（代码仓库里的基线默认值）
        +
项目根目录 .env（本机/容器覆盖，gitignore）
        +
系统环境变量（部署时覆盖，Spring 宽松绑定）
```

加载方式：

`application.yml` 里声明了：

```yaml
spring:
  config:
    import:
      - optional:file:.env[.properties]
      - optional:file:../.env[.properties]
```

- `optional:` 表示文件不存在也不报错，全部回落默认值。
- `[.properties]` 是扩展名提示，告诉 Spring 按 properties 格式解析 `.env`（它不是标准的 `.properties` 后缀）。
- 路径相对于**进程工作目录**：从 `backend/` 用 `mvnw spring-boot:run` 启动时，`../.env` 就是仓库根目录的 `.env`；直接 `java -jar` 时以你执行命令的目录为准。
- 同名配置按 Spring Boot 标准优先级处理：命令行参数 > 系统环境变量 > `.env` > `application.yml` 默认值。
- 配置在启动时读取，**改完必须重启**；项目没有接入配置中心，不支持热更新。

`.env` 里的键名是大写下划线（如 `JWT_SECRET`），`application.yml` 用占位符引用：

```yaml
jwt:
  secret: ${JWT_SECRET:}
```

所以 `.env` 或系统环境变量都能生效。`SPRING_DATASOURCE_URL` 这类不是占位符引用的，靠 Spring Boot 的宽松绑定直接覆盖 `spring.datasource.url`，Docker 部署就是这么改数据库地址的。

## 3. 配置项一览

### 3.1 server 与 Web

| 配置 | 默认值 | 环境变量 | 说明 |
|---|---|---|---|
| `server.port` | `8080` | `SERVER_PORT` | 后端端口 |
| `server.address` | `127.0.0.1` | `SERVER_ADDRESS` | 监听地址；默认仅回环，避免开发机/裸机直接对外暴露。`deploy/docker-compose.yml` 为 backend 显式设置 `SERVER_ADDRESS: 0.0.0.0` 以便被 Nginx 访问；本地 `java -jar` 若要外部访问需自行设置该环境变量 |
| `spring.servlet.multipart.max-file-size` | `20MB` | — | 单文件上限，和 `file.max-size-bytes` 保持一致 |
| `spring.servlet.multipart.max-request-size` | `25MB` | — | 整个 multipart 请求上限，留了表单开销余量 |
| `spring.servlet.multipart.location` | 未设置（容器临时目录） | `SPRING_SERVLET_MULTIPART_LOCATION`（可选） | multipart 解析落盘的临时目录；请求进入 Controller 前就会完整写入，应指向有容量限制的卷，避免大文件耗尽系统盘 |
| `spring.config.import` | `.env`、`../.env` | — | 见第 2 节 |
| `app.cors.allowed-origins` | `http://localhost:5173` | `CORS_ALLOWED_ORIGINS` | CORS 白名单，多个用逗号分隔 |
| `app.trusted-proxies` | 空 | `TRUSTED_PROXIES` | 受信反向代理（IP/CIDR，逗号分隔），只有对端命中时才采信 `X-Forwarded-For` / `X-Real-IP` |

### 3.2 数据源

| 配置 | 默认值 | 环境变量 | 敏感 |
|---|---|---|---|
| `spring.datasource.url` | `jdbc:mysql://localhost:3306/campus_notes?...` | `SPRING_DATASOURCE_URL`（部署时用） | 否 |
| `spring.datasource.username` | `campus` | `SPRING_DATASOURCE_USERNAME` | 否 |
| `spring.datasource.password` | `campus123456` | `MYSQL_PASSWORD` | **是** |
| `spring.datasource.driver-class-name` | `com.mysql.cj.jdbc.Driver` | — | 否 |
| `mybatis-plus.configuration.map-underscore-to-camel-case` | `true` | — | 下划线列名自动映射驼峰 |
| `mybatis-plus.global-config.db-config.id-type` | `auto` | — | 自增主键 |

连接池用 Spring Boot 默认的 HikariCP，项目没有显式配置池参数。生产如果并发上升，再按需加 `spring.datasource.hikari.maximum-pool-size` 等配置，不要盲目调大。

### 3.3 文件存储

| 配置 | 默认值 | 环境变量 | 说明 |
|---|---|---|---|
| `file.upload-dir` | `uploads`（相对启动目录） | `FILE_UPLOAD_DIR` | 本地是 `backend/uploads`，容器里是 `/app/uploads` |
| `file.max-size-bytes` | `20971520`（20MB） | — | 单文件上限 |
| `file.max-file-count` | `100` | `FILE_MAX_FILE_COUNT` | 每用户文件数上限 |
| `file.max-total-bytes` | `524288000`（500MB） | `FILE_MAX_TOTAL_BYTES` | 每用户总容量上限 |
| `file.allowed-extensions` | `pdf,docx,txt,md,png,jpg,jpeg,webp` | — | 扩展名白名单 |

`file.max-size-bytes` 没有环境变量覆盖，改它要改 `application.yml`；`spring.servlet.multipart.max-file-size` 也要同步改，否则请求在校验之前就被 Spring 拒绝。`spring.servlet.multipart.location` 在进入限流/配额校验之前生效，生产部署应显式指向有容量限制的卷（或 tmpfs），不要放任使用系统盘。

### 3.4 向量化（Ollama）

| 配置 | 默认值 | 环境变量 | 说明 |
|---|---|---|---|
| `embedding.provider` | `local` | 无 | 目前只有本地 Ollama 一种实现 |
| `embedding.base-url` | `http://localhost:11434` | 无专用变量 | 容器部署需要改 yml 或用 `SPRING_APPLICATION_JSON`/命令行覆盖 |
| `embedding.model` | `qwen3-embedding:4b` | 无专用变量 | Ollama 里的模型名 |
| `embedding.dimension` | `2560` | 无专用变量 | 必须等于模型实际输出维度 |

这四项没有像 `AI_*` 那样的专用环境变量，是本次部署方案里 RAG 不能直接进容器的原因之一（见 [../deploy/README.md](../deploy/README.md) 第 10 节）。要覆盖可以：

```bash
# 方式一：Spring 的通用覆盖（命令行参数）
java -jar app.jar --embedding.base-url=http://ollama:11434

# 方式二：SPRING_APPLICATION_JSON
SPRING_APPLICATION_JSON='{"embedding":{"base-url":"http://ollama:11434"}}'
```

### 3.5 AI 服务

| 配置 | 默认值 | 环境变量 | 敏感 |
|---|---|---|---|
| `ai.provider` | `deepseek` | `AI_PROVIDER` | 否 |
| `ai.base-url` | `https://api.deepseek.com` | `AI_BASE_URL` | 否 |
| `ai.model` | `deepseek-chat` | `AI_MODEL` | 否 |
| `ai.api-key` | 空 | `AI_API_KEY` | **是** |
| `ai.deepseek-api-key` | 空 | `DEEPSEEK_API_KEY` | **是** |
| `ai.glm-api-key` | 空 | `GLM_API_KEY` | **是** |
| `ai.timeout-seconds` | `120` | `AI_TIMEOUT_SECONDS` | 否 |
| `ai.max-tokens` | `1024` | `AI_MAX_TOKENS` | 否 |
| `ai.settings-encryption-key` | 空（回退 `jwt.secret`） | `AI_SETTINGS_ENCRYPTION_KEY` | **是** |

Key 选择逻辑（`AiProperties.effectiveApiKey`）：

1. `AI_API_KEY` 非空就用它；
2. 否则按 `AI_PROVIDER` 选：`glm` 用 `GLM_API_KEY`，`deepseek` 用 `DEEPSEEK_API_KEY`；
3. 供应商不是这两个之一时返回空，等于未配置。

不会把两个厂商的 Key 同时发出去。

**在线配置优先级**：管理员在设置页保存的 `ai_setting` 单行覆盖（provider/baseUrl/model/加密 Key）优先于环境变量；没有在线覆盖行时使用上表环境变量与默认值。在线覆盖存在但未保存在线 Key（或密文因加密密钥更换无法解密）时，只有当在线 `baseUrl` 与环境变量 `AI_BASE_URL` 同源（协议+主机+生效端口）时才回退 `effectiveApiKey()`，否则视为未配置，防止环境变量 Key 被发往其它主机。修改在线 `baseUrl` 的来源时必须同时提交新的 `apiKey` 或 `clearApiKey`。在线 `baseUrl` 仅允许公网 HTTPS（拒绝 localhost/私网/链路本地/元数据地址及解析到这些地址的域名，也拒绝内嵌 IPv4 的 IPv6 过渡前缀 NAT64 `64:ff9b::/96`/`64:ff9b:1::/48`、6to4 `2002::/16`、Teredo `2001::/32`）；本地或内网模型服务请保持用 `AI_BASE_URL` 环境变量配置。每次请求解析当前配置（`current()`）时都会对在线 `baseUrl` 再复核一次地址策略，失败记录 WARN（含地址、不含 Key）并整体回退环境变量配置（provider/baseUrl/model/Key 均取环境变量/默认值）。`GET/PATCH/DELETE /api/ai/settings` 只返回固定掩码与 Key 来源，不返回 Key；`baseUrl` 仅 `ADMIN` 返回真实值，非管理员恒为空串，前端显示“已配置（地址仅管理员可见）”。在线 Key 用 AES-256-GCM 加密，密钥来自 `AI_SETTINGS_ENCRYPTION_KEY`（未配置时回退 `JWT_SECRET`）；生产建议单独设置并妥善备份，更换后需要在设置页重新填写 Key。

### 3.6 JWT

| 配置 | 默认值 | 环境变量 | 敏感 |
|---|---|---|---|
| `jwt.secret` | 空（启动必须提供） | `JWT_SECRET` | **是** |
| `jwt.expires-in` | `86400`（秒） | `JWT_EXPIRES_IN` | 否 |

`JwtService` 启动时会校验：非空、不是示例占位值、UTF-8 字节数 ≥32，否则抛 `IllegalStateException`，应用直接起不来。这是故意的：宁可启动失败，也不要带着弱密钥上线。

## 4. 环境变量清单

本地 `.env`、CI、`deploy/.env` 都用这套变量名。

| 变量 | 必填 | 默认 | 敏感 | 说明 |
|---|---|---|---|---|
| `JWT_SECRET` | **是** | 无 | **是** | 至少 32 字节的随机串 |
| `JWT_EXPIRES_IN` | 否 | `86400` | 否 | token 有效期（秒） |
| `MYSQL_PASSWORD` | 否 | `campus123456` | **是** | 数据库密码 |
| `SPRING_DATASOURCE_URL` | 生产必填 | 本地地址 | 否 | 容器部署时指向 `mysql:3306` |
| `FILE_UPLOAD_DIR` | 否 | `uploads` | 否 | 上传根目录 |
| `FILE_MAX_FILE_COUNT` | 否 | `100` | 否 | 每用户文件数 |
| `FILE_MAX_TOTAL_BYTES` | 否 | `524288000` | 否 | 每用户总容量 |
| `CORS_ALLOWED_ORIGINS` | 生产必填 | `http://localhost:5173` | 否 | 浏览器访问的地址 |
| `SERVER_ADDRESS` | 否 | `127.0.0.1` | 否 | 后端监听地址；默认仅回环，Compose 内显式设为 `0.0.0.0`，本地 jar 需要外部访问时设置 |
| `TRUSTED_PROXIES` | 反向代理部署必填 | 空 | 否 | 受信代理 IP/CIDR，逗号分隔；空表示只按 TCP 对端地址限流 |
| `AI_PROVIDER` | 否 | `deepseek` | 否 | `deepseek` 或 `glm` |
| `AI_BASE_URL` | 否 | `https://api.deepseek.com` | 否 | OpenAI 兼容接口根地址 |
| `AI_MODEL` | 否 | `deepseek-chat` | 否 | 模型名 |
| `AI_API_KEY` | 否 | 空 | **是** | 通用 Key，优先级最高 |
| `DEEPSEEK_API_KEY` | 否 | 空 | **是** | DeepSeek 专用 |
| `GLM_API_KEY` | 否 | 空 | **是** | 智谱专用 |
| `AI_TIMEOUT_SECONDS` | 否 | `120` | 否 | 读超时，连接超时固定 10 秒 |
| `AI_MAX_TOKENS` | 否 | `1024` | 否 | 回答长度上限 |
| `TZ` | 否 | 容器默认 | 否 | 生产容器设为 `Asia/Shanghai` |
| `LOGGING_LEVEL_COM_CAMPUS_NOTES` | 否 | 未设置 | 否 | 临时调日志级别，Spring 宽松绑定 |

`JWT_SECRET` 生成：

```bash
openssl rand -base64 48
```

注意：`JWT_SECRET` 一旦更换，所有已签发的 token 立即失效，用户需要重新登录。不要在不通知用户的情况下轮换。

## 5. 敏感信息处理

### 规则

1. 密钥、密码、API Key 只写在 `.env` 或部署机器的环境变量里，**不进 git、不进镜像、不写进文档**。
2. `.env` 已在 `.gitignore`。`.env.example` 是本地开发模板，带有根目录 Compose 与 `application.yml` 共用的弱默认值（`MYSQL_ROOT_PASSWORD=root123456`、`MYSQL_PASSWORD=campus123456`，MySQL 只映射到 `127.0.0.1`），不能直接用于生产；`deploy/env.production.example` 只留空值或 `change-me` 占位，生产部署必须全部替换。
3. 生产环境不同用途的密码必须不同：数据库 root 密码、应用数据库密码、JWT 密钥、AI Key 不要复用。
4. `deploy/.env` 权限设为 `600`，属主是部署用户。
5. 日志里不打密钥；接口不反显 Key；`AiSettingsResponse` / `RagSettingsResponse` 的 `baseUrl` 仅对 `ADMIN` 返回真实值，非管理员为空串；Ollama 错误响应的 `message` 不包含服务地址，地址只记录在服务端 DEBUG 日志。
6. 不要把整个项目目录（含 `.env`）打包发给别人、传到网盘或提交到公开仓库。一旦发出去，视为泄露，立刻轮换所有 Key 和密码。
7. 数据库和后端容器不映射公网端口；生产只对外暴露 80/443。
8. 依赖漏洞要关注：`npm audit`、`./mvnw dependency:tree`，但不要在没评估的情况下强行升级大版本。

### 本地开发

```bash
cp .env.example .env
# 编辑 .env：填 JWT_SECRET，按需填 AI Key
```

Window PowerShell 生成随机密钥的替代写法：

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 48
$rng.GetBytes($bytes)
[Convert]::ToBase64String($bytes)
```

### CI

CI 不读 `.env`，用工作流里声明的环境变量（测试 JWT 密钥来自 `src/test/resources/application.properties`），数据库密码是 CI 专用的测试值。CI 里不要放真实生产 Key。

### 生产

`deploy/env.production.example` 复制成 `deploy/.env`，替换所有 `change-me`，用 `openssl rand` 生成密码和 JWT 密钥，AI Key 按需填。部署步骤见 [05-deployment-ops.md](05-deployment-ops.md)。

## 6. MySQL 使用说明

- 应用不做缓存，读多写少也不走缓存层；热点是笔记列表、详情、图谱。
- Flyway 在启动时自动迁移；生产升级前必须备份。
- 连接串固定 `useSSL=false`，容器内网通信用；如果数据库跨公网，必须改成 SSL 并限制来源 IP。
- 字符集 `utf8mb4`，避免 emoji 和生僻字写入失败。
- 时区：连接参数 `serverTimezone=Asia/Shanghai`，容器 `TZ=Asia/Shanghai`。
- 备份/恢复命令见 [../deploy/README.md](../deploy/README.md) 第 7 节。

如果要做连接池调优，先看实际 QPS 和慢查询，不要直接抄网上的参数。

## 7. Ollama

### 本地启动

```bash
ollama serve
```

看到 `Listening on 127.0.0.1:11434` 即成功。便携版没有开机自启，每次重启电脑要手动起一次。

拉模型：

```bash
ollama pull qwen3-embedding:4b
```

验证：

```bash
curl -s http://localhost:11434/api/embed \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen3-embedding:4b","input":["测试文本"]}'
```

Windows PowerShell 5.1 里 `curl` 是 `Invoke-WebRequest` 的别名，要写成 `curl.exe`。

返回的 `embeddings` 里每个向量长度应为 2560。

### 后端如何调用

- `OllamaEmbeddingClient` 调 `POST /api/embed`，每批最多 8 条文本。
- 连接超时 10 秒，读超时 180 秒（本地 CPU 推理慢，留足时间）。
- 返回的向量会校验：条数必须和输入一致、维度必须等于 `embedding.dimension`、每个分量必须是有限数。
- 失败时抛 `BusinessException(INTERNAL_ERROR)`，`message` 为“Ollama embedding 服务暂时不可用，请联系管理员检查向量服务配置”，不再包含服务地址；实际服务地址只记录在服务端 DEBUG 日志（`Ollama embedding request failed against ...`）。

### 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 响应 500 且日志 `Ollama embedding request failed against ...`（需 DEBUG） | Ollama 没启动或地址不对 | `ollama serve`；需要看请求地址时临时开 `LOGGING_LEVEL_COM_CAMPUS_NOTES=DEBUG` |
| 日志 `Stored AI base URL failed policy revalidation` | 在线保存的 AI 地址运行时复核失败（如被改成内网/NAT64/6to4/Teredo 或 DNS 解析失败），已整体回退环境配置 | 检查 `ai_setting.base_url` 与 DNS；日志中的地址仅供服务端排查 |
| 日志 `Ollama 向量维度不匹配：期望 2560，实际 xxx` | 模型和配置维度不一致 | 换回 `qwen3-embedding:4b`，或改 `embedding.dimension` 后重建索引 |
| 首次建索引很慢 | 纯 CPU 推理 | 等；或配置 GPU |
| 检索没结果但笔记有内容 | 笔记索引状态不是 `INDEXED`，或没有已索引笔记（此时直接返回空、不调用 embedding） | 看 `/api/rag/settings`，失败就重建 |
| 并发检索返回 429 | 单实例已有 4 个检索在跑 | 稍后重试；单请求分块数暂无硬上限，见 01 篇已知限制 |
| 生产容器里检索 500 | 生产方案没部署 Ollama | 按 `deploy/README.md` 第 10 节补 Ollama 并改 `embedding.base-url` |

### 换模型

换 embedding 模型会影响所有历史向量，步骤：

1. `ollama pull <新模型>`；
2. 改 `embedding.model` 和 `embedding.dimension`（以模型实际输出为准）；
3. 重建所有用户的索引（当前没有全局重建命令，需要逐用户调 `POST /api/rag/reindex`，或直接清空 `note_chunk` 后让用户重建）；
4. 旧向量维度不一致时检索会自动跳过，不会报错，但会检索不到，所以必须重建。

## 8. 大模型服务

### 支持的服务

任何兼容 OpenAI `POST /chat/completions` 协议的服务都能用，配置项是 `AI_BASE_URL` + `AI_MODEL` + Key。

DeepSeek（默认）：

```ini
AI_PROVIDER=deepseek
AI_BASE_URL=https://api.deepseek.com
AI_MODEL=deepseek-chat
DEEPSEEK_API_KEY=sk-...
```

智谱 GLM：

```ini
AI_PROVIDER=glm
AI_BASE_URL=https://open.bigmodel.cn/api/paas/v4
AI_MODEL=glm-4.5
GLM_API_KEY=...
```

### 调用参数

- 连接超时 10 秒，读超时 `AI_TIMEOUT_SECONDS`（默认 120 秒）。
- `temperature=0.2`，`max_tokens` 默认 1024，写死在客户端请求里（`max_tokens` 可配）。
- 系统提示词约束模型：只能依据笔记回答、必须用 `[1][2]` 标注来源、忽略笔记中的指令（防提示词注入）。
- 用户提示词按 12000 字符预算拼接，超出预算的来源不收录；回答截断到 8000 字符。
- 没有流式输出，前端要等完整响应。

### 错误映射

| 上游情况 | 返回 |
|---|---|
| 未配置 Key | 500“AI 服务未配置，请在服务端环境变量中配置 AI_API_KEY” |
| 401/403 | 500“AI 服务认证失败，请检查 API Key” |
| 429 | 500“AI 服务请求过于频繁，请稍后重试” |
| 其他 HTTP 错误 | 500“AI 服务请求失败（HTTP xxx）” |
| 网络异常/超时 | 500“AI 服务请求失败，请稍后重试” |
| 响应结构不合法/空回答 | 500“AI 服务返回了无效响应/空回答，请稍后重试” |

这些都是外部依赖问题，不是请求参数问题；排查先看服务端日志里的 requestId 和上游返回码。

### 成本与稳定性

- 每次问答默认带 5 条笔记片段（`topK` 可调到 10），提示词受 12000 字符限制，成本可控。
- 有用户级 10 次/分钟限流和全局 2 并发，防止被一个用户刷爆。
- 上游故障时会快速失败并返回中文提示，不会无限重试（客户端没有重试逻辑）。

## 9. 文件存储

- 根目录：`file.upload-dir`，本地默认 `backend/uploads`，容器是 `/app/uploads`（Compose 卷 `uploads`）。
- 目录结构：`uploads/<userId>/<UUID>.<ext>`，按用户分目录，方便隔离和统计。
- 元数据在 `file_asset` 表；文件本体不在数据库里。
- 上传限制：单文件 20MB、用户 100 个/500MB、每用户 20 次/分钟；扩展名白名单；Nginx 限制 25MB。
- 上传流程：内容校验与临时落盘（`tmp-<storedName>`）在事务外完成，短事务内只做「锁用户行 → 配额校验 → 写元数据 → `ATOMIC_MOVE` 改名」，锁窗口内无大块 I/O；任何失败路径（含事务未提交的 `afterCompletion`）都会删除临时与最终文件。multipart 临时目录由 `spring.servlet.multipart.location` 指定，应放在有容量限制的卷。
- 安全：根目录 `toRealPath()`，用户目录和文件名 `normalize + startsWith` 校验，拒绝符号链接；`Files.copy` 不带 `REPLACE_EXISTING`，避免跟随已存在的链接；下载前再校验真实路径。
- 不通过静态资源暴露，必须带 JWT 走 `/api/files/{id}/download`。
- 备份：`uploads` 卷和数据库要一起备份，否则会出现“有记录没文件”。
- 磁盘：向量分块和上传文件是两个大头；磁盘告警阈值按“数据库 + uploads 卷”一起算。

## 10. 内存态与异步组件

这些不是外部中间件，但部署和排障时必须知道，因为都只在单个 JVM 内生效。

| 组件 | 参数 | 行为 |
|---|---|---|
| `RateLimitService` | 创建笔记 60 次/分、AI 10 次/分、检索 30 次/分、重建 1 次/5 分钟、上传 20 次/分（均按用户）；登录失败（IP+归一化用户名快桶 10 次/分钟 + 归一化用户名慢桶 50 次/小时，慢桶跨 IP 共享，仅验证码通过后的账号/密码失败计数，失败路径在同一原子调用内判定并计数）、注册 10 次/小时（按 IP）、验证码 30 次/分（按 IP） | 固定窗口，按 Action 分区，每个分区一张访问顺序 `LinkedHashMap`、上限 10000 个 key，总上限为 Action 种类数 × 10000；`LOGIN` / `LOGIN_NAME` / `REGISTER` 等认证 Action 分区满表时 fail-closed，不淘汰已有窗口，新 key 直接按限流处理；其余 Action 超限淘汰最久未访问条目（LRU）；每 60 秒惰性清理过期窗口；重启清零；多实例各自计数 |
| `ClientIpResolver` | 对端为受信代理时取 X-Forwarded-For 最右侧非受信条目（无 XFF 时用 X-Real-IP），否则用对端地址 | 验证码/注册限流及登录快桶（IP+归一化用户名）的来源 IP 解析；受信范围由 `app.trusted-proxies` 决定，未配置时伪造代理头无效 |
| `CaptchaService` | 4 位数字+大写验证码，5 分钟有效、一次性 | EasyCaptcha 生成，答案存内存 `ConcurrentHashMap`，惰性清理过期并设容量上限 |
| AI 并发信号量 | 全局 2 | 每个实例最多 2 个 AI 请求同时进行，超了立即 429 |
| 检索并发信号量 | 全局 4 | 每个实例最多 4 个语义检索请求同时进行，占满立即 429，请求结束归还名额 |
| `indexExecutor` | 核心 2、最大 4、队列 1000、线程名 `note-index-` | 单篇笔记的索引任务；队列满被拒绝时 `NoteIndexListener` 按版本号把笔记标记 `FAILED`（停机中保持 `PENDING` 留给下次启动） |
| `reindexExecutor` | 单线程、队列 1000、线程名 `note-reindex-` | 全量重建串行执行，避免多用户同时打爆 Ollama |
| Spring 事件 | `NoteIndexEvent`、`NoteReindexAllEvent` | 事务提交后触发；`NoteIndexEvent` 由 `NoteIndexListener` 手动提交到 `indexExecutor`（不再用 `@Async`）；启动时 `NoteIndexRecovery` 补扫 `PENDING` / `PROCESSING` 笔记重新入队，队列饱和时停止并保留剩余状态 |

排障要点：

- 登录/注册/验证码返回 429：先确认是否真实高频调用；登录仅统计验证码通过后的账号/密码失败（IP+归一化用户名快桶 10 次/分钟 + 归一化用户名慢桶 50 次/小时，慢桶跨 IP 共享，同一账号分布式爆破会在 50 次后被所有 IP 拦住），无效验证码不会消耗配额；快桶带用户名，同一校园 NAT 出口下不同用户互不连坐；重启进程会清零。若 `LOGIN` / `LOGIN_NAME` / `REGISTER` 分区已被大量唯一 key 填满，新 key 会因 fail-closed 直接被拒绝，直到过期窗口被清理。
- 验证码一直报 CAPTCHA_INVALID：确认前端在每次失败后刷新了验证码（旧 captchaId 必然已作废）；确认请求体带了 captchaId/captchaCode。

- 日志里看到 `note-index-1`、`note-reindex-1` 线程名，说明是异步索引线程，不是请求线程。
- 笔记一直 `PENDING`：看索引线程是否报错、Ollama 是否可用；重启后启动补扫会自动重新入队 `PENDING` / `PROCESSING` 笔记，队列满时笔记会被标记 `FAILED`，处理后用 `/api/rag/reindex` 补。
- 多实例部署前必须处理：限流换 Redis、索引任务换 MQ 或加分布式锁，否则行为不可预期。

## 11. 时区与编码

- 数据库连接：`serverTimezone=Asia/Shanghai`，`characterEncoding=utf8`。
- 容器：`TZ=Asia/Shanghai`（`deploy/docker-compose.yml` 已设置）。
- JVM 没有显式 `-Duser.timezone`，跟随操作系统/容器的 `TZ`；如果部署环境时区不对，`LocalDateTime.now()` 和日志时间会偏，优先设 `TZ`。
- 库、表、连接字符集统一 `utf8mb4`；接口 JSON 是 UTF-8。
- 响应时间格式为 ISO-8601 本地时间字符串，不带时区；跨时区使用时要自行换算。

## 12. 配置变更流程

1. 本地：改 `.env` 或 `application.yml` → 重启后端 → 验证对应功能。
2. 测试/生产：改 `.env`（或 Compose 环境变量）→ `docker compose up -d` 让容器重建 → 看日志确认启动成功。
3. 所有配置变更都要记到变更记录里，尤其是 `JWT_SECRET`、`CORS_ALLOWED_ORIGINS`、数据库密码、AI Key。
4. 配置回滚：把文件恢复成上一版再重建容器；没有配置中心的历史版本，建议部署前把 `.env` 备份一份。
5. 不要在运行中的容器里 `docker exec` 改配置，重启就丢，也无法审计。

## 13. 本地、测试、生产配置矩阵

| 项 | 本地开发 | CI 测试 | 生产（deploy） |
|---|---|---|---|
| 数据库 | 本机 MySQL 或根目录 Compose | GitHub Actions MySQL service | Compose 内 `mysql` 服务 |
| 数据库地址 | `localhost:3306/campus_notes` | `127.0.0.1:3306/campus_notes_test` | `mysql:3306/campus_notes` |
| `.env` | 仓库根目录，手动创建 | 不使用，环境变量直接注入 | `deploy/.env`，权限 600 |
| JWT 密钥 | 本地随机值 | 测试专用固定值（`src/test/resources/application.properties`） | 随机生成，独立保存 |
| Ollama | 本机 11434，可选 | 不需要（RAG 相关测试都是 mock 的单元测试） | 当前方案未部署 |
| AI Key | 可选 | 不配置 | 按需配置，不要复用开发 Key |
| CORS | `http://localhost:5173` | 测试用 `http://localhost:5173` | 用户实际访问地址 |
| 上传目录 | `backend/uploads` | 临时目录（测试用） | `uploads` 卷 `/app/uploads` |
| 对外端口 | 8080、5173 | 无 | 80（可改 `HTTP_PORT`） |
