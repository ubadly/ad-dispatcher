# backend — Go 后端

广告播控平台后端服务。技术栈：Go 1.22+ / PostgreSQL / MQTT（paho.mqtt.golang）。

## 目录结构

```
backend/
├── cmd/server/main.go          # 入口：配置、日志、DB、MQTT、HTTP 服务装配
├── internal/
│   ├── config/                 # 环境变量配置
│   ├── logger/                 # slog 运行日志（stdout + 文件，JSON）
│   ├── db/                     # 连接池 + migration 执行
│   ├── model/                  # 数据模型
│   ├── bizlog/                 # 业务事件日志入库（business_logs）
│   ├── store/                  # 数据访问层
│   ├── service/                # 哈希、签名、策略规范化、业务服务
│   ├── mqtt/                   # MQTT 客户端封装
│   └── api/                    # HTTP handler + 中间件 + 路由
├── migrations/                 # SQL 迁移（按文件名顺序执行）
├── go.mod / go.sum
```

## 运行

```bash
# 依赖数据库，默认 postgres://postgres:postgres@localhost:5432/ad_dispatcher
DB_URL="postgres://postgres:postgres@localhost:5432/ad_dispatcher?sslmode=disable" \
DEVICE_SECRET="<设备签名密钥>" JWT_SECRET="<JWT密钥>" \
go run ./cmd/server
```

### 关键环境变量

| 变量 | 默认 | 说明 |
|------|------|------|
| `ADDR` | `:8080` | 监听地址 |
| `DB_URL` | 本地 PG | PostgreSQL 连接串 |
| `LOG_LEVEL` | info | debug/info/warn/error |
| `LOG_DIR` | ../logs | 运行日志目录 |
| `ASSET_DIR` | ../assets | 素材存储目录 |
| `MIGRATIONS_DIR` | ../migrations | 迁移脚本目录 |
| `DEVICE_SECRET` | 必填 | 设备签名共享 secret；内网旧部署可保留现有值，新部署建议使用随机值 |
| `JWT_SECRET` | 必填 | 管理后台 JWT 密钥；内网旧部署可保留现有值，新部署建议使用随机值 |
| `JWT_EXPIRE` | 86400(秒) | JWT 有效期 |
| `DEFAULT_ADMIN` / `DEFAULT_PASSWORD` | admin / admin123 | 可信内网初始管理员；密码不能为空，公网部署应立即修改 |

## 核心实现说明

- **统一返回格式**：`{code,msg,data,trace_id}`（见 `internal/api/response.go`）。
- **HMAC 签名**：`X-Device-Sign` = HMAC-SHA256(method\npath\ntimestamp\nbody_sha256)，密钥 = HMAC(shared_secret, "device:"+sn)。
- **asset_hash**：SHA-256，存储 `/assets/{hash前2位}/{hash}.ext`，上传去重、ETag/304、Range 断点续传。
- **plan_hash**：策略 items 规范化（key 排序、去 null）后 SHA-256，只引用 asset_hash。
- **策略生效优先级**：单设备 > 分组 > 全局（`store.ResolvePlanForDevice`）。
- **业务日志**：`bizlog.Writer.Write` 入库 `business_logs`，后台 `/api/admin/logs` 查询、`/logs/export` 导出 CSV。

## 验证

```bash
go build ./...   # 编译
go vet ./...     # 静态检查
```
