# 部署文档

一键部署广告播控平台：Go 后端 + PostgreSQL + Nginx（Vue 后台 + 素材下载）。

> **MQTT 不内置**：本项目不打包 broker，直接连接你已有的 MQTT 服务（支持云 MQTT）。
> 部署后在后台「系统配置 → MQTT 配置」填写地址、端口、账号密码，保存即生效。

## 1. 前置要求

- Docker + Docker Compose
- 开放端口：80（后台 + API）
- 一个可用的 MQTT 服务（自建或云 MQTT），部署后到后台配置

## 2. 一键启动

```bash
cd compose
cp .env.example .env          # 修改 DEVICE_SECRET / JWT_SECRET / 管理员密码
docker compose up -d --build
```

首次启动自动执行数据库迁移（`backend/migrations/*.sql`）。

## 3. 访问

| 地址 | 说明 |
|------|------|
| http://<服务器IP>/ | 管理后台（默认 admin / admin123） |
| http://<服务器IP>/api/... | 后端 API（Nginx 反代） |
| — | MQTT 地址在后台「系统配置 → MQTT 配置」填写，页面会实时显示连接状态 |

> 修改 `compose/.env` 中 `DEFAULT_PASSWORD` 后，首次启动即生效；之后修改密码请在后台「系统配置 → 修改密码」。

> **MQTT 说明**：容器里不运行 broker。填写后后端立即热重连（无需重启服务），终端会在 60 秒内自动拉取新配置并重连。若连接失败，后台 MQTT 配置页顶部会显示具体错误（如超时、认证失败）。

## 4. 数据持久化（volume）

| volume | 内容 |
|--------|------|
| `pg_data` | PostgreSQL 数据 |
| `assets_data` | 素材文件（/app/assets） |
| `logs_data` | 后端运行日志（/app/logs） |
| `device_logs_data` | 设备运行日志 |

## 5. 常用运维命令

```bash
docker compose logs -f backend     # 查看后端日志
docker compose ps                  # 状态
docker compose down                # 停止（不删数据）
docker compose down -v             # 停止并删除数据卷（危险）
```

## 6. Android 终端接入

1. 终端 App 内设置服务地址 `http://<服务器IP>`（或 nginx 域名）。
2. 终端启动后上报 SN，进入后台「设备管理 → 待审核」。
3. 管理员审核通过，终端开始接收策略。
4. MQTT 地址由 bootstrap 自动下发，无需手动配置。

## 7. 生产加固建议

- **改密钥**：`.env` 中 `DEVICE_SECRET`、`JWT_SECRET`、`DEFAULT_PASSWORD` 务必修改。
- **HTTPS/TLS**：Nginx 前置证书，仅启用 TLS 1.2（禁 TLS 1.3，兼容 Android 4.4）。
- **MQTT 账号**：在后台 MQTT 配置页填写并保存，页面顶部会显示是否连通。
- **日志轮转**：后端日志按天落地（文件名 `YYYY-MM-DD.log`），建议定期归档 `logs_data`。

## 8. 国内镜像源说明

- Go 模块：`GOPROXY=https://goproxy.cn`
- npm：`registry.npmmirror.com`
- Gradle：项目 wrapper 配置的 Gradle 官方分发源（见 android wrapper）
- 基础镜像：alpine / node:20-alpine / nginx:1.27-alpine / postgres:16-alpine

## 9. 验证清单（已实测通过）

| 项目 | 命令/现象 | 结果 |
|------|-----------|------|
| 数据库迁移 | 后端启动日志 `migration applied 0001_init.sql` | ✅ |
| 时间同步 | `GET /api/time` 返回 unix 时间戳 | ✅ |
| 管理员登录 | 正确密码返回 JWT，错误密码 401 | ✅ |
| 素材上传去重 | 相同文件二次上传 `deduplicated:true`，asset_hash 一致 | ✅ |
| 素材下载 | `GET /api/asset/{hash}` 200 + ETag + immutable，哈希一致 | ✅ |
| 断点续传 | `Range: bytes=0-99` 返回 206，Content-Range 正确 | ✅ |
| 策略创建 | 返回 plan_hash | ✅ |
| 策略下发 | 审核设备 bootstrap：空 hash→changed+策略；正确 hash→unchanged | ✅ |
| 设备准入 | 待审核设备 bootstrap 返回 `plan:null`，不给策略 | ✅ |
| 业务日志 | device_register / login / device_approve 均正确入库 | ✅ |
| MQTT 状态 | 后台「系统配置 → MQTT」顶部显示 已连接 / 失败原因 | ✅ |

## 10. 故障排查

| 现象 | 原因 | 处理 |
|------|------|------|
| nginx 返回 502 | 后端未启动 | 查看 `docker logs ad-dispatcher-backend-1` |
| MQTT 一直连不上 | broker 地址/端口/账号错误 | 打开后台「系统配置 → MQTT」，页面顶部会显示具体错误；改正后保存即自动重连 |
| 业务日志不写入 | `sn`/`operator` 传 null 触发 NOT NULL 约束 | 已修复：空字段传空字符串；若重现检查 bizlog.Write |
| 素材下载 500 | 存储文件名含扩展名，下载未查表取 ext | 已修复：下载优先查 `assets.file_ext` |
