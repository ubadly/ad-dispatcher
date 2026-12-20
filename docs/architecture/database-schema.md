# 数据库表结构

> 交付物 3。PostgreSQL，内置 migration 管理表结构。所有表带 `created_at`/`updated_at`（时间戳，UTC）。

## 3.0 通用约定

- 主键统一 `id BIGSERIAL PRIMARY KEY`。
- 时间字段 `TIMESTAMPTZ`。
- 布尔 `BOOLEAN NOT NULL DEFAULT false`。
- 表名蛇形复数，字段蛇形。

## 3.1 devices（设备）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| sn | VARCHAR(64) UNIQUE NOT NULL | 设备唯一编号 |
| name | VARCHAR(128) | 设备名称 |
| remark | VARCHAR(512) | 备注 |
| group_id | BIGINT NULL REFERENCES groups(id) | 归属分组，可空 |
| status | SMALLINT NOT NULL DEFAULT 0 | 0=待审核 1=已管理 2=禁用 3=移出 |
| secret | VARCHAR(128) NOT NULL | 设备签名密钥（HMAC） |
| online | BOOLEAN NOT NULL DEFAULT false | 聚合在线状态（API 或 MQTT 任一在线） |
| api_online | BOOLEAN NOT NULL DEFAULT false | API 链路在线（查询时现算，窗口为 `max(3 * heartbeat_interval, 30s)`；默认心跳 10 秒，最小 10 秒） |
| mqtt_online | BOOLEAN NOT NULL DEFAULT false | MQTT 链路在线（由 `device/{sn}/online` retained 消息维护；终端 heartbeat 上报的 `mqtt_online` 同步修正） |
| mqtt_seen_at | TIMESTAMPTZ | 最近一次 MQTT 在线声明时间 |
| last_online_at | TIMESTAMPTZ | 最后在线时间 |
| ip | VARCHAR(64) | 最近上报 IP |
| wifi_info | VARCHAR(256) | WiFi 信息 |
| total_storage | BIGINT | 总存储字节 |
| available_storage | BIGINT | 可用存储字节 |
| cache_size | BIGINT | 缓存占用字节 |
| android_version | VARCHAR(32) | Android 版本 |
| app_version | VARCHAR(32) | 终端 App 版本 |
| last_status_json | JSONB | 最近完整状态快照 |
| created_at / updated_at | TIMESTAMPTZ | |

索引：`sn`(unique)、`status`、`group_id`、`online`。

## 3.2 groups（分组）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| name | VARCHAR(128) UNIQUE NOT NULL | 分组名 |
| created_at / updated_at | TIMESTAMPTZ | |

> 删除分组时，`devices.group_id` 置 NULL（设备改无分组）。

## 3.3 assets（素材）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| name | VARCHAR(256) NOT NULL | 素材名称 |
| type | SMALLINT NOT NULL | 1=图片 2=视频 3=网页 |
| asset_hash | VARCHAR(64) | 文件 SHA-256（网页为 URL 的哈希） |
| file_ext | VARCHAR(16) | 扩展名 |
| file_size | BIGINT | 文件字节（网页为 0） |
| duration_ms | BIGINT | 视频时长毫秒 |
| url | TEXT | 网页链接（仅网页素材） |
| mime | VARCHAR(64) | 文件 MIME |
| created_at / updated_at | TIMESTAMPTZ | |

索引：`asset_hash`、`type`。

> 存储路径：`/assets/{hash前2位}/{hash}.ext`，重复上传相同文件只存一份（`deduplicated=true`）。

## 3.4 plans（播放策略）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| name | VARCHAR(128) NOT NULL | 策略名 |
| scope_type | SMALLINT NOT NULL | 0=全局 1=分组 2=单设备 |
| group_id | BIGINT NULL | scope_type=1 时生效 |
| device_id | BIGINT NULL | scope_type=2 时生效 |
| items_json | JSONB NOT NULL | 素材队列（规范化结构） |
| plan_hash | VARCHAR(64) NOT NULL | 规范化哈希 |
| start_at / end_at | TIMESTAMPTZ NULL | 定时生效/结束 |
| enabled | BOOLEAN NOT NULL DEFAULT true | |
| created_at / updated_at | TIMESTAMPTZ | |

索引：`plan_hash`、`scope_type`。

`items_json` 素材队列结构（数组，可拖拽排序）：
```json
[
  {"type":1,"asset_hash":"<sha256>","duration":8},
  {"type":2,"asset_hash":"<sha256>","volume":80,"muted":false,"loop":true},
  {"type":3,"url":"https://...","auto_refresh":true,"refresh_interval":60}
]
```

> 生效范围优先级：单设备 > 分组 > 全局。`plan_hash` 计算规则见 CLAUDE.md 3.2（只引用 asset_hash，不写入域名/临时 URL）。

## 3.5 versions（APK 版本）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| version_code | INT NOT NULL | |
| version_name | VARCHAR(32) NOT NULL | |
| file_path | VARCHAR(256) NOT NULL | APK 存储路径 |
| file_size | BIGINT | |
| file_hash | VARCHAR(64) | APK 哈希 |
| changelog | TEXT | 更新日志 |
| published | BOOLEAN NOT NULL DEFAULT false | 是否发布 |
| created_at | TIMESTAMPTZ | |

## 3.6 settings（系统配置，单行 KV）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| key | VARCHAR(64) UNIQUE NOT NULL | |
| value | JSONB | 任意 JSON 值 |
| updated_at | TIMESTAMPTZ | |

配置 key 约定：
- `mqtt`：`{broker, port, username, password, client_prefix, topics{notify,cmd,ack,event}}`
- `cache`：`{max_cache_size, asset_expire_days, clean_check_interval}`
- `heartbeat_interval`：心跳上报间隔（秒）
- `version_url`：版本更新地址
- `admin`：`{username, password_hash}`（bcrypt）

## 3.7 business_logs（业务事件日志）

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGSERIAL PK | |
| created_at | TIMESTAMPTZ NOT NULL | |
| trace_id | VARCHAR(64) | 全链路追踪 ID |
| sn | VARCHAR(64) | 设备编号（可空） |
| operator | VARCHAR(64) | 管理员账号（可空） |
| event_type | VARCHAR(32) NOT NULL | 事件类型枚举 |
| content | TEXT | 可读描述 |
| extra | JSONB | 扩展数据 |
| success | BOOLEAN NOT NULL DEFAULT true | |

索引：`created_at`、`event_type`、`sn`、（`created_at`,`event_type`）复合。

事件类型枚举（对应 CLAUDE.md 4.2）：
`device_register, device_approve, device_disable, device_online, device_offline, asset_upload, asset_delete, asset_download, plan_create, plan_update, plan_push, cmd_send, cmd_ack, cache_clean, cache_report_error, version_check, version_download, play_error, slot_activate, login, config_change`

## 3.8 迁移管理

- 迁移脚本放 `migrations/`，命名 `0001_init.sql`、`0002_xxx.sql`…，顺序执行。
- 后端启动时用内置 migration 跑未执行的脚本，记录到 `schema_migrations(version, applied_at)`。
