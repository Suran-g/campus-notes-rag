# 02 接口规范、认证与错误码

本文是后端的接口契约。后端没有接入 Swagger / springdoc，`http://localhost:8080/swagger-ui.html` 不存在；接口以本文为准，代码改动时要同步更新本文。

## 1. 基础信息

### 环境地址

| 环境 | 地址 | 说明 |
|---|---|---|
| 本地开发（直连后端） | `http://localhost:8080/api` | 后端端口 8080 |
| 本地开发（前端） | `http://localhost:5173` | Vite 把 `/api` 代理到 8080，前端代码里写相对路径 `/api` |
| 生产 | `http://<公网IP>/api` | Nginx 把 `/api/` 反代到 `backend:8080`，浏览器与接口同源 |

所有接口都以 `/api` 开头。前端 axios 的 `baseURL` 默认 `/api`，可用构建时环境变量 `VITE_API_BASE_URL` 覆盖。

### 请求头

| 头 | 何时需要 | 取值 |
|---|---|---|
| `Content-Type` | JSON 请求体 | `application/json` |
| `Content-Type` | 文件上传 | `multipart/form-data`（字段名 `file`） |
| `Authorization` | 除注册、登录外的所有接口 | `Bearer <accessToken>` |

### 响应头

| 头 | 说明 |
|---|---|
| `X-Request-Id` | 每个响应都带，链路追踪号。报障时提供这个值，可用它在服务端日志里定位 |
| `Content-Disposition` | 仅文件下载，形如 `attachment; filename*=UTF-8''...`，前端据此取原始文件名 |

### 跨域（CORS）

后端 CORS 白名单由 `app.cors.allowed-origins` 配置，默认 `http://localhost:5173`，部署时用 `CORS_ALLOWED_ORIGINS` 覆盖，多个来源用逗号分隔。

- 允许方法：`GET`、`POST`、`PUT`、`PATCH`、`DELETE`、`OPTIONS`
- 允许请求头：`Authorization`、`Content-Type`
- 暴露响应头：`X-Request-Id`、`Content-Disposition`
- 不携带 Cookie（`allowCredentials=false`），认证只靠 Bearer token

本地开发走 Vite 代理、生产走 Nginx 同源反代，正常不会触发跨域；只有前端独立域名直连后端时才需要配置。

### 认证方式

- 协议：JWT，HS256 签名。`sub` 是 userId，payload 里带 `username`、`role`、`iat`、`exp`。
- 默认有效期：`86400` 秒（24 小时），由 `JWT_EXPIRES_IN` 配置。
- 登录响应里的 `expiresIn` 是有效期的秒数。
- 没有 refresh token，也没有服务端登出接口；退出登录只是前端删掉本地 token。
- 修改 `JWT_SECRET` 会让所有已签发 token 立刻失效。

### 数据约定

- 字符集 UTF-8。
- 所有主键、外键 ID 在**响应里是字符串**（防止 JS 大整数精度丢失），例如 `"noteId": "1024"`；请求里传数字或数字字符串都可以。
- 时间字段是 ISO-8601 本地时间字符串，例如 `"2026-12-13T08:20:40"`，不带时区后缀，服务器和数据库统一按 `Asia/Shanghai`。
- 空值：`null` 表示未设置；列表字段没有数据时返回 `[]`，不返回 `null`。

## 2. 统一响应格式

除文件下载外，所有接口（包括错误）都返回同一层 JSON：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {},
  "requestId": "2f1c9d3b-8a8f-4d8e-9f7a-1c2b3d4e5f60"
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `code` | string | 结果码。成功固定 `OK`；失败是 `ErrorCode` 枚举名，如 `PARAM_INVALID`、`UNAUTHORIZED`、`VERSION_CONFLICT` |
| `message` | string | 提示信息。成功是 `"成功"`；失败可直接展示给用户，部分场景会给出更具体的中文原因 |
| `data` | any | 业务数据；失败时固定为 `null` |
| `requestId` | string | 本次请求的追踪号，与响应头 `X-Request-Id` 一致 |

**HTTP 状态码同时表达结果**，不要只看 `code`：

| HTTP | 含义 | 典型 `code` |
|---|---|---|
| 200 | 成功 | `OK` |
| 201 | 创建成功（注册、创建笔记/文件夹/标签、上传文件） | `OK` |
| 400 | 参数或请求格式不合法 | `PARAM_INVALID` |
| 401 | 未登录、token 无效/过期、账号密码错误 | `UNAUTHORIZED`、`AUTH_FAILED` |
| 403 | 已认证但无权限 | `FORBIDDEN` |
| 404 | 资源不存在，或不属于当前用户 | `RESOURCE_NOT_FOUND` |
| 405 | 请求方法不支持 | `METHOD_NOT_ALLOWED` |
| 409 | 唯一性/版本冲突 | `USERNAME_EXISTS`、`NAME_CONFLICT`、`VERSION_CONFLICT`、`CONFLICT` |
| 413 | 上传内容超过大小限制 | `PAYLOAD_TOO_LARGE` |
| 429 | 触发限流或服务繁忙 | `TOO_MANY_REQUESTS` |
| 500 | 服务内部错误 | `INTERNAL_ERROR` |

成功示例（HTTP 200）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": { "items": [], "total": 0, "page": 1 },
  "requestId": "2f1c9d3b-8a8f-4d8e-9f7a-1c2b3d4e5f60"
}
```

失败示例（HTTP 401）：

```json
{
  "code": "UNAUTHORIZED",
  "message": "未登录或登录已过期",
  "data": null,
  "requestId": "2f1c9d3b-8a8f-4d8e-9f7a-1c2b3d4e5f60"
}
```

失败示例（HTTP 400，字段校验）：

```json
{
  "code": "PARAM_INVALID",
  "message": "username: 用户名只能包含字母、数字、下划线，长度 3-50",
  "data": null,
  "requestId": "2f1c9d3b-8a8f-4d8e-9f7a-1c2b3d4e5f60"
}
```

## 3. 接口总览

| # | 方法 | 路径 | 认证 | 成功状态 | 说明 |
|---|---|---|---|---|---|
| 1 | POST | `/api/auth/register` | 否 | 201 | 注册 |
| 2 | POST | `/api/auth/login` | 否 | 200 | 登录，返回 token |
| 3 | GET | `/api/auth/captcha` | 否 | 200 | 获取图像验证码 |
| 4 | GET | `/api/auth/me` | 是 | 200 | 当前登录用户 |
| 5 | GET | `/api/notes` | 是 | 200 | 笔记分页列表/搜索 |
| 6 | POST | `/api/notes` | 是 | 201 | 新建笔记 |
| 7 | GET | `/api/notes/{noteId}` | 是 | 200 | 笔记详情（含标签、双链） |
| 8 | PUT | `/api/notes/{noteId}` | 是 | 200 | 更新笔记（乐观锁） |
| 9 | DELETE | `/api/notes/{noteId}?version=N` | 是 | 200 | 软删除笔记 |
| 10 | GET | `/api/folders` | 是 | 200 | 文件夹列表 |
| 11 | POST | `/api/folders` | 是 | 201 | 新建文件夹 |
| 12 | GET | `/api/tags` | 是 | 200 | 标签列表 |
| 13 | POST | `/api/tags` | 是 | 201 | 新建标签 |
| 14 | GET | `/api/graph` | 是 | 200 | 知识图谱节点与边 |
| 15 | GET | `/api/rag/search?query=&topK=` | 是 | 200 | 语义检索 |
| 16 | GET | `/api/rag/settings` | 是 | 200 | 索引配置与状态统计 |
| 17 | POST | `/api/rag/reindex` | 是 | 200 | 重建当前用户全部索引 |
| 18 | POST | `/api/ai/chat` | 是 | 200 | AI 问答 |
| 19 | GET | `/api/ai/settings` | 是 | 200 | AI 配置（Key 仅掩码）与 Key 来源 |
| 20 | PATCH | `/api/ai/settings` | ADMIN | 200 | 在线修改 AI 配置（立即生效） |
| 21 | DELETE | `/api/ai/settings` | ADMIN | 200 | 清除在线覆盖，恢复环境变量 |
| 22 | POST | `/api/ai/settings/test` | ADMIN | 200 | 测试 AI 服务连接 |
| 23 | GET | `/api/files` | 是 | 200 | 资料列表 |
| 24 | POST | `/api/files` | 是 | 201 | 上传资料（multipart） |
| 25 | GET | `/api/files/{fileId}/download` | 是 | 200 | 下载文件（二进制） |
| 26 | DELETE | `/api/files/{fileId}` | 是 | 200 | 删除资料 |

鉴权规则：未认证访问 `/api/**` 返回 401 `UNAUTHORIZED`；未认证访问非 `/api` 路径同样返回 401；只有 `/api/auth/register`、`/api/auth/login`、`/api/auth/captcha`、`/error` 和 `OPTIONS` 预检是公开的。

## 4. 认证接口

### 4.1 获取验证码

`GET /api/auth/captcha`（公开，`Cache-Control: no-store`）

```bash
curl -s http://localhost:8080/api/auth/captcha
```

成功（HTTP 200）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "captchaId": "9f2b8b3e-1c4d-4e5f-a6b7-...",
    "image": "data:image/png;base64,iVBORw0KGgo..."
  },
  "requestId": "...."
}
```

说明：

- `image` 是 PNG 的 base64 data URI，前端直接作为 `<img src>` 使用；图片内容为 4 位字符，字符集为 `2–9` 与 `A–Z`（已剔除 `0/1/I/L/O` 易混淆字符），输入时大小写不敏感。
- 验证码 5 分钟有效，**一次性**：无论校验成功或失败，`captchaId` 立即作废；登录/注册失败后必须重新获取。
- 答案只存服务端内存，响应里不返回；该接口有按 IP 的获取频率限制（见第 12 节）。

### 4.2 注册

`POST /api/auth/register`（公开）

请求体：

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `username` | string | 是 | 3–50 位，只能字母、数字、下划线；`admin`、`administrator`、`root`、`system`、`support`、`moderator`、`superadmin` 不可用 |
| `password` | string | 是 | 8–64 位；UTF-8 字节数不能超过 72（BCrypt 限制） |
| `captchaId` | string | 是 | `GET /api/auth/captcha` 返回的验证码标识，长度 ≤64 |
| `captchaCode` | string | 是 | 用户输入的验证码，4 位（大小写不敏感） |

```bash
curl -s -X POST http://localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice_2026","password":"passw0rd123","captchaId":"<captchaId>","captchaCode":"9K7A"}'
```

成功（HTTP 201）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": { "userId": "1", "username": "alice_2026", "role": "STUDENT" },
  "requestId": "...."
}
```

失败：

| 场景 | HTTP | code | message |
|---|---|---|---|
| 验证码错误/过期/已用过 | 400 | `CAPTCHA_INVALID` | 验证码错误或已过期 |
| 用户名已存在 | 409 | `USERNAME_EXISTS` | 用户名已存在 |
| 用户名格式不对 | 400 | `PARAM_INVALID` | 具体校验提示 |
| 用户名是保留名 | 400 | `PARAM_INVALID` | 该用户名不可用 |
| 密码长度不对 | 400 | `PARAM_INVALID` | 具体校验提示 |

注意：与登录一样，验证码是一次性的，**任何注册失败（包括用户名冲突）都会作废当前 `captchaId`**，前端在失败后自动重新获取验证码。

### 4.3 登录

`POST /api/auth/login`（公开）

请求体：

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `username` | string | 是 | 3–50 位 |
| `password` | string | 是 | 8–64 位 |
| `captchaId` | string | 是 | `GET /api/auth/captcha` 返回的验证码标识，长度 ≤64 |
| `captchaCode` | string | 是 | 用户输入的验证码，4 位（大小写不敏感） |

```bash
curl -s -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice_2026","password":"passw0rd123","captchaId":"<captchaId>","captchaCode":"9K7A"}'
```

成功（HTTP 200）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "accessToken": "eyJhbGciOiJIUzI1NiJ9....",
    "expiresIn": 86400,
    "user": { "userId": "1", "role": "STUDENT" }
  },
  "requestId": "...."
}
```

注意：登录响应的 `user` 只有 `userId` 和 `role`，没有 `username`；需要用户名时调 `/api/auth/me`。

失败：

| 场景 | HTTP | code | message |
|---|---|---|---|
| 验证码错误/过期/已用过 | 400 | `CAPTCHA_INVALID` | 验证码错误或已过期 |
| 账号不存在或密码错误 | 401 | `AUTH_FAILED` | 账号或密码错误 |
| 登录失败凭据尝试达到上限 | 429 | `TOO_MANY_REQUESTS` | 登录请求过于频繁，请稍后重试 |
| 参数为空/长度不对 | 400 | `PARAM_INVALID` | 具体校验提示 |

注意：验证码是一次性的，**任何登录失败（包括密码错误）都会作废当前 `captchaId`**，前端在失败后自动重新获取验证码。

登录限流顺序：**先校验验证码，再检查限流，再校验账号密码**。验证码错误/过期不消耗登录限流配额；只有账号不存在或密码错误才计数，成功登录不计数。限流为 `IP + 归一化用户名`（trim 后转小写，与数据库大小写不敏感匹配一致）快桶 10 次/分钟与 `归一化用户名`慢桶 50 次/小时，两层同时生效：快桶带用户名，同一校园 NAT 出口下不同用户互不连坐；慢桶按用户名跨 IP 共享，同一账号在 50 个不同 IP 各失败 1 次后，所有 IP 请求该用户名都会被拒。失败路径的判定与计数由 `RateLimitService` 在同一个原子调用中完成，并发下不会超发；验证码仍按来源 IP 30 次/分钟限流。

### 4.4 当前用户

`GET /api/auth/me`

```bash
curl -s http://localhost:8080/api/auth/me \
  -H "Authorization: Bearer $TOKEN"
```

```json
{
  "code": "OK",
  "message": "成功",
  "data": { "userId": "1", "username": "alice_2026", "role": "STUDENT" },
  "requestId": "...."
}
```

token 无效或过期返回 401 `UNAUTHORIZED`。前端每次刷新页面都会先调这个接口恢复登录状态。

## 5. 笔记接口

### 5.1 笔记列表 / 搜索

`GET /api/notes`

| 查询参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `keyword` | string | 否 | 无 | 在标题和正文里模糊匹配，trim 后为空视为不传，最长 100 |
| `folderId` | long | 否 | 无 | 只看某个文件夹；必须是当前用户的文件夹，否则 404 |
| `tagId` | long | 否 | 无 | 只看带某个标签的笔记；必须是当前用户的标签，否则 404 |
| `page` | int | 否 | 1 | 从 1 开始 |
| `pageSize` | int | 否 | 20 | 1–100，越界返回 400 |

```bash
curl -s "http://localhost:8080/api/notes?keyword=%E7%BA%BF%E6%80%A7%E8%A1%A8&page=1&pageSize=20" \
  -H "Authorization: Bearer $TOKEN"
```

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "items": [
      {
        "noteId": "12",
        "title": "线性表",
        "folderId": "3",
        "updatedAt": "2026-12-13T08:20:40",
        "version": 4
      }
    ],
    "total": 1,
    "page": 1
  },
  "requestId": "...."
}
```

排序固定为 `updated_at` 降序、`note_id` 降序。列表项不含正文。

### 5.2 新建笔记

`POST /api/notes`

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `title` | string | 是 | trim 后 1–200 字符 |
| `contentMd` | string | 否 | ≤100000 字符，不传按空串处理 |
| `folderId` | long / null | 否 | null 表示根目录；必须是当前用户的文件夹 |
| `tagIds` | long[] | 否 | 最多 20 个，自动去重；标签必须属于当前用户 |

```bash
curl -s -X POST http://localhost:8080/api/notes \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "title": "线性表",
    "contentMd": "# 线性表\n\n参见 [[顺序表]] 与 [[链式存储|链表]]。",
    "folderId": "3",
    "tagIds": ["1", "2"]
  }'
```

成功（HTTP 201）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "noteId": "12",
    "version": 1,
    "indexStatus": "PENDING",
    "linkWarnings": ["未找到笔记：顺序表"]
  },
  "requestId": "...."
}
```

- `indexStatus` 初始是 `PENDING`，索引完成后变成 `INDEXED`，失败是 `FAILED`。
- `linkWarnings` 是双链解析的非致命提示（目标不存在、标题重名需要加目录），不影响保存成功。
- 限流：每用户 60 次/分钟，超限返回 429 `TOO_MANY_REQUESTS`，提示“创建笔记过于频繁，请稍后再试”。

### 5.3 笔记详情

`GET /api/notes/{noteId}`

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "noteId": "12",
    "title": "线性表",
    "contentMd": "# 线性表\n\n...",
    "folderId": "3",
    "version": 4,
    "indexStatus": "INDEXED",
    "tags": [
      { "tagId": "1", "name": "数据结构" },
      { "tagId": "2", "name": "期末复习" }
    ],
    "outgoingLinks": [
      { "noteId": "15", "title": "链式存储" }
    ],
    "backlinks": [
      { "noteId": "9", "title": "算法复杂度" }
    ]
  },
  "requestId": "...."
}
```

- `backlinks`：哪些笔记引用了本篇，按来源笔记更新时间倒序。
- 笔记不存在、已删除、或不属于当前用户，统一 404 `RESOURCE_NOT_FOUND`。

### 5.4 更新笔记

`PUT /api/notes/{noteId}`

请求体与新建相同，额外要求 `version`（当前版本号，必填，≥1）：

```json
{
  "title": "线性表（更新）",
  "contentMd": "# 线性表\n\n更新后的内容。",
  "folderId": "3",
  "tagIds": ["1"],
  "version": 1
}
```

成功返回新的 `version`（旧版本 +1）、`indexStatus` 重置为 `PENDING`、以及链接警告。

失败：

| 场景 | HTTP | code | 说明 |
|---|---|---|---|
| 版本号与库里不一致 | 409 | `VERSION_CONFLICT` | 别人已经改过，前端应拉最新内容再改 |
| 笔记不存在/不属于当前用户 | 404 | `RESOURCE_NOT_FOUND` | |
| 标题为空、标签过多等 | 400 | `PARAM_INVALID` | |

并发写建议：前端保存时带上当前 `version`，收到 409 后提示“内容已被修改，请刷新”，不要静默覆盖。

### 5.5 删除笔记

`DELETE /api/notes/{noteId}?version=N`

```bash
curl -s -X DELETE "http://localhost:8080/api/notes/12?version=4" \
  -H "Authorization: Bearer $TOKEN"
```

```json
{
  "code": "OK",
  "message": "成功",
  "data": { "deleted": true },
  "requestId": "...."
}
```

- 软删除，不物理删除数据；同时清空该笔记的标签关联和向量分块。
- 必须带 `version`，不传或被 Spring 解析失败返回 400；版本不一致返回 409 `VERSION_CONFLICT`。
- 删除后该笔记不会出现在列表、详情、图谱、检索结果中。

## 6. 文件夹与标签

### 6.1 文件夹列表

`GET /api/folders` → `data.items` 是该用户所有文件夹，按名称升序：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "items": [
      { "folderId": "1", "parentId": null, "name": "数据结构" },
      { "folderId": "3", "parentId": "1", "name": "线性表" }
    ]
  },
  "requestId": "...."
}
```

### 6.2 新建文件夹

`POST /api/folders`

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `name` | string | 是 | trim 后 1–50 字符 |
| `parentId` | long / null | 否 | null 为根目录；必须是当前用户的文件夹；层级最深 5 层 |

成功返回 201 和 `{folderId, parentId, name}`。

失败：同一父目录下重名 → 409 `NAME_CONFLICT`；父目录不存在/不属于当前用户或超过 5 层 → 400/404。

### 6.3 标签列表与创建

- `GET /api/tags` → `{items:[{tagId, name}]}`，按名称升序。
- `POST /api/tags`，请求 `{"name":"数据结构"}`，名称 1–50 字符；同用户重名 → 409 `NAME_CONFLICT`；成功 201 返回 `{tagId, name}`。

文件夹和标签目前都只有创建和列表，没有改名、删除、移动接口。

## 7. 知识图谱

`GET /api/graph`

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "nodes": [
      { "noteId": "1", "title": "线性表", "folderId": "3" },
      { "noteId": "2", "title": "链式存储", "folderId": null }
    ],
    "edges": [
      { "sourceNoteId": "1", "targetNoteId": "2" }
    ]
  },
  "requestId": "...."
}
```

- 节点只包含未删除笔记；边只保留两端都是有效节点的记录。
- 边是有向的：`sourceNoteId` 引用 `targetNoteId`。
- 两篇笔记互相引用时会返回方向相反的两条边；前端用两条分开的曲线渲染，并显示「引用者 → 被引用者」的图例和提示。
- 没有笔记时返回两个空数组。

## 8. RAG 语义检索

### 8.1 检索

`GET /api/rag/search?query=...&topK=5`

| 参数 | 必填 | 约束 |
|---|---|---|
| `query` | 是 | 长度 ≤1000 字符，trim 后不能为空 |
| `topK` | 否 | 1–20，默认 5 |

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "results": [
      {
        "noteId": "12",
        "title": "线性表",
        "heading": "第二章 > 2.1 顺序表",
        "content": "顺序表是用一段地址连续的存储单元依次存储线性表的数据元素……",
        "score": 0.8731
      }
    ]
  },
  "requestId": "...."
}
```

- `score` 是余弦相似度，越大越相关，范围理论上是 -1 到 1。
- 只查询当前用户 `INDEXED` 状态笔记的分块；没有已索引笔记时直接返回 `{"results":[]}`，不调用 embedding、也不查分块表；有已索引笔记但没有命中同样返回空结果。
- 校验顺序：`query` 超过 1000 字符在限流前直接返回 400 `PARAM_INVALID`（不消耗配额）；`topK` 越界、`query` trim 后为空返回 400 `PARAM_INVALID`。
- 限流：每用户 30 次/分钟，超限返回 429 `TOO_MANY_REQUESTS`；每实例全局最多 4 个并发检索，占满时立即返回 429 `TOO_MANY_REQUESTS`（“语义检索服务当前繁忙，请稍后再试”），请求结束后归还名额。
- 存在已索引笔记且 Ollama 不可用时返回 500 `INTERNAL_ERROR`，响应 `message` 只提示“Ollama embedding 服务暂时不可用，请联系管理员检查向量服务配置”，不再包含服务地址；实际地址只记录在服务端 DEBUG 日志（`Ollama embedding request failed against ...`）。没有已索引笔记时不会访问 Ollama。

### 8.2 索引配置与状态

`GET /api/rag/settings`

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "provider": "local",
    "baseUrl": "http://localhost:11434",
    "model": "qwen3-embedding:4b",
    "dimension": 2560,
    "totalNotes": 10,
    "indexedNotes": 8,
    "pendingNotes": 1,
    "processingNotes": 0,
    "failedNotes": 1
  },
  "requestId": "...."
}
```

- `baseUrl`：仅 `ADMIN` 返回真实值；其他登录用户恒为空字符串 `""`，设置页对空值显示“已配置（地址仅管理员可见）”。`provider` / `model` / `dimension` 仍对所有登录用户可见。

### 8.3 重建索引

`POST /api/rag/reindex`，无请求体。

- 把当前用户所有未删除笔记置为 `PENDING`，异步逐篇重建。
- 返回 `{"queued": 10}`，表示提交了多少篇。
- 限流：每用户 5 分钟 1 次，超限 429，提示“重建索引过于频繁，请 5 分钟后再试”。
- 重建依赖 Ollama；Ollama 不可用时笔记会停在 `FAILED`，`/api/rag/settings` 能看到失败数量。

## 9. AI 问答

### 9.1 问答

`POST /api/ai/chat`

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `question` | string | 是 | 1–1000 字符 |
| `topK` | int | 否 | 1–10，默认 5（参与提示词的笔记片段数量） |

```bash
curl -s -X POST http://localhost:8080/api/ai/chat \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"question":"顺序表和链表的区别是什么？","topK":5}'
```

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "answer": "顺序表用连续内存，随机访问快；链表用指针连接，插入删除快 [1][2]。",
    "sources": [
      { "noteId": "12", "title": "线性表", "heading": "第二章 > 2.1 顺序表", "score": 0.8731 },
      { "noteId": "15", "title": "链式存储", "heading": null, "score": 0.8214 }
    ]
  },
  "requestId": "...."
}
```

- 笔记里检索不到相关内容时，不调用大模型，直接返回 `answer: "笔记中没有找到相关内容"`、`sources: []`，HTTP 仍是 200。
- 回答里的 `[1]`、`[2]` 与 `sources` 数组顺序对应。
- 限流：每用户 10 次/分钟；另外服务端全局最多 2 个并发 AI 请求，超过返回 429“AI 服务当前繁忙，请稍后再试”。
- 未配置 Key 返回 500，`message` 为“AI 服务未配置，请在服务端环境变量或设置页中配置 API Key”。
- 大模型超时、限流、认证失败等都会转成 500 `INTERNAL_ERROR`，`message` 是中文原因；这是外部依赖失败，不是请求参数问题。
- 在线配置（或通过校验的草稿地址）返回 3xx 重定向时不会跟随：直接返回 500 `INTERNAL_ERROR`，`message` 为“AI 服务返回了重定向响应（HTTP xxx），已拒绝跟随”，不向 `Location` 目标发送请求，也不回显 `Location`、Key 或内部地址。连接阶段会重新解析并校验公网 IP，DNS 重绑定到内网/元数据地址时请求被拒绝且不建立连接。

### 9.2 AI 配置

`GET /api/ai/settings`

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "provider": "deepseek",
    "baseUrl": "https://api.deepseek.com",
    "model": "deepseek-chat",
    "configured": true,
    "apiKeyMasked": "••••••••",
    "apiKeySource": "runtime",
    "runtimeOverride": true,
    "canEdit": true,
    "updatedAt": "2026-12-22T10:00:00"
  },
  "requestId": "...."
}
```

字段说明：

- `baseUrl`：仅 `ADMIN` 返回真实地址；其他登录用户在 `GET/PATCH/DELETE` 响应中恒为空字符串 `""`（避免泄露内网服务拓扑），页面显示“已配置（地址仅管理员可见）”（未配置时 AI 配置卡片显示“—”）。
- `configured`：当前生效配置是否配置了 Key（在线或环境变量）。
- `apiKeyMasked`：已配置时为固定掩码 `••••••••`，未配置为空串；掩码与真实 Key 无关，接口任何情况下都不返回 Key 本身。
- `apiKeySource`：`runtime`（在线加密配置）/ `environment`（环境变量）/ `none`。
- `runtimeOverride`：是否存在在线覆盖行（`ai_setting` 表有且仅有一行）；`false` 表示完全使用环境变量/默认值。
- `canEdit`：仅当登录用户角色为 `ADMIN` 时为 `true`；其他用户可读不可改。
- `updatedAt`：在线覆盖最近保存时间，无覆盖时为 `null`。

`PATCH /api/ai/settings`（仅 `ADMIN`）

```json
{
  "provider": "deepseek",
  "baseUrl": "https://api.deepseek.com",
  "model": "deepseek-chat",
  "apiKey": "sk-...",
  "clearApiKey": false
}
```

- `provider` 仅支持 `deepseek` / `glm`；`model` 1–100 字符；`apiKey` 1–512 个可见 ASCII 字符。
- `baseUrl` 在**在线配置中只允许公网 HTTPS 地址**：不能带 userinfo、查询参数、片段或 `..` 路径；`localhost`、`*.local`、`*.internal`、回环/私网/链路本地/CGNAT/元数据地址（含解析到这些地址的域名），以及内嵌 IPv4 的 IPv6 过渡前缀 NAT64（`64:ff9b::/96`、`64:ff9b:1::/48`）、6to4（`2002::/16`）、Teredo（`2001::/32`）会被拒绝（400 `PARAM_INVALID`）。本地/Ollama 等内网地址请通过环境变量 `AI_BASE_URL` 配置，该路径不受此限制。
- **Key 与来源绑定**：在线 Key 绑定到保存时的 `baseUrl` 来源（协议 + 主机 + 生效端口）。修改来源时必须在同一请求中填写新的 `apiKey` 或设置 `clearApiKey: true`，否则返回 400 `PARAM_INVALID`；只修改路径、模型等不改变来源的字段时可以留空 `apiKey` 保留原 Key。
- **环境变量 Key 回退限制**：在线覆盖存在但没有在线 Key（或密文解密失败）时，只有当在线 `baseUrl` 与环境变量 `AI_BASE_URL` 同源时才会回退使用环境变量 Key；否则视为未配置（`configured=false`），避免把环境变量 Key 发往被修改过的主机。
- **运行时复核与整体回退**：每次请求解析当前配置（`current()`）都会重新读取在线覆盖并对 `baseUrl` 再执行一次公网 HTTPS 策略校验（防止保存后被改库或 DNS 变化绕过保存时校验）；校验失败时记录 WARN（日志包含地址、绝不包含 Key），并整体回退环境变量配置（provider/baseUrl/model/Key 均取环境变量/默认值，忽略在线覆盖）。
- **连接阶段固定校验 IP 与禁止重定向**：在线覆盖（以及通过公网 HTTPS 策略校验的草稿地址）由 `OpenAiCompatibleChatClient` 在建立连接时用同一 Resolver 再次解析并校验，只使用本次返回且全部为公网地址的 IP 建连（SNI/Host 仍为原域名），缩小校验与连接之间的 DNS 重绑定窗口；所有 AI 请求显式禁用自动重定向，3xx 直接返回明确错误。环境变量配置不走公网地址固定，仍可指向本机服务（但同样不跟随重定向）。
- `clearApiKey: true` 清除在线 Key，且不能与 `apiKey` 同时出现（否则 400）；`apiKey` 留空且不 clear 表示保持已保存在线 Key 不变。
- 保存后立即生效，无需重启；在线覆盖优先于环境变量。返回结构与 `GET` 相同，仍只含掩码。
- 非 `ADMIN` 调用返回 403 `FORBIDDEN`（“仅管理员可以修改 AI 配置”）。

`DELETE /api/ai/settings`（仅 `ADMIN`）：删除在线覆盖（含在线 Key），恢复纯环境变量配置，返回结构与 `GET` 相同。

`POST /api/ai/settings/test`（仅 `ADMIN`）：请求体可带 `provider/baseUrl/model/apiKey` 草稿值，向模型发一次最小请求测试连通性。成功返回 `data: {"ok": true}`；失败返回统一错误结构，`message` 以“连接测试失败：”开头，不包含 Key 或上游响应体。安全规则：

- 请求未传 `apiKey` 时，只能测试当前生效的同一个 `baseUrl`（可用已保存/环境变量 Key），请求里指定其他 `baseUrl` 会返回 400，避免把旧 Key 发往新地址。
- 请求传入 `apiKey` 时，可用它测试草稿 `baseUrl`；草稿 `baseUrl` 同样必须满足公网 HTTPS 策略（拒绝私网/回环/元数据地址及 NAT64/6to4/Teredo 等 IPv6 过渡前缀）。草稿地址通过校验后，连接阶段同样固定公网 IP 且不跟随重定向。

**管理员初始化**：项目没有用户管理界面，`ADMIN` 需直接改库并让该用户重新登录（JWT 中的 role 才会更新）：

```sql
UPDATE `user` SET `role` = 'ADMIN' WHERE `username` = '你的管理员用户名';
```

**Key 加密**：在线 Key 用 AES-256-GCM 加密后存 `ai_setting.api_key_ciphertext`；加密密钥优先取 `AI_SETTINGS_ENCRYPTION_KEY`，未配置时回退 `JWT_SECRET`。更换该密钥后旧密文无法解密，服务端会告警并回退环境变量 Key，需要在设置页重新填写。

## 10. 文件接口

### 10.1 文件列表

`GET /api/files` → `data.items`，按用户自定义的 `sort_order` 升序（排序值越小越靠前），同值按 `file_id` 倒序。新建用户的列表等同于上传时间倒序；用户拖动排序后，顺序会持久化。

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "items": [
      {
        "fileId": "1",
        "name": "线性代数讲义.pdf",
        "contentType": "application/pdf",
        "size": 1048576,
        "createdAt": "2026-12-13T08:20:40"
      }
    ]
  },
  "requestId": "...."
}
```

没有分页，一次返回当前用户全部文件。

### 10.2 上传

`POST /api/files`，`multipart/form-data`，文件字段名固定为 `file`：

```bash
curl -s -X POST http://localhost:8080/api/files \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@./线性代数讲义.pdf"
```

限制：

| 项 | 值 |
|---|---|
| 单文件大小 | 20MB（Spring multipart 上限；单请求 25MB） |
| 扩展名白名单 | `pdf`、`docx`、`txt`、`md`、`png`、`jpg`、`jpeg`、`webp` |
| 每用户文件数 | 100 个（`FILE_MAX_FILE_COUNT`） |
| 每用户总容量 | 500MB（`FILE_MAX_TOTAL_BYTES`，524288000 字节） |
| 上传频率 | 20 次/分钟（每用户），超限 429 `TOO_MANY_REQUESTS` |

上传流程：内容校验在事务外完成，先临时落盘为 `tmp-<storedName>`，再由短事务完成「锁用户行 → 配额校验 → 写元数据 → `ATOMIC_MOVE` 改名为最终文件」；事务未提交（含提交失败或外层回滚）时会清理临时与最终文件，不遗留孤儿文件。`spring.servlet.multipart.location` 应指向有容量限制的卷（multipart 解析在进入 Controller 前就会落盘）。

成功（HTTP 201）返回文件元数据，结构同列表项。

失败分三种情况：

- **文件为空、扩展名不在白名单、用户配额满、文件内容与扩展名不匹配**：400 `PARAM_INVALID`，`message` 写明原因（如“不支持的文件类型”“文件内容与扩展名不匹配”“存储空间已达上限（最多 524288000 字节）”）。上传会按扩展名校验文件头魔数/结构（pdf/docx/png/jpg/jpeg/webp）或要求文本类（txt/md）不含 NUL；服务端按扩展名固定保存并返回 `Content-Type`，不采用客户端声明的值。
- **文件超过 20MB**：在进入 Controller 之前就被 Spring multipart 上限拒绝，`GlobalExceptionHandler` 将其映射为 413 `PAYLOAD_TOO_LARGE`，统一 JSON 的 `message` 为“上传内容超过大小限制”。前端上传前已先做 20MB 校验，正常页面操作不会走到这里。
- **文件超过 25MB**：被 Nginx 的 `client_max_body_size 25m` 直接拒绝，返回 Nginx 的 413，不是统一 JSON。

### 10.3 下载

`GET /api/files/{fileId}/download`，返回二进制流，响应头带 `Content-Type`（按扩展名固定）、`Content-Length`、`Content-Disposition`、`X-Content-Type-Options: nosniff` 与 `Content-Security-Policy: default-src 'none'; sandbox`。

- 需要 Bearer token，所以不能把下载地址直接贴到 `<a href>` 里；前端用 axios 带 token 取 blob 再触发浏览器下载。
- 文件不存在、不属于当前用户、磁盘文件丢失都返回 404 `RESOURCE_NOT_FOUND`。

### 10.4 删除

`DELETE /api/files/{fileId}` → `data: {"deleted": true}`，先删除元数据（事务），提交成功后再删除磁盘文件；物理删除失败只记录告警日志，不影响已提交的元数据删除。

### 10.5 重排

`PUT /api/files/order`，请求体按目标展示顺序提交当前用户的**全部**资料 ID：

```json
{ "fileIds": ["3", "1", "2"] }
```

- 成功返回 `data.items`，顺序与提交顺序一致，并已持久化；之后的列表、刷新都按这个顺序返回。
- `fileIds` 为空、含 `null` 或重复项：400 `PARAM_INVALID`。
- 集合与当前用户资料不一致（缺失、多余的 ID，或包含其他用户的 ID）：409 `CONFLICT`，`message` 为“文件列表已变化，请刷新后重试”，不会更新任何记录。
- 新上传的文件排在最前面；删除文件不重排其他记录，排序值允许留空洞。

## 11. 错误码

错误码定义在 `backend/.../common/ErrorCode.java`，`code` 字段就是枚举名。

| code | HTTP | 默认 message | 常见触发场景 | 排查建议 |
|---|---|---|---|---|
| `PARAM_INVALID` | 400 | 参数不合法 | 字段校验失败、JSON 格式错误、缺参数、`page/pageSize` 越界、文件类型/大小/配额不合法、媒体类型不支持 | 看 `message` 里的字段名；检查 Content-Type 和 JSON 结构 |
| `AUTH_FAILED` | 401 | 账号或密码错误 | 登录时用户不存在或密码错 | 确认账号密码；不区分“用户不存在”是故意的 |
| `CAPTCHA_INVALID` | 400 | 验证码错误或已过期 | 登录/注册的验证码不对、过期或已被使用（一次性） | 重新获取验证码再提交；失败后旧 `captchaId` 必然作废 |
| `UNAUTHORIZED` | 401 | 未登录或登录已过期 | 没带 token、token 过期/签名不对、JWT_SECRET 改过 | 重新登录；检查 `Authorization` 头格式 `Bearer <token>` |
| `FORBIDDEN` | 403 | 没有权限 | 已认证但访问被拒绝的路径 | 检查路径和方法；普通用户没有管理员接口 |
| `RESOURCE_NOT_FOUND` | 404 | 资源不存在 | ID 不存在、资源不属于当前用户、笔记已删除、磁盘文件缺失 | 不要用别的账号的 ID 测试；确认资源没被删 |
| `METHOD_NOT_ALLOWED` | 405 | 请求方法不支持 | 用错 GET/POST/PUT/DELETE | 对照第 3 节接口总览 |
| `USERNAME_EXISTS` | 409 | 用户名已存在 | 注册重名（含并发注册撞唯一索引） | 换用户名 |
| `NAME_CONFLICT` | 409 | 名称已存在 | 同一父目录下文件夹重名、标签重名 | 换名称 |
| `VERSION_CONFLICT` | 409 | 版本冲突 | 更新/删除笔记时版本号不是最新 | 重新拉详情取最新 `version` 再提交 |
| `CONFLICT` | 409 | 冲突 | 409 状态的通用兜底（`/error` 或 `ResponseStatusException` 映射） | 看日志 |
| `PAYLOAD_TOO_LARGE` | 413 | 请求体过大 | 上传文件超过 Spring multipart 上限 | 减小文件到 20MB 以内；前端已提前校验 |
| `TOO_MANY_REQUESTS` | 429 | 请求过于频繁，请稍后重试 | 登录失败凭据超限、注册超限、验证码获取超限、创建笔记 >60 次/分、AI 问答 >10 次/分、检索 >30 次/分或检索并发占满、重建索引 5 分钟内重复、上传 >20 次/分、AI 并发占满 | 等窗口过去；检查是否前端循环调用 |
| `INTERNAL_ERROR` | 500 | 服务器内部错误 | 未预期异常、Ollama 不可用、AI 服务失败/未配 Key、文件磁盘错误 | 拿 `X-Request-Id` 查服务端日志 |

补充说明：

- Spring 的 415（不支持的媒体类型）和 406（不可接受的响应类型）在全局异常处理里统一转成 **400 `PARAM_INVALID`**，不是 415/406。
- 未映射的 `/api/xxx` 在已登录时返回 404 `RESOURCE_NOT_FOUND`；未登录时先被安全链拦成 401。
- 500 响应的 `message` 对 Ollama/AI 故障会给出可操作的中文提示，排查时优先看它和日志里的 requestId。

## 12. 限流与配额

| 操作 | 限制 | 维度 | 超限响应 |
|---|---|---|---|
| 登录失败凭据 | 快桶 10 次/分钟；慢桶 50 次/小时 | 快桶：每来源 IP + 归一化用户名（trim + 小写）；慢桶：每归一化用户名（跨 IP 共享）；仅账号/密码失败计数，同一原子调用判定并计数 | 429“登录请求过于频繁，请稍后重试” |
| 创建笔记 | 60 次/分钟 | 每用户 | 429“创建笔记过于频繁，请稍后再试” |
| 注册 | 10 次/小时 | 每来源 IP | 429“注册请求过于频繁，请稍后重试” |
| 获取验证码 | 30 次/分钟 | 每来源 IP | 429“验证码请求过于频繁，请稍后重试” |
| AI 问答 | 10 次/分钟 | 每用户 | 429“AI 问答请求过于频繁，请稍后再试” |
| 语义检索 | 30 次/分钟 | 每用户 | 429“检索请求过于频繁，请稍后再试” |
| 语义检索并发 | 4 个同时进行 | 每实例全局 | 429“语义检索服务当前繁忙，请稍后再试” |
| 重建索引 | 1 次/5 分钟 | 每用户 | 429“重建索引过于频繁，请 5 分钟后再试” |
| AI 并发 | 2 个同时进行 | 每实例全局 | 429“AI 服务当前繁忙，请稍后再试” |
| 上传文件 | 20 次/分钟 | 每用户 | 429“上传过于频繁，请稍后再试” |
| 文件 | 100 个 / 500MB | 每用户；上传在短事务内先对 `user` 行加 `FOR UPDATE` 再计数，同一用户的并发上传串行校验，不会同时越过上限；大文件校验与临时落盘在事务外完成 | 400 `PARAM_INVALID` |
| 笔记标签 | 20 个 | 每篇笔记 | 400 `PARAM_INVALID` |

限流是内存固定窗口计数，**只在单实例内有效**，重启后清零；多实例部署时会各自计数。计数容器按 Action 分区，每个分区最多保留 10000 个窗口 key（总上限为 Action 种类数 × 10000）；`LOGIN` / `LOGIN_NAME` / `REGISTER` 等认证 Action 分区满表时 fail-closed：不淘汰已有窗口，新 key 直接按超限处理，其余 Action 超出上限时淘汰最久未使用的条目；每 60 秒惰性清理过期窗口；验证码校验不通过不会写入登录限流计数。

验证码与注册按来源 IP 限流，登录快桶按来源 IP + 归一化用户名、登录慢桶按归一化用户名限流；IP 来源解析规则：只有当 TCP 对端地址命中 `TRUSTED_PROXIES`（`app.trusted-proxies`）配置的受信代理时才读取代理头，此时取 `X-Forwarded-For` 最右侧的非受信条目（没有 XFF 时用 `X-Real-IP`）；其余情况一律使用 TCP 对端地址。因此直连后端或在受信代理之外伪造 `X-Forwarded-For` / `X-Real-IP` 都不会改变限流 key。compose 部署默认把前端 Nginx 容器所在网段设为受信代理，见 `deploy/README.md`。

## 13. 字段约束汇总

| 对象 | 字段 | 规则 |
|---|---|---|
| 用户名 | `username` | 3–50 位，`[A-Za-z0-9_]`；数据库排序规则不区分大小写，`Alice` 与 `alice` 视为同名；保留名按小写拦截 |
| 密码 | `password` | 8–64 位，UTF-8 字节数 ≤72 |
| 笔记 | `title` | trim 后 1–200 字符 |
| 笔记 | `contentMd` | ≤100000 字符 |
| 笔记 | `tagIds` | ≤20 个 |
| 笔记列表 | `keyword` | ≤100 字符；`pageSize` 1–100 |
| 文件夹 | `name` | trim 后 1–50 字符；层级 ≤5 |
| 标签 | `name` | trim 后 1–50 字符 |
| 检索 | `query` | 长度 ≤1000 字符，trim 后非空；`topK` 1–20 |
| AI | `question` | 1–1000 字符；`topK` 1–10 |
| 文件 | 单文件 | ≤20MB；扩展名白名单；用户上限 100 个 / 500MB |
| 双链 | `[[...]]` 内容 | 1–300 字符，不含换行；支持 `文件夹/标题`、`标题\|别名`、`标题#锚点` |

## 14. 接口变更约定

1. 已有字段不改名、不改类型；需要新增字段时只加不改，前端忽略未知字段。
2. 新增错误码必须同步 `ErrorCode` 和本文第 11 节。
3. 破坏性变更（改路径、改语义、删字段）要升版本或在 PR 里写清迁移方案，并通知前端。
4. 本文示例里的 ID、token、文件名都是示意值，不要拿去调用生产环境。
