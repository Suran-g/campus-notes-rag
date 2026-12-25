# AGENTS.md

本文件是本仓库的协作约定，所有开发者与 AI Agent 都应遵守。

## 项目结构

- `backend/`：Spring Boot 后端
- `frontend/`：Vue 3 前端
- `deploy/`：Docker Compose 部署配置
- `doc/`：项目文档，完整入口见 `doc/README.md`
- `README.md`：项目总览与本地运行说明
- `.github/workflows/`：GitHub Actions CI 配置

注意：`docs/` 目前是本地未跟踪目录，不作为团队共享文档来源。

## 提交规范

提交信息、Issue 与 PR 标题统一使用 Conventional Commits：

```text
type(scope): summary
```

### type

- `feat`：新增用户可见功能
- `fix`：修复缺陷或安全问题
- `docs`：文档、注释或说明
- `refactor`：不改变外部行为的重构
- `test`：新增或修改测试
- `chore`：构建、依赖、脚本等杂项
- `ci`：CI 配置
- `style`：仅格式调整

### scope

scope 可选；填写时只能写一个范围：

- 业务范围：`auth`、`notes`、`graph`、`rag`、`ai`、`files`
- 跨模块范围：`frontend`、`backend`
- 工程范围：`deploy`、`ci`、`docs`

不要使用逗号分隔的多个 scope，例如 `feat(backend,frontend):` 不符合规范。

### summary

- 提交信息的 summary 使用简短英文说明“做了什么”，小写开头，末尾不加句号
- Issue 与 PR 标题的 summary 可使用简短中文或英文，末尾不加句号；`type(scope):` 前缀与 scope 规则保持不变
- 避免 `update`、`fix bug`、`修改代码` 等空泛描述

示例（提交信息）：

```text
feat(rag): add semantic search indexing
fix(files): enforce storage path boundary
test(notes): cover persistence and user isolation
docs(auth): add JWT module comments
ci: add backend and frontend workflows
```

示例（Issue / PR 标题可使用中文 summary）：

```text
feat(ai): 为 AI 问答增加每日用量配额
fix(notes): 深链接指向已删除笔记时给出提示
```

### 提交粒度

- 一次提交只包含一个逻辑改动
- 不要把无关的后端、前端、文档改动混在同一个提交
- 不要提交 `.env`、`backend/uploads/`、`frontend/node_modules/`、`frontend/dist/`、`backend/target/` 等本地或生成文件

## Issue 规范

Issues 统一使用 GitHub Issues 管理，目标仓库为 `Suran-g/campus-notes-rag`。优先使用 `gh` CLI 操作。

### 提交前

- 先搜索已有 open/closed issues，避免重复。
- 确认当前操作的目标仓库是 `Suran-g/campus-notes-rag`，不要向其他仓库提交 Issue。
- 需求、缺陷和设计讨论通过 Issue 记录；不把外部 PR 当作需求入口。

### 标题与正文

- 标题保持简短明确，推荐沿用 `type(scope): summary`，scope 可省略；Issue 标题的 summary 可使用简短中文或英文，保持 `type(scope):` 前缀与 scope 规则不变。
- 正文简要说明：
  - 背景或问题
  - 期望行为
  - 复现步骤（缺陷类）
  - 验收标准
  - 影响范围或相关模块
- 避免大段空泛描述或未经整理的 AI 生成文本。

### 常用操作

```bash
# 创建 Issue（多行正文使用 heredoc）
gh issue create --title "fix(files): enforce storage path boundary" --body "..."

# 查看 Issue
gh issue view <number> --json number,title,body,labels,comments

# 列出 Issue
gh issue list --state open --json number,title,body,labels,comments

# 添加子 Issue / 阻塞关系（gh 2.94+）
gh issue edit <parent> --add-sub-issue <child>
gh issue edit <child> --add-blocked-by <blocker>

# 评论、加标签、关闭
gh issue comment <number> --body "..."
gh issue edit <number> --add-label "..."
gh issue close <number>
```

关闭 Issue 前先评论说明处理结果；PR 中可使用 `Closes #<number>` 或 `Fixes #<number>` 关联 Issue。

## 分支与 PR

- 分支名保持简短，推荐 `feature/<name>`、`fix/<name>`、`docs/<name>`、`chore/<name>`
- PR 标题同样使用 `type(scope): summary`，summary 可使用简短中文或英文
- PR 描述简要说明改动内容、原因和验证方式
- 涉及用户可见页面/UI 改动（布局、样式、交互、用户可见文案、响应式适配等）的 PR，必须在 PR 描述中上传截图：至少附改后截图；视觉修复、布局改版或响应式适配补充改前/改后对照或窄屏截图。纯逻辑、接口或不可见改动在 PR 自检中注明“不涉及页面”即可
- PR 保持聚焦，一个 PR 只解决一个逻辑问题
- 先提 Issue 再实现：新功能、较大改动、涉及数据采集或新增外部依赖的改动，必须先有对应 Issue，等维护者回复确认方向后再动手实现；PR 描述用 `Fixes #N`（修复类）或 `Refs #N`（其余）关联
- 可以免 Issue 的范围：错别字与注释、不改行为的测试补充、纯重构、紧急安全修复（事后补 Issue 并在 PR 中关联）
- `fix`、`chore`、`test` 类 PR 建议关联 Issue

## 验证命令

后端：

```bash
cd backend && ./mvnw test
```

前端：

```bash
cd frontend && npm run test:unit && npm run build
```

## Agent skills

### Issue tracker

使用 GitHub Issues 管理 Issue，详细命令和操作约定见 `doc/agents/issue-tracker.md`。
