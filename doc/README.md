# 校园笔记（Campus Notes）项目文档

基于 RAG 与双链笔记的校园个人知识管理系统，前后端分离。后端是 Spring Boot 单体应用，前端是 Vue 3 单页应用，数据存 MySQL，向量化依赖本机 Ollama，AI 问答调用 OpenAI 兼容接口的大模型服务。

本目录是给接手项目的开发、测试、运维和产品看的。目标是：不找人问，也能把项目跑起来、看懂代码结构、调通接口、安全上线。

## 文档索引

| 文档 | 内容 | 适合谁 |
|---|---|---|
| 本文件 | 项目总览、本地启动、常用命令、启动故障速查 | 所有人，先读这个 |
| [01-architecture.md](01-architecture.md) | 分层与包结构、请求链路、核心业务流程、并发与一致性、工程约定、已知限制 | 后端开发、测试 |
| [02-api-and-error.md](02-api-and-error.md) | 环境地址、认证方式、统一响应体、接口清单与示例、错误码、限流与字段约束 | 前端、测试、外部调用方 |
| [03-database.md](03-database.md) | ER 关系、9 张表结构、索引与主键策略、软删除与乐观锁、Flyway 变更规范、排查 SQL | 后端开发、DBA、运维 |
| [04-middleware-config.md](04-middleware-config.md) | 全部配置项、敏感信息处理、MySQL / Ollama / AI 服务、文件存储、异步与内存态说明 | 开发、运维 |
| [05-deployment-ops.md](05-deployment-ops.md) | 打包、Docker Compose 发布、CI、JVM 参数、日志监控、回滚与应急预案 | 运维、发布负责人 |

部署脚本的原始说明在 [../deploy/README.md](../deploy/README.md)，本文档 05 篇是它的摘要和补充，命令有冲突时以 `deploy/README.md` 为准。

## 项目定位

- 用户：在校学生，一人一套账号和数据，互相隔离。
- 功能：Markdown 笔记、文件夹、标签、全文搜索、`[[双链]]`、知识图谱、课程资料上传、语义检索、带引用来源的 AI 问答。
- 边界：单机部署、单实例运行；没有多租户管理后台，没有管理员后台（仅 AI 配置写入接口要求 ADMIN 角色），没有消息队列和缓存中间件。
- 上下游：上游是本机 Ollama（向量化）和大模型 API（DeepSeek / 智谱 GLM，OpenAI 兼容协议）；下游只有 MySQL 和本地磁盘。

## 技术栈与版本

后端版本取自 [backend/pom.xml](../backend/pom.xml)，前端版本取自 [frontend/package.json](../frontend/package.json)。

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | `pom.xml` 中 `java.version=21`，编译和运行都必须用 21 |
| Spring Boot | 3.5.6 | Web、Validation、Security、JDBC |
| Spring Security | 随 Boot 管理 | 无状态 JWT 鉴权 |
| MyBatis-Plus | 3.5.12 | 含分页插件 `mybatis-plus-jsqlparser` |
| Flyway | 随 Boot 管理 | `flyway-core` + `flyway-mysql`，启动时自动迁移 |
| MySQL | 8.0 | 驱动 `mysql-connector-j`；本地开发也可用根目录 `docker-compose.yml` 起 |
| JJWT | 0.12.6 | HS256 签发与校验 |
| Maven | 3.9.9（经 `./mvnw` 引导，wrapper 3.3.4） | 不依赖本机 Maven 版本 |
| Node.js | `^22.18.0 \|\| >=24.12.0` | 见 `package.json` 的 `engines` |
| Vue / Vue Router / Pinia | 3.5.x / 5.3.x / 4.0.x | 前端框架与状态管理 |
| Vite / TypeScript | 8.2.x / 6.0.x | 构建与类型检查 |
| Element Plus / md-editor-v3 / ECharts | 2.14.x / 7.1.x / 6.1.x | UI、Markdown 编辑器、图谱 |
| Ollama | 未在项目中锁定版本（本地实测 0.40.x） | 需支持 `/api/embed`；模型 `qwen3-embedding:4b`，维度 2560 |
| AI 服务 | DeepSeek 或智谱 GLM | 走 OpenAI 兼容的 `/chat/completions` |

没有引入的东西（排查时别去找）：Redis、RabbitMQ / Kafka、Nacos / 配置中心、Actuator、Swagger / springdoc、定时任务框架、Elasticsearch。语义检索是 Java 内存里算余弦相似度，没有向量数据库。

## 仓库结构

```text
campus-notes-rag/
├── README.md                     # 仓库简介（本目录文档是它的展开版）
├── .env.example                  # 本地环境变量模板，复制成 .env 使用
├── docker-compose.yml            # 本地开发只起 MySQL
├── backend/                      # Spring Boot 后端（Java 21）
│   ├── pom.xml
│   ├── mvnw / mvnw.cmd
│   ├── Dockerfile                # 多阶段构建，运行镜像为 temurin 21-jre
│   └── src/
│       ├── main/java/com/campus/notes/
│       │   ├── auth/             # 注册、登录、JWT、401/403 处理
│       │   ├── user/             # 用户实体与用户名规则
│       │   ├── note/             # 笔记、标签关联、双链、WikiLink 解析
│       │   ├── folder/  tag/     # 文件夹、标签
│       │   ├── graph/            # 知识图谱查询
│       │   ├── rag/              # 切块、向量化、索引、语义检索
│       │   ├── ai/               # RAG + 大模型问答
│       │   ├── file/             # 课程资料上传下载
│       │   ├── common/           # 统一响应、错误码、全局异常、请求号、限流
│       │   ├── config/           # Security、MyBatis-Plus、密码编码器
│       │   └── CampusNotesApplication.java
│       ├── main/resources/
│       │   ├── application.yml
│       │   └── db/migration/     # Flyway V1–V7
│       └── test/                 # 41 个测试类，含 4 个 @SpringBootTest 集成测试
├── frontend/                     # Vue 3 + Vite
│   ├── src/api/                  # 与后端一一对应的请求封装
│   ├── src/views/                # 笔记、图谱、检索、AI、资料、设置、关于
│   ├── src/router/               # 路由与登录守卫
│   ├── vite.config.ts            # 开发代理 /api → localhost:8080
│   ├── Dockerfile                # 构建后交给 Nginx
│   └── nginx.conf                # 静态资源 + /api 反向代理
├── deploy/                       # 生产部署（Ubuntu + Docker Compose）
│   ├── docker-compose.yml        # mysql + backend + frontend
│   ├── env.production.example
│   └── README.md
└── doc/                          # 本目录
```

## 本地启动

下面按“从零拉代码”的顺序写。Windows PowerShell 和 Linux / macOS 的命令都给了，按自己的系统选。

### 0. 前置条件

- **JDK 21**（必须是 21；Lombok 不支持过新的 JDK，用 27 编译会直接失败）
- **Node.js** `^22.18.0 || >=24.12.0`，npm 随 Node 安装
- **MySQL 8.0**，本机服务或 Docker 容器都行
- 可选：**Ollama**（语义检索、索引、AI 问答需要；不做这些功能可以不起）
- 可选：一个大模型 API Key（DeepSeek 或智谱 GLM）

Windows 上如果系统默认 `java` 不是 21，先临时指定：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'   # 换成自己的 JDK 21 目录
java -version                          # 确认输出 21.x
```

建议把 `JAVA_HOME` 写进用户环境变量，省得每个新终端都要设一遍。

### 1. 启动 MySQL

用本机 MySQL 服务：确认服务已启动、端口 3306 可连，然后建库和账号（已有可跳过）：

```sql
CREATE DATABASE campus_notes CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'campus'@'%' IDENTIFIED BY 'campus123456';
GRANT ALL PRIVILEGES ON campus_notes.* TO 'campus'@'%';
FLUSH PRIVILEGES;
```

如果本机已有 `'campus'@'localhost'` 账号（从本机连接常见），把上面的 `'%'` 换成 `'localhost'`，或者两条都建。宿主字段不一致时，MySQL 会优先匹配更具体的 `localhost` 账号，可能出现“账号有权限但连不上指定库”的情况。

或者用仓库自带的 Compose 只起 MySQL（需要 Docker）：

```bash
docker compose up -d          # 在仓库根目录执行
```

它只把 3306 映射到 `127.0.0.1`（同网段其他主机连不上），库名、账号、密码和 `application.yml` 的默认值一致；`MYSQL_ROOT_PASSWORD` / `MYSQL_PASSWORD` 可在 `.env` 中覆盖。表结构不用手动建，后端启动时 Flyway 自动执行 `V1`–`V6`。

### 2. 准备 .env

在仓库根目录（`campus-notes-rag/`）执行：

```bash
cp .env.example .env
```

然后至少改两项：

```ini
# 必填：随机生成，至少 32 字节。留空或使用示例占位值后端会拒绝启动
JWT_SECRET=<openssl rand -base64 48 的输出>

# 可选：AI 问答用。其余功能不填也能用
DEEPSEEK_API_KEY=
```

生成密钥：

```bash
openssl rand -base64 48
```

Windows 没有 openssl 时，用 PowerShell 的加密随机数生成：

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 48
$rng.GetBytes($bytes)
[Convert]::ToBase64String($bytes)
```

`.env` 已被 `.gitignore` 忽略，不要提交，也不要贴到聊天工具里。

后端从 `backend/` 目录启动时，会依次尝试加载 `backend/.env` 和上一级（仓库根）的 `.env`，所以放在仓库根即可。

### 3.（可选）启动 Ollama

语义检索、索引重建、AI 问答依赖本地 Ollama：

```bash
ollama serve
ollama pull qwen3-embedding:4b
```

看到 `Listening on 127.0.0.1:11434` 即成功。维度必须与 `application.yml` 中的 `embedding.dimension: 2560` 一致；换模型时必须同时改维度并重建索引，否则索引写入会因维度校验失败。

### 4. 启动后端（8080）

```bash
cd backend
./mvnw spring-boot:run
```

Windows：

```powershell
cd backend
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\mvnw.cmd spring-boot:run
```

看到 `Started CampusNotesApplication in x.x seconds` 即成功。首次启动会下载 Maven 依赖并执行 Flyway 迁移，时间会长一些。

### 5. 启动前端（5173）

```bash
cd frontend
npm ci        # 首次或 package-lock.json 变化后执行
npm run dev
```

浏览器打开 <http://localhost:5173>。开发服务器把 `/api` 代理到 `http://localhost:8080`，前端不需要额外配置地址。

### 6. 验证是否跑通

| 检查项 | 方法 | 预期 |
|---|---|---|
| 后端存活 | `curl -i http://localhost:8080/api/auth/me`（Windows PowerShell 的 `curl` 是别名时改用 `curl.exe`） | HTTP 401 + JSON，`code` 为 `UNAUTHORIZED` |
| 数据库迁移 | 看后端启动日志 | 有 Flyway 迁移记录，无报错 |
| 前端页面 | 打开 <http://localhost:5173> | 跳转到登录页 |
| 注册登录 | 页面注册新账号并登录 | 进入笔记页，刷新后仍保持登录 |
| 数据隔离 | 换一个账号登录 | 看不到其他账号的笔记和资料 |
| 语义检索 | 笔记页保存一篇笔记，等几秒后到检索页搜索 | 有结果；没有结果看 04 篇的 Ollama 排查 |
| AI 问答 | 配置了 Key 后提问 | 返回回答；未配置时提示未配置 |

项目没有引入 Actuator，所以不存在 `/actuator/health`。判断后端是否起来，用上面的 401 接口或看启动日志。

## 常用命令

### 后端（在 `backend/` 目录）

| 场景 | 命令 |
|---|---|
| 启动 | `./mvnw spring-boot:run`（Windows：`.\mvnw.cmd spring-boot:run`） |
| 跑测试 | `./mvnw test` |
| 只跑某个测试类 | `./mvnw test -Dtest=NoteServiceTest` |
| 打包 | `./mvnw clean package`，产物在 `target/campus-notes-0.0.1-SNAPSHOT.jar` |
| 跳过测试打包 | `./mvnw clean package -DskipTests` |
| 运行 jar | `java -jar target/campus-notes-0.0.1-SNAPSHOT.jar` |

### 前端（在 `frontend/` 目录）

| 场景 | 命令 |
|---|---|
| 开发 | `npm run dev` |
| 单元测试 | `npm run test:unit` |
| 监听模式跑测试 | `npm run test:unit:watch` |
| 类型检查 | `npm run type-check` |
| 生产构建（类型检查 + 打包） | `npm run build` |
| 只打包 | `npm run build-only` |
| 格式化 | `npm run format` |

### 集成测试的数据库

4 个 `@SpringBootTest` 集成测试连接 `localhost:3306/campus_notes_test`，不会清空开发库。本机第一次跑测试前要准备测试库：

```sql
CREATE DATABASE IF NOT EXISTS campus_notes_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
GRANT ALL PRIVILEGES ON campus_notes_test.* TO 'campus'@'%';
-- 如果账号是 'campus'@'localhost'，同样补一条对应宿主：
-- GRANT ALL PRIVILEGES ON campus_notes_test.* TO 'campus'@'localhost';
FLUSH PRIVILEGES;
```

CI 里由 MySQL service 容器自动创建这个库。

## 启动故障速查

| 现象 | 原因 | 处理 |
|---|---|---|
| 编译报 `Fatal error compiling ... EndPosTable`，或 Lombok 注入的 getter 找不到 | 用了 JDK 22+（常见是系统默认 JDK 27） | 把 `JAVA_HOME` 指向 JDK 21 后重新编译 |
| 启动报 `jwt.secret 未配置，请设置 JWT_SECRET 环境变量` | `.env` 里 `JWT_SECRET` 为空 | 按上文生成随机密钥写入 `.env` |
| 启动报 `jwt.secret 不能使用示例占位值` | 复制了带占位符的旧 `.env` | 换成真实随机值，不要用 `dev-only-secret-change-me-32-bytes-min` |
| 启动报 `jwt.secret 至少需要 32 字节` | 密钥太短 | 用 `openssl rand -base64 48` 生成 |
| `Access denied for user 'campus'@...` | 数据库账号不存在或密码不一致 | 按“本地启动”第 1 步重建账号；或改 `.env` 的 `MYSQL_PASSWORD` |
| `Unknown database 'campus_notes'` | 库没建 | 执行建库 SQL；Flyway 只建表，不建库 |
| Flyway 报 `Validate failed` / checksum mismatch | 改动过已经执行过的迁移脚本 | 不要改历史脚本，新增下一个版本号的迁移脚本；本地可删库重建（生产必须走备份和评审） |
| `Port 8080 was already in use` / 5173 被占用 | 端口冲突 | 停掉占用进程，或改 `server.port` / Vite 端口 |
| 日志反复出现 `Ollama embedding request failed against ...`（需 DEBUG 级别） | Ollama 没启动或地址不对；响应 `message` 不再包含服务地址 | 启动 `ollama serve`，确认 11434 端口可访问；不影响笔记保存 |
| 设置页服务地址显示“已配置（地址仅管理员可见）” | 非管理员调用 `GET /api/ai/settings` 或 `GET /api/rag/settings` 时 `baseUrl` 返回空串 | 正常行为；需要查看或修改地址请使用 ADMIN 账号 |
| 语义检索返回空 | 笔记的索引还没建好，或索引是 `FAILED` | 看 `GET /api/rag/settings` 的状态统计，必要时 `POST /api/rag/reindex` 重建 |
| AI 问答提示“AI 服务未配置” | 没有配置 API Key | 在 `.env` 配 `AI_API_KEY` 或对应厂商的 Key，重启后端 |
| 前端请求 401 | 未登录或 token 过期 | 重新登录；改了 `JWT_SECRET` 后所有旧 token 都会失效，属正常 |
| `npm ci` 报 Node 版本不满足 | Node 低于 22.18 或介于 24.0–24.11 | 升级到 Node 22.18+ 或 24.12+ |
| `npm ci` 报漏洞 | 上游依赖漏洞提示 | 不影响本地运行；上线前执行 `npm audit` 评估 |

## 安全与提交约定

- 所有密钥、密码只放 `.env` 或部署机器的环境变量。`.env` 已 gitignore；`.env.example`、`deploy/env.production.example` 只允许空值或 `change-me` 占位。
- `uploads/`、`node_modules/`、`dist/`、`target/` 都不进 git。
- 改接口、加配置、动表结构时，同一个 PR 里更新 `doc/` 下对应文档。
- 上线前按 [05-deployment-ops.md](05-deployment-ops.md) 的安全清单过一遍：HTTPS、只暴露 80/443、数据库和后端不映射公网端口、备份可用；普通用户看不到内部 AI/Ollama 服务地址（`baseUrl` 仅 ADMIN 返回真实值）。

## 版本号与依赖版本

- 应用版本只在 [frontend/package.json](../frontend/package.json) 的 `version` 维护；`frontend/vite.config.ts` 在构建时把它注入为 `__APP_VERSION__`，关于页读取后显示为 `v<version>`，页面里不再手写版本号。
- 发版时只改 `frontend/package.json` 的 `version`，并同步 `frontend/package-lock.json` 根条目的 `version`；关于页单元测试会校验渲染出的版本与 `package.json` 一致。
- 关于页“依赖与许可”表是手写的，版本来源为 `frontend/package-lock.json`（实际安装版本）与 `backend/pom.xml`；升级依赖时在同一个 PR 更新该表与 `THIRD_PARTY_NOTICES.md`。

## 文档维护约定

文档和代码一起进 PR，检查项：

1. 新增/修改接口：更新 `02-api-and-error.md` 的接口清单和示例。
2. 新增错误码：更新 `ErrorCode` 与 `02-api-and-error.md` 的错误码表。
3. 新增配置项：更新 `04-middleware-config.md` 的配置表，敏感项标明来源。
4. 新增/修改迁移脚本：更新 `03-database.md` 的表结构和 ER 图。
5. 改构建、部署、端口、卷：更新 `05-deployment-ops.md`。
6. 本文档里的命令和路径如果跑不通，直接在本 PR 修正，不要留到下次。

文档只写“当前状态”和“为什么这样做”，不抄会频繁变化的实现细节；具体实现以代码为准，文档负责指路。
