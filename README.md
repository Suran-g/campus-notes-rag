# 校园笔记（Campus Notes）

[![Backend CI](https://github.com/Suran-g/campus-notes-rag/actions/workflows/backend-ci.yml/badge.svg)](https://github.com/Suran-g/campus-notes-rag/actions/workflows/backend-ci.yml)
[![Frontend CI](https://github.com/Suran-g/campus-notes-rag/actions/workflows/frontend-ci.yml/badge.svg)](https://github.com/Suran-g/campus-notes-rag/actions/workflows/frontend-ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![Vue](https://img.shields.io/badge/Vue-3-4FC08D?logo=vuedotjs&logoColor=white)
![TypeScript](https://img.shields.io/badge/TypeScript-6-3178C6?logo=typescript&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)

<img src="doc/banner/banner.svg" alt="校园笔记：双链笔记、知识图谱、语义检索、AI 问答" width="100%">

基于 RAG 与双向链接笔记的校园个人知识管理系统。把课程笔记、资料和双链整理在一处，再用语义检索和 AI 问答把笔记里的内容问出来。

前后端分离：后端是 Spring Boot 3 单体，前端是 Vue 3 单页应用，数据存 MySQL，向量化用本机 Ollama，AI 问答调用 OpenAI 兼容接口的大模型服务（DeepSeek / 智谱 GLM）。面向在校学生，一人一套账号，数据互相隔离；单机部署，没有管理后台。

## 功能

### 笔记与双链

- Markdown 笔记的创建、编辑、删除，带文件夹、标签和关键词搜索
- 三栏工作区：文件树、编辑器（分栏 / 编辑 / 预览）、侧栏（目录大纲、出链 / 反链、索引状态）
- `⌘S` / `Ctrl+S` 保存；版本冲突时提示并重新载入；切换笔记前确认未保存的修改
- `[[笔记标题]]` 双链，支持 `[[文件夹/标题]]`、`[[标题|显示名]]`、`[[标题#章节]]`；断链和重名只给警告，不影响保存
- Markdown 支持脚注、内联 HTML、Mermaid 流程图、代码高亮、KaTeX 公式，渲染结果经 DOMPurify 净化（代码高亮和 KaTeX 由 md-editor-v3 在运行时从 unpkg 加载）

### 知识图谱

- ECharts 力导向图：节点大小随出入链数量变化，箭头表示引用方向，双向链接用弧线区分
- 悬停节点看出链 / 反链列表，点击节点跳到对应笔记
- 侧栏给出节点、链接、孤立节点、最大连通分量等统计

### RAG 语义检索

- 笔记保存后异步切块并用 Ollama 向量化，索引状态（待处理 / 处理中 / 已索引 / 失败）在设置页可见
- 检索页按相关度返回笔记片段，可选 Top 3 / 5 / 10，用相关度阈值过滤结果，保留最近搜索
- 索引失败或更换向量模型后，可在设置页重建全部索引

### AI 问答

- 先检索笔记片段，再让大模型只依据片段回答；回答附带来源列表，来源可点击跳到原笔记
- 检索不到相关内容时直接说明，不调用大模型
- 失败可重试；对话只在当前页面内保留，不做持久化，也没有流式输出

### 课程资料

- 拖拽上传，限制扩展名（pdf / docx / txt / md / png / jpg / jpeg / webp）并校验文件头
- 单文件 20MB，每用户最多 100 个文件 / 500MB
- 列表支持拖拽排序和上下移动，顺序持久化；下载与删除都校验归属

### 账号与安全

- 注册、登录、一次性图形验证码（点击图片刷新），JWT 鉴权，数据按用户隔离
- 登录失败、注册、验证码、创建笔记、检索、问答、上传、重建索引都有频率限制
- AI 和向量服务的地址只对管理员返回，普通用户看不到内网拓扑

### 界面

- 亮色 / 暗色主题，默认跟随系统，可手动切换
- 命令面板（`⌘K` / `Ctrl+K`）：打开页面、新建笔记、切换主题、跳到最近笔记
- 窄屏适配：手机端全屏布局，文件树收进抽屉，导航和搜索变成浮动按钮

<!-- 截图待补：放在"功能"之后，图片存 doc/screenshots/，建议用表格并排 -->

## 技术栈

| 领域 | 选型 | 版本 |
|---|---|---|
| 后端 | Java / Spring Boot / Spring Security | 21 / 3.5.16 / 随 Boot |
| 持久层 | MyBatis-Plus / Flyway / MySQL | 3.5.12 / 随 Boot / 8.0 |
| 鉴权 | JJWT / EasyCaptcha | 0.12.6 / 1.6.2 |
| 前端 | Vue / Vue Router / Pinia | 3.5 / 5.3 / 4.0 |
| 构建 | Vite / TypeScript / Node.js | 8.2 / 6.0 / 22.18+ 或 24.12+ |
| UI 与渲染 | Element Plus / md-editor-v3 / ECharts / Mermaid | 2.14 / 7.1 / 6.1 / 12.4 |
| 向量化 | Ollama `qwen3-embedding:4b` | 2560 维 |
| 大模型 | DeepSeek / 智谱 GLM | OpenAI 兼容接口 |

没有引入向量数据库、Redis、消息队列；语义检索是 JVM 内的余弦相似度计算。

## 快速开始

前置：JDK 21、Node.js 22.18+ 或 24.12+、MySQL 8（或 Docker）。语义检索和 AI 问答还需要 Ollama 和一个大模型 API Key，都可选。

```bash
# 1. 环境变量：JWT_SECRET 必填，留空后端会拒绝启动
cp .env.example .env
openssl rand -base64 48   # 把输出写进 .env 的 JWT_SECRET

# 2. MySQL（只监听 127.0.0.1:3306，库 campus_notes，账号 campus）
docker compose up -d

# 3. 后端 http://localhost:8080（Flyway 自动迁移表结构；Windows 用 mvnw.cmd）
cd backend && ./mvnw spring-boot:run

# 4. 前端 http://localhost:5173（/api 已代理到 8080）
cd frontend && npm ci && npm run dev
```

可选，语义检索与 AI 问答：

```bash
ollama serve
ollama pull qwen3-embedding:4b
```

在 `.env` 里填 `DEEPSEEK_API_KEY`，或填 `GLM_API_KEY` 并把 `AI_PROVIDER` 设为 `glm`，然后重启后端。

跑通判断：`curl -i http://localhost:8080/api/auth/me` 返回 401 JSON，打开 <http://localhost:5173> 跳到登录页。

用本机 MySQL 而不是 Docker 时要先建库和账号；测试库的准备和启动故障速查见 [doc/README.md](doc/README.md)。

## 配置

配置集中在仓库根目录的 `.env`，后端启动时自动读取，已被 git 忽略；模板见 [.env.example](.env.example)。

| 变量 | 必填 | 说明 |
|---|---|---|
| `JWT_SECRET` | 是 | 至少 32 字节的随机值；更换后已登录用户要重新登录 |
| `MYSQL_PASSWORD` | 否 | 默认 `campus123456`，与根目录 Compose 的 MySQL 账号一致 |
| `DEEPSEEK_API_KEY` / `GLM_API_KEY` / `AI_API_KEY` | 否 | AI 问答用；不填时问答提示未配置，其他功能不受影响 |
| `AI_PROVIDER` / `AI_BASE_URL` / `AI_MODEL` | 否 | 默认 `deepseek` / `https://api.deepseek.com` / `deepseek-chat` |
| `AI_SETTINGS_ENCRYPTION_KEY` | 否 | 加密设置页在线保存的 API Key；留空回退 `JWT_SECRET` |
| `FILE_UPLOAD_DIR` | 否 | 默认 `uploads`，相对后端进程的工作目录 |
| `FILE_MAX_FILE_COUNT` / `FILE_MAX_TOTAL_BYTES` | 否 | 每用户文件数与总容量，默认 100 个 / 500MB |
| `CORS_ALLOWED_ORIGINS` | 否 | 默认 `http://localhost:5173` |
| `TRUSTED_PROXIES` | 否 | 受信反向代理的 IP / CIDR；留空表示直连，限流按 TCP 对端地址计数 |

AI 配置也可以由管理员在设置页在线修改，立即生效并优先于环境变量；在线地址只接受公网 HTTPS。项目没有用户管理界面，管理员需要直接改库把 `user.role` 设为 `ADMIN`（角色变更在下一次请求即生效，无需重新登录）。全部配置项见 [doc/04-middleware-config.md](doc/04-middleware-config.md)。

## 部署

Ubuntu + Docker Compose 的生产部署（mysql + backend + frontend，只暴露 80）见 [deploy/README.md](deploy/README.md)，含升级、备份与回滚。

当前生产编排不包含 Ollama，所以线上环境的语义检索、索引和 AI 问答不可用，其余功能正常。

## 测试

```bash
cd backend && ./mvnw test                          # 44 个测试类，其中 4 个集成测试连 campus_notes_test 库
cd frontend && npm run test:unit && npm run build   # 30 个单元测试文件；build 含类型检查
```

GitHub Actions 在 `backend/**`、`frontend/**` 变更时分别跑后端测试，以及前端类型检查、单测和构建。

## 文档

| 文档 | 内容 |
|---|---|
| [doc/README.md](doc/README.md) | 文档入口：本地启动、常用命令、故障速查 |
| [doc/01-architecture.md](doc/01-architecture.md) | 分层、请求链路、核心流程、已知限制 |
| [doc/02-api-and-error.md](doc/02-api-and-error.md) | 接口清单、统一响应体、错误码、限流 |
| [doc/03-database.md](doc/03-database.md) | 表结构、索引、Flyway 规范 |
| [doc/04-middleware-config.md](doc/04-middleware-config.md) | 配置项、MySQL / Ollama / AI 服务、文件存储 |
| [doc/05-deployment-ops.md](doc/05-deployment-ops.md) | 构建、CI、部署、日志、备份 |
| [deploy/README.md](deploy/README.md) | 生产部署脚本的原始说明 |
| [AGENTS.md](AGENTS.md) | 提交、Issue、PR 约定 |

## 已知限制

- 单实例部署：限流、索引队列、并发控制都在 JVM 内存里，多实例不共享
- 语义检索是线性余弦扫描，没有向量库，笔记量大时会变慢
- 文件夹和标签只能创建和列出，不能改名、删除；笔记删除后不可恢复
- AI 问答没有流式输出；JWT 没有刷新和服务端登出
- 笔记搜索是 `LIKE '%关键词%'`，不走索引

完整清单见 [doc/01-architecture.md](doc/01-architecture.md) 第 10 节。

## 许可证

本项目以 [MIT 许可证](LICENSE) 发布。第三方直接依赖的名称、版本、许可证和地址见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，应用内 `/about` 页同步展示。新引入的第三方库优先选择 MIT / Apache-2.0 / BSD 等宽松许可，不新增 copyleft 依赖。

## 参与贡献

新功能和较大改动先提 Issue 再实现；提交信息与 PR 标题使用 Conventional Commits，PR 用 merge commit 合并。详见 [AGENTS.md](AGENTS.md)。
