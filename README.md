# 校园笔记

基于 RAG 与双链笔记的校园个人知识管理系统。

## 文档

完整项目文档在 [doc/README.md](doc/README.md)：本地启动、架构与代码约定、接口与错误码、数据库、配置与中间件、部署运维。

## 已实现

- 用户注册、登录、JWT 鉴权与用户数据隔离
- Markdown 笔记 CRUD、文件夹、标签、搜索
- Obsidian 式文件树、保存保护、Markdown 预览
- 脚注、内联 HTML、Mermaid 流程图
- `[[笔记标题]]` 双链、断链提示、出链/反链
- 知识图谱（ECharts 力导向图，节点点击跳转笔记）
- RAG 语义检索（Ollama embedding + Java 余弦相似度）与索引设置页
- AI 问答（RAG Top-K + DeepSeek/GLM Prompt，带来源引用）
- 课程资料上传/列表/下载/删除（本地存储、用户隔离）

## 技术栈

- 前端：Vue 3、Vite、TypeScript、Pinia、Element Plus、md-editor-v3、ECharts
- 后端：Spring Boot 3、Spring Security、MyBatis-Plus、Flyway、MySQL 8、JJWT

## 本地运行

```bash
# 1. MySQL
docker compose up -d

# 2. 后端（8080）
cd backend && ./mvnw spring-boot:run

# 3. 前端（5173）
cd frontend && npm install && npm run dev
```

默认数据库连接见 `backend/src/main/resources/application.yml`，可通过 `MYSQL_PASSWORD` 覆盖。Compose 里的 MySQL 仅监听 `127.0.0.1:3306`，root 与业务账号密码可用 `.env` 中的 `MYSQL_ROOT_PASSWORD` / `MYSQL_PASSWORD` 覆盖。

## 部署

生产环境（Ubuntu + Docker Compose）的部署、升级与备份步骤见 [deploy/README.md](deploy/README.md)。

## AI 问答配置

复制 `.env.example` 为 `.env`，填入一种模型的 Key（不要把 Key 提交）：

```bash
# DeepSeek（默认）
DEEPSEEK_API_KEY=your-key

# 或 GLM
AI_PROVIDER=glm
AI_BASE_URL=https://open.bigmodel.cn/api/paas/v4
AI_MODEL=glm-4.5
GLM_API_KEY=your-key
```

后端会自动读取项目根目录的 `.env`。未配置 Key 时，笔记、图谱、RAG 索引和资料管理仍可用，AI 问答会提示未配置。

资料文件默认存储在 `backend/uploads/`（可用 `FILE_UPLOAD_DIR` 覆盖），该目录已被 gitignore。

## 安全配置

- **JWT_SECRET 必须配置**：后端不再提供默认密钥；请生成随机值写入本地 `.env`，例如 `openssl rand -base64 48`，不要提交 `.env`。更换密钥后已有登录 token 会失效，需要重新登录。
- `.env` 由后端自动读取；`.env.example` 只包含空占位。
- 文件上传限制：单文件 20MB，每用户最多 100 个文件 / 500MB；`uploads/` 不进入 git。
- 集成测试使用独立的 `campus_notes_test` 数据库，不会清空开发库。

## 测试

```bash
cd backend && ./mvnw test
cd frontend && npm run test:unit && npm run build
```

## 开源与第三方声明

本项目新引入的第三方库优先选择 MIT / Apache-2.0 / BSD 等允许商用、义务少的宽松许可，不新增 copyleft 依赖；现有框架依赖保留各自许可证。

- 应用内声明页：`/about`
- 完整第三方清单：[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
