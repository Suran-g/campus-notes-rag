# 05 构建、部署与运维

本文说明怎么打包、怎么发到服务器、发布前后检查什么、出问题怎么回滚。生产部署的原始步骤在 [../deploy/README.md](../deploy/README.md)，这里不重复全部命令，只写摘要、补充和排障。

## 1. 部署形态

```text
浏览器
  │ http://<公网IP>:80
  ▼
frontend 容器（Nginx）
  ├── /             → Vue 静态文件（SPA，回退 index.html）
  └── /api/         → http://backend:8080
                          │
                          ▼
                     backend 容器（Spring Boot）
                          │
                          ▼
                     mysql 容器（MySQL 8）
```

- 平台：Ubuntu 22.04 / 24.04，Docker + Docker Compose v2。
- 资源：建议 2 核 4G 内存、40G 磁盘起步。前端构建吃内存，2G 机器可能在 `npm run build` 阶段 OOM。
- 网络：只映射前端 80（可用 `HTTP_PORT` 改）；MySQL 8080/3306 不映射宿主机。
- 数据卷：`campus-notes_mysql_data`（MySQL 数据）、`campus-notes_uploads`（上传文件）。
- 单实例：后端没有集群能力，发布期间有短暂停机；不能滚动升级。
- 生产方案不包含 Ollama，所以语义检索、索引、AI 问答在现方案下不可用；需要时按 `deploy/README.md` 第 10 节补。

## 2. 构建与打包

### 2.1 后端 jar

```bash
cd backend
./mvnw clean package
```

- 产物：`backend/target/campus-notes-0.0.1-SNAPSHOT.jar`。
- 单元测试不连库，集成测试连本机 MySQL 的 `campus_notes_test`；没准备测试库时 `./mvnw package` 会失败。
- 只打包不跑测试：`./mvnw clean package -DskipTests`（本地应急用；CI 和正式发布必须跑测试）。
- 运行：

```bash
java -jar target/campus-notes-0.0.1-SNAPSHOT.jar
```

启动时读取工作目录下的 `.env` / `../.env`，所以要么在 `backend/` 目录运行，要么把 `.env` 放到 jar 同目录。

### 2.2 前端静态文件

```bash
cd frontend
npm ci
npm run build
```

- 产物在 `frontend/dist/`，部署时只需要这个目录和 `nginx.conf`。
- `npm run build` 会先做 `vue-tsc` 类型检查，类型错误会直接失败；CI 也会跑同样的检查。

### 2.3 Docker 镜像

| 镜像 | 构建方式 | 运行方式 |
|---|---|---|
| backend | 多阶段：`maven:3.9-eclipse-temurin-21` 构建 → `eclipse-temurin:21-jre` 运行 | 非 root 用户 `app`，`java -jar app.jar`，暴露 8080 |
| frontend | 多阶段：`node:24-alpine` 构建 → `nginx:stable-alpine` | 暴露 80，反代 `/api` 到 `backend:8080` |

Nginx 关键配置（`frontend/nginx.conf`）：

- `client_max_body_size 25m`：比后端单文件 20MB 留了 multipart 开销。
- `proxy_read_timeout 180s`：AI 请求后端最长等 120 秒，代理留了余量。
- `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for`：后端按 `TRUSTED_PROXIES`（默认 compose 网段 `172.30.0.0/24`）判断请求是否来自这个 Nginx，是才采信该头解析真实客户端 IP 做限流；换网段时 `DOCKER_SUBNET` 与 `TRUSTED_PROXIES` 必须一起改。
- `/assets/` 缓存 30 天、`index.html` 禁止缓存，保证发版后立即生效。
- `try_files $uri $uri/ /index.html`：前端路由刷新不 404。

Compose 构建命令：

```bash
cd deploy
docker compose build
docker compose up -d
```

## 3. CI

仓库有两个 GitHub Actions 工作流，只做检查，不自动部署。

### 后端（`.github/workflows/backend-ci.yml`）

- 触发：push/PR 到 `main`，且改动 `backend/**`。
- 环境：Ubuntu、Temurin JDK 21、MySQL 8.0 service（库 `campus_notes_test`）。
- 步骤：checkout → setup-java（Maven 缓存）→ `./mvnw -B test`。
- 同一分支的旧任务会被取消（concurrency）。

### 前端（`.github/workflows/frontend-ci.yml`）

- 触发：push/PR 到 `main`，且改动 `frontend/**`。
- 环境：Node 24、npm 缓存。
- 步骤：`npm ci --no-audit --no-fund` → `npm run type-check` → `npm run test:unit` → `npm run build-only`。

### CI 不覆盖的内容

- 不跑 `deploy` 目录的 Compose，不做镜像构建和推送。
- 不做依赖漏洞扫描、代码扫描、端到端测试。
- 没有 CD：发布靠人工在服务器上 `git pull + docker compose up -d --build`。

## 4. 首次部署

命令细节以 [../deploy/README.md](../deploy/README.md) 为准，流程如下：

1. **装 Docker**：安装 docker-ce、compose 插件，当前用户加入 `docker` 组。
2. **拉代码**：`git clone https://github.com/Suran-g/campus-notes-rag.git`，进入 `deploy/`。
3. **准备配置**：

   ```bash
   cp env.production.example .env
   chmod 600 .env
   ```

   生成并填写：

   ```bash
   openssl rand -base64 24   # MYSQL_ROOT_PASSWORD
   openssl rand -base64 24   # MYSQL_PASSWORD
   openssl rand -base64 48   # JWT_SECRET
   ```

   `CORS_ALLOWED_ORIGINS` 填用户浏览器实际访问的地址，例如 `http://203.0.113.10`。

4. **构建启动**：

   ```bash
   docker compose up -d --build
   docker compose ps
   ```

   等 `mysql` 变成 `healthy`，`backend`、`frontend` 是 `Up`。首次构建 5–10 分钟。

5. **验证**：

   ```bash
   curl -i http://127.0.0.1/api/auth/me     # 期望 401 + JSON
   curl -I http://127.0.0.1/                # 期望 200
   ```

   浏览器打开地址，注册账号并登录，建一篇笔记。

6. **防火墙**：安全组和 `ufw` 只放行 22、80（需要 HTTPS 再放 443）。MySQL 和 8080 不要开放。

## 5. 版本升级

```bash
cd ~/campus-notes-rag
git pull

# 1. 备份数据库和 uploads（见第 9 节）
# 2. 构建并重启
cd deploy
docker compose up -d --build

# 3. 验证
docker compose ps
docker compose logs -f backend   # 看 Flyway 是否执行成功、是否 Started
```

- 升级有停机时间（容器重建，后端重启），安排在低峰期。
- Flyway 在后端启动时自动执行新迁移；升级前必须备份，见第 9 节。
- 构建完成后可以 `docker image prune -f` 清理旧镜像，但**回滚前不要清理**，或者先给当前版本打 tag。
- 建议每次发布前在 git 上打 tag（当前仓库没有 tag 约定，回滚只能靠 commit hash），例如：

  ```bash
  git tag -a v2026.12.13 -m "release 2026-12-13"
  git push origin v2026.12.13
  ```

## 6. JVM 与容器资源参数

后端镜像的启动命令是固定的 `java -jar app.jar`，没有内置 JVM 参数。要调 JVM 参数，用 `JAVA_TOOL_OPTIONS` 环境变量（JVM 会自动读取）：

```yaml
# deploy/docker-compose.yml 的 backend.environment 追加
JAVA_TOOL_OPTIONS: >-
  -Xms256m
  -Xmx512m
  -XX:+HeapDumpOnOutOfMemoryError
  -XX:HeapDumpPath=/app/heapdump.hprof
  -Xlog:gc*:file=/app/gc.log:time,uptime:filecount=3,filesize=5M
```

注意：

- 容器内存限制必须大于“堆 + Metaspace + 线程栈 + 直接内存”，否则会被 OOM Killer 杀掉。`-Xmx512m` 时容器限制建议 ≥1G。
- 当前 `deploy/docker-compose.yml` 没有给 backend 设置内存限制；2C4G 机器建议给 backend 1–1.5G，给 MySQL 1G 左右，给前端 Nginx 128M 即可。
- 在 Compose 里可以用 `mem_limit` 或 `deploy.resources.limits`（后者需要 Swarm 语义，单机 Compose 用 `mem_limit` 更直接）。
- 堆 dump 和 GC 日志写在 `/app`，该目录属主是 `app` 用户，容器内可写；但重启容器会丢，需要的话挂卷。
- 不要用 `docker compose run backend -Xmx...` 传 JVM 参数，那个位置会被当成应用参数，不是 JVM 参数。

## 7. 日志

### 日志去哪了

- 应用只输出到标准输出，没有独立的日志文件，也没有 `logback-spring.xml`。
- Docker 用 `json-file` 驱动收集，每个服务 10MB × 3 个文件轮转（`deploy/docker-compose.yml` 的 `x-logging`），超过就丢旧日志。
- 查看：

  ```bash
  docker compose logs -f --tail=200 backend
  docker compose logs --since=10m backend | grep -i error
  ```

- 前端 Nginx 访问日志也在容器标准输出里。

### requestId 与排障

- 每个响应头都有 `X-Request-Id`，错误响应体里也有 `requestId`。
- 服务端异常日志会打印这个值（`GlobalExceptionHandler` 里显式记录），但默认日志格式不包含 MDC，所以普通业务日志不会自动带 `requestId`。
- 如果希望每行都带，可以在 `application.yml` 加：

  ```yaml
  logging:
    pattern:
      console: "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%X{requestId}] %logger{36} - %msg%n"
  ```

  加完重启容器生效。代价是日志会变长，按需启用。

### 日志级别

默认 INFO。临时排查可以设环境变量（Spring 宽松绑定）：

```yaml
LOGGING_LEVEL_COM_CAMPUS_NOTES: DEBUG
LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY: DEBUG
```

排查完记得改回 INFO，DEBUG 日志量和磁盘占用都大。

### 重点关注日志

| 关键字 | 含义 | 处理 |
|---|---|---|
| `Started CampusNotesApplication` | 后端启动成功 | — |
| `Flyway` / `Migrating schema` | 迁移执行 | 失败看下一行异常，别强行重启 |
| `Ollama embedding 请求失败` | Ollama 不可达 | 启动 Ollama 或确认地址 |
| `Embedding/index preparation failed` | 某篇笔记索引失败 | 看异常，修好后重建索引 |
| `Chunk persistence failed` | 分块落库失败 | 看数据库状态和版本条件 |
| `Unexpected exception, requestId=` | 未预期 500 | 用 requestId 关联用户操作 |
| `AI 服务` 相关中文 message | 上游 AI 故障 | 看是 Key、限流还是超时 |

## 8. 健康检查与监控告警

### 现状

- 没有 Actuator，没有 `/actuator/health`，没有 Prometheus 指标，没有链路追踪。
- Compose 里只有 MySQL 配了 healthcheck；backend 和 frontend 没有。
- 可用的健康判断手段只有：容器状态、日志、端口探测、业务接口。

### 建议的最小检查

| 检查项 | 方法 | 期望 |
|---|---|---|
| 容器状态 | `docker compose ps` | 三个服务 `Up`，mysql `healthy` |
| 后端存活 | `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1/api/auth/me` | 返回 `401` |
| 前端存活 | `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1/` | 返回 `200` |
| 磁盘 | `df -h`，重点看 `/var/lib/docker` | 使用率 <80% |
| 内存 | `free -m`、`docker stats --no-stream` | 无持续 swap、无容器反复重启 |
| 数据库 | `docker compose exec mysql mysqladmin ping ...` | `mysqld is alive` |

可选：给 backend 加一个只探端口的 healthcheck（JRE 镜像通常不带 curl/wget，示例用 bash 的 `/dev/tcp` 探端口；镜像基于 Ubuntu，自带 bash）：

```yaml
backend:
  healthcheck:
    test: ["CMD-SHELL", "bash -c '</dev/tcp/127.0.0.1/8080'"]
    interval: 30s
    timeout: 5s
    retries: 3
    start_period: 60s
```

这只是端口探测，进程卡死但端口还在时仍会判活；真正的健康检查需要加 Actuator 或自定义健康接口。

### 建议的告警项

没有监控系统时，至少用云厂商的拨测或简单脚本覆盖：

1. `http://<IP>/` 连续 2 次非 200：前端或后端挂了。
2. `http://<IP>/api/auth/me` 不是 401：后端异常（正常未登录就是 401）。
3. 容器重启次数增长：`docker inspect -f '{{.RestartCount}}' <container>`。
4. 磁盘 >80%、内存 >90%。
5. 日志里 5xx 或 `Unexpected exception` 突增。
6. 索引失败堆积：`SELECT COUNT(*) FROM note WHERE index_status='FAILED' AND is_deleted=0;`
7. 备份任务失败。

如果后续要正式监控，优先加 `spring-boot-starter-actuator` 暴露 `health`、`metrics`，再接 Prometheus/Grafana；这是代码改动，不是配置开关。

## 9. 备份与恢复

生产必须同时备份数据库和上传文件，两者配套。完整命令见 [../deploy/README.md](../deploy/README.md) 第 7 节，摘要：

```bash
cd ~/campus-notes-rag/deploy
mkdir -p backups

# 数据库
docker compose exec -T mysql sh -c \
  'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction campus_notes' \
  > "backups/db-$(date +%F).sql"

# 上传文件（卷名由 Compose 项目名决定）
docker run --rm \
  -v campus-notes_uploads:/data \
  -v "$PWD/backups":/backup \
  alpine tar czf "/backup/uploads-$(date +%F).tgz" -C /data .
```

建议：

- 每天凌晨跑一次，保留 7–30 天，并定期恢复到测试环境验证备份可用。
- 备份文件同步到对象存储或另一台机器，别和数据库放同一块盘。
- 恢复时先停 backend，再依次恢复数据库和 uploads，最后启动 backend。
- 恢复旧库后，如果当前代码的 Flyway 版本比备份里的高，启动时会校验失败；要么用对应版本的代码启动，要么补迁移记录。生产回滚要按第 10 节的顺序做。

## 10. 回滚与应急预案

### 代码回滚

```bash
cd ~/campus-notes-rag

# 回到上一个发布版本（用 tag 或 commit）
git checkout v2026.12.12        # 或 git checkout <commit>
cd deploy
docker compose up -d --build
```

- 当前镜像名由 Compose 自动生成，没有推到镜像仓库，回滚只能重新构建。
- 构建前确认 `.env` 和数据库结构兼容；如果是“新代码 + 旧数据库”的回滚，注意新代码依赖的新列可能已存在，旧代码不认识新列没关系，但如果新迁移改过旧列就会出问题。
- 回滚后检查 `docker compose logs backend` 里的 Flyway 校验和启动日志。

### 数据库回滚

Flyway 没有自动 down 脚本，数据库回滚只有两条路：

1. **恢复备份**：停 backend → `mysql < backups/db-xxx.sql` → 恢复 uploads → 启 backend。会丢失备份点之后的数据。
2. **写反向迁移**：新增一个 `V<n>__revert_xxx.sql` 把结构改回去，跟着代码一起发布。适合可逆的小改动，不适合删数据。

因此改表要遵守 [03-database.md](03-database.md) 的 expand-contract 规则，尽量让新旧代码都能跑在同一个库结构上，避免必须回滚数据库。

### 配置回滚

把 `deploy/.env` 恢复成发布前备份的版本，`docker compose up -d` 重建容器。改 `JWT_SECRET` 会导致全员重新登录，回滚时要评估这个影响。

### 常见故障处理

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 页面 502 | backend 没起来、启动失败、容器退出 | `docker compose ps`、`docker compose logs backend`，常见是 JWT_SECRET 缺失/太短、数据库连不上 |
| 后端反复重启 | 配置错误、数据库不可用、Flyway 校验失败 | 看日志第一段异常；修 `.env` 或库结构后重启 |
| 登录全部 401 | `JWT_SECRET` 被改过、系统时间不对 | 确认密钥没变；检查服务器时间同步 |
| AI 问答全部 500 | Key 未配/失效、上游限流、超时 | 看 `message` 和日志；确认 `AI_*` 配置与 Key 额度 |
| 检索全部 500 | Ollama 没起或地址不通（生产方案本来就没 Ollama） | 本机启动 Ollama；生产按需补服务 |
| 上传返回 413 | 文件超过 Nginx 的 25MB | 调大 `nginx.conf` 的 `client_max_body_size`，并同步调大 `spring.servlet.multipart.max-file-size` 和 `file.max-size-bytes`；注意 20–25MB 的文件当前由后端 multipart 拒绝，返回 500 而不是 413 |
| 磁盘满 | 上传文件或 MySQL 数据增长 | 清旧备份/旧镜像；扩容磁盘；检查 `uploads` 异常大文件 |
| 所有用户登录/验证码很快触发 429 | 后端没把 Nginx 识别为受信代理，所有请求都按同一个对端 IP 限流 | 确认 `TRUSTED_PROXIES` 覆盖 frontend 容器所在网段（与 `DOCKER_SUBNET` 一致） |
| MySQL 起不来 | 数据目录权限、密码变更、磁盘满 | 看 `docker compose logs mysql`；需要时从备份恢复 |
| 80 端口被占用 | 其他 Web 服务 | 改 `HTTP_PORT` 并放行对应端口 |
| 页面打开发布后还是旧版 | 浏览器缓存、Nginx 缓存 | `index.html` 已设 `no-store`；确认 `docker compose up -d --build` 重建了 frontend |

### 降级手段

项目没有功能开关（没有 `feature.xxx.enabled` 这类配置），不能单独关掉 AI 或检索。可行的降级方式：

- **入口层拦截**：在 Nginx 对 `/api/ai/`、`/api/rag/` 返回 503 或维护页，其他功能不受影响。
- **停掉外部依赖**：Ollama 不启动时，笔记、文件夹、标签、双链、图谱、资料仍可用；AI 未配 Key 时问答返回明确提示。
- **整体维护**：停 backend 容器，Nginx 返回 502；建议改成返回维护页，避免用户看到裸错误。

如果要长期支持灰度/开关，需要引入配置中心或至少增加应用级开关配置，这属于功能改造。

## 11. 安全上线检查清单

发布前逐项确认：

- [ ] 已配置 HTTPS（域名 + 证书），或明确知道当前是 HTTP 仅限测试。
- [ ] 安全组/防火墙只放行 22、80、443；MySQL 3306、后端 8080 不对公网暴露。
- [ ] `deploy/.env` 权限 600，`JWT_SECRET` 是随机值且 ≥32 字节，不是示例占位。
- [ ] 数据库密码、JWT 密钥、AI Key 各环境独立，没有复用开发环境的值。
- [ ] `CORS_ALLOWED_ORIGINS` 是实际访问地址，不是 `*`，也不残留 `localhost`。
- [ ] `.env`、备份文件、上传文件没有进 git；仓库里没有真实密钥。
- [ ] 备份任务已配置，最近一次备份可恢复。
- [ ] `npm audit` 的已知漏洞已评估；没有直接忽略高危项。
- [ ] 日志级别是 INFO，日志里没有打印 token、密码、Key。
- [ ] AI Key 有额度上限/告警，避免被刷。
- [ ] 发布后验证：首页 200、未登录接口 401、注册登录、建笔记、上传下载、图谱、检索（如启用）。

## 12. 容量与扩容

- 单用户数据量估算：笔记正文 ≤100000 字符/篇；每篇最多 200 个向量块，约 6–10MB；文件上限 500MB/用户。用户多时磁盘主要被 `note_chunk` 和 `uploads` 占用。
- 垂直扩容优先：加内存、加磁盘、调大 JVM 堆和连接池；单机 2C4G 支撑课程项目规模没问题。
- 水平扩容前必须解决：内存限流不共享、索引任务不跨实例、上传文件在本地磁盘、线程池各自为政。没有这些改造前不要起多个 backend 副本。
- 数据库先看慢查询和索引，再考虑加缓存；当前项目没有缓存层，加 Redis 属于新架构，不是配置开关。

## 13. 发布检查清单

发布前：

- [ ] CI 通过（后端测试、前端类型检查/测试/构建）。
- [ ] 已备份数据库和 uploads，并记录备份文件名。
- [ ] 已确认本次改动是否包含数据库迁移；包含则确认迁移可在旧数据上执行。
- [ ] 已确认 `.env` 变更项，准备好回滚用的旧配置。
- [ ] 已打 tag 或记录当前 commit。

发布后：

- [ ] `docker compose ps` 三个服务正常，mysql `healthy`。
- [ ] 后端日志出现 `Started CampusNotesApplication`，Flyway 无报错。
- [ ] 首页 200、`/api/auth/me` 401、注册登录、建笔记、上传下载正常。
- [ ] 需要 RAG 的环境再验证检索和 AI 问答。
- [ ] 观察 10–15 分钟日志和资源占用，无异常再结束发布。
