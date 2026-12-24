# 云服务器部署指南（Docker Compose）

面向 Ubuntu 云服务器，单机部署前端、后端与 MySQL。当前方案**不包含 Ollama**，因此 RAG 语义检索、索引和 AI 问答暂不可用，笔记、文件夹、标签、双链、图谱、资料上传功能正常。

## 架构

```text
浏览器
  │  http://<公网IP>:80
  ▼
frontend（Nginx）
  ├── /             → Vue 静态文件
  └── /api/         → backend:8080
                          │
                          ▼
                      mysql:3306
```

- 只暴露 `80` 端口；MySQL 和后端仅在 Docker 内部网络可达。
- MySQL 数据存于 `campus-notes_mysql_data`，上传文件存于 `campus-notes_uploads`。
- 后端启动时 Flyway 自动执行数据库迁移。

## 前置条件

- Ubuntu 22.04 / 24.04，建议 **2 核 4G 内存、40G 磁盘**（前端构建较吃内存，2G 可能 OOM）。
- 云厂商安全组放行 `22`（SSH）和 `80`（HTTP）。
- 服务器可访问 Docker Hub、Maven Central 和 npm registry。

## 1. 安装 Docker

```bash
sudo apt update
sudo apt install -y ca-certificates curl gnupg
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg \
  | sudo gpg --dearmor -o /etc/apt/keyrings/docker.gpg
sudo chmod a+r /etc/apt/keyrings/docker.gpg

echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] \
https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker "$USER"
newgrp docker
docker compose version
```

## 2. 拉取代码

```bash
cd ~
git clone https://github.com/Suran-g/campus-notes-rag.git
cd campus-notes-rag/deploy
```

如果仓库是私有的，先在服务器生成 SSH key 并添加 Deploy Key，再改用 SSH 地址克隆。

## 3. 配置环境变量

```bash
cd ~/campus-notes-rag/deploy
cp env.production.example .env
chmod 600 .env
```

生成随机密钥：

```bash
openssl rand -base64 24   # 用作 MYSQL_ROOT_PASSWORD
openssl rand -base64 24   # 用作 MYSQL_PASSWORD
openssl rand -base64 48   # 用作 JWT_SECRET
openssl rand -base64 48   # 用作 AI_SETTINGS_ENCRYPTION_KEY（可选）
```

编辑 `.env`，至少修改：

```ini
MYSQL_ROOT_PASSWORD=<上一步生成>
MYSQL_PASSWORD=<上一步生成>
JWT_SECRET=<上一步生成，至少 32 字节>
AI_SETTINGS_ENCRYPTION_KEY=<可选，随机值，不要与 JWT_SECRET 相同>
CORS_ALLOWED_ORIGINS=http://<公网IP>
HTTP_PORT=80
```

说明：

- `JWT_SECRET` 为空或使用占位值时后端会拒绝启动。
- `AI_SETTINGS_ENCRYPTION_KEY` 由 Compose 转发给后端，用于加密后台保存的 AI Key；应设置为与 `JWT_SECRET` 不同的随机值，留空则回退为 `JWT_SECRET`。
- 不填 AI Key 也能正常使用笔记、图谱和资料功能；AI 问答依赖 RAG，本轮不会工作。
- `deploy/.env` 已被 `.gitignore` 忽略，不要提交。

## 4. 构建并启动

```bash
docker compose up -d --build
docker compose ps
```

首次构建需要下载依赖，通常 5～10 分钟。确认 `mysql` 为 `healthy`、`backend` 和 `frontend` 为 `Up`。

查看日志：

```bash
docker compose logs -f backend
docker compose logs -f frontend
docker compose logs -f mysql
```

## 5. 验证

```bash
# 应返回 401 和 JSON（说明 Nginx 已把 /api 转发到后端）
curl -i http://127.0.0.1/api/auth/me

# 应返回前端首页
curl -I http://127.0.0.1/
```

浏览器打开 `http://<公网IP>`，注册账号并登录。

## 6. 更新版本

```bash
cd ~/campus-notes-rag
git pull

cd deploy
# 建议先备份数据库和上传文件（见下一节）
docker compose up -d --build
docker image prune -f
```

Flyway 会在后端启动时自动执行新增迁移；升级前务必备份。

## 7. 备份与恢复

创建备份目录：

```bash
cd ~/campus-notes-rag/deploy
mkdir -p backups
```

备份数据库：

```bash
docker compose exec -T mysql sh -c \
  'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction campus_notes' \
  > "backups/db-$(date +%F).sql"
```

备份上传文件（卷名由 Compose 项目名 `campus-notes` 决定）：

```bash
docker volume ls | grep uploads
docker run --rm \
  -v campus-notes_uploads:/data \
  -v "$PWD/backups":/backup \
  alpine tar czf "/backup/uploads-$(date +%F).tgz" -C /data .
```

恢复时先停止后端，避免写入冲突：

```bash
docker compose stop backend

docker compose exec -T mysql sh -c \
  'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD" campus_notes' \
  < backups/db-2026-12-08.sql

docker run --rm \
  -v campus-notes_uploads:/data \
  -v "$PWD/backups":/backup \
  alpine sh -c 'cd /data && tar xzf /backup/uploads-2026-12-08.tgz'

docker compose start backend
```

建议用 cron 每日备份，并把 `backups/` 同步到对象存储或另一台机器。

## 8. 防火墙

```bash
sudo ufw allow OpenSSH
sudo ufw allow 80/tcp
sudo ufw enable
sudo ufw status
```

云厂商安全组也要放行 `22`、`80`。

## 9. 可选：启用 HTTPS

当前只有 IP，无法申请 Let's Encrypt 证书。有域名后可以：

- 用 Caddy 反向代理到本机 `80`，自动签发证书；或
- 用 Nginx + certbot 管理证书。

把域名解析到服务器，安全组补开 `443`，并将 `.env` 中 `CORS_ALLOWED_ORIGINS` 改为 `https://你的域名`。

## 10. 可选：恢复 RAG

本方案未部署 Ollama。后续启用需要：

1. 增加 Ollama 服务（CPU 或 GPU），并拉取 `qwen3-embedding:4b`。
2. 将后端 `application.yml` 中写死的 `embedding.base-url` 改为环境变量（目前是 `http://localhost:11434`），让容器能访问 Ollama。
3. 重新构建后端并进入“索引设置”页重建索引。

在完成以上步骤前，RAG 检索、索引和 AI 问答会提示服务不可用，属预期行为。

## 常见问题

| 现象 | 排查 |
|---|---|
| `port is already allocated` | 80 端口被占用：把 `.env` 的 `HTTP_PORT` 改为 `8080`，安全组放行对应端口，访问 `http://IP:8080` |
| 后端反复重启 | `docker compose logs backend`；常见原因是 `JWT_SECRET` 未设置或少于 32 字节 |
| 页面 502 | 后端尚未启动完成或启动失败，先看后端日志 |
| 上传返回 413 | 单文件超过 20MB；Nginx 已放宽到 25MB，如需更大同时调整后端 `FILE_MAX_*` 与 `client_max_body_size` |
| 构建时内存不足 | 增加 swap 或升级到 4G 内存；也可在本地构建镜像后推送到镜像仓库 |
| MySQL 首次启动慢 | 初始化数据目录需要 30 秒左右，等待 healthcheck 变绿 |
| 拉取镜像慢 | 配置 Docker 镜像加速或使用云厂商容器镜像服务 |

## 安全提示

- 目前是 HTTP，仅适合测试或短期使用；长期对外请配置域名与 HTTPS。
- 不要提交 `deploy/.env`，不要复用开发环境的数据库密码和 JWT 密钥。
- 只暴露 `80/443`，不要给 MySQL（3306）或后端（8080）映射宿主机端口。
- 定期备份 MySQL 数据和 `uploads` 卷。
