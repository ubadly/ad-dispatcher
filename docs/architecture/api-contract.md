# HTTP 接口契约

> 交付物 3。统一返回格式 + 设备端接口 + 管理后台接口。

## 5.1 统一返回格式

```json
{
  "code": 200,
  "msg": "ok",
  "data": {},
  "trace_id": "xxx"
}
```

- `code`：业务码，200 成功；4xx 参数/鉴权错误；5xx 服务错误。
- 设备端接口必须携带 `X-Device-Sign` 签名头。
- 错误时 `data` 为 null 或空对象。

## 5.2 签名机制（HMAC）

- 签名算法：`HMAC-SHA256`。
- 密钥：设备 `secret`（后端审核通过后下发/生成，与 SN 关联）。
- 签名串：`{method}\n{path}\n{timestamp}\n{body_sha256}`。
- 请求头：`X-Device-Sn`、`X-Device-Timestamp`（unix 秒）、`X-Device-Sign`。
- 时间戳与服务器时间差超过阈值（默认 300s）拒绝，防重放；配合 `/api/time` 校时。

## 5.3 设备端接口

### 1. `GET /api/device/bootstrap`
- 入参：`POST` JSON body，字段 `sn`、`plan_hash`（本地缓存，可空）、基础信息字段（name、model、manufacturer、brand、android_version、app_version、total_storage、available_storage、wifi_info、ip、network_type、cpu_model、cpu_cores、total_ram、screen_*）。
- 返回 `data`：
```json
{
  "mqtt": {"broker":"...","port":1883,"username":"","password":"","client_prefix":"ad-"},
  "cache": {"max_cache_size":1073741824,"asset_expire_days":30,"clean_check_interval":6},
  "heartbeat_interval": 10,
  "settings_idle_return_seconds": 180,
  "version_url": "http://.../api/device/app/latest",
  "plan_status": "unchanged | changed | pending | no_plan | disabled",
  "plan": { /* 仅 changed/new 时返回完整策略 */ },
  "device_secret": "HMAC 密钥（首次上报下发）",
  "time": 1734000000
}
```
- `plan_status` 取值：
  - `pending`：未审核（设备进入待审核列表），`plan=null`，终端显示「设备尚未通过审核」
  - `no_plan`：已审核但后台没有生效策略，`plan=null`，终端应停播并显示「暂无广告策略」，不回退旧缓存
  - `changed` / `unchanged`：有策略，按 plan_hash 判断是否需重新下发
  - `disabled`：设备被禁用 / 移出，终端立即停播并清空本地策略
- 设备被禁用 / 移出管理时返回 `plan_status="disabled"`，终端立即停止播放并清空本地策略。
- 逻辑：后端对比 `plan_hash`，一致返回 `unchanged`，终端直接用本地策略开播；不一致返回新策略。
- `cache.clean_check_interval` 单位为**小时**（后台页面标注「扫描周期(小时)」）。
- `settings_idle_return_seconds`：设置页无任何遥控/触摸/按键操作后自动返回广告播放页的等待秒数，默认 180；0 表示不自动返回。终端空闲计时从任意操作发生时重置，配置轮询时立即生效。

### 1.1 `GET /api/device/config`（配置轮询）
- 需设备签名。返回与 bootstrap 相同的配置项，但**不含策略**。
- 终端每 60 秒轮询一次配置；心跳间隔默认为 10 秒，后台配置小于 10 秒时终端按 10 秒执行，间隔变化立即重排定时器。
- 返回 `data`：`{mqtt, cache, heartbeat_interval, settings_idle_return_seconds, version_url, time}`。
- 素材与后台同域，不再下发 `asset_domain`；终端用自身 `baseUrl` 拼接 `/api/asset/{hash}`。
- 终端比对 MQTT 配置指纹（broker:port|user|prefix），与当前连接一致时不重连。

### 2. `GET /api/device/plan`
- 需设备签名。
- 返回：当前生效策略（含 items_json 完整素材队列与每个 asset 的下载路径）。按单设备 > 分组 > 全局取。

### 3. `GET /api/asset/{hash}`
- 素材下载。响应头：`ETag: "{hash}"`、`Cache-Control: immutable`、支持 `Range` 断点续传（206 / 416）。
- 路径映射：`/assets/{hash前2位}/{hash}.ext`。

### 4. `POST /api/device/heartbeat`
- 需设备签名。入参：`sn`、`online`（HTTP/API 链路在线，心跳上报即为 true）、`mqtt_online`（**MQTT 实际连接状态**，由终端根据 `MqttService` 连接状态上报）、`current_plan_hash`、`current_asset_hash`、`progress`、`cache_size`、`available_storage`、`total_storage`、`network`、`app_version`、`android_version`、`ip`、`screen_*`、`scale_mode`、`capability`、`error`。
- 后端用 `mqtt_online` 更新设备 MQTT 在线标记；该值来自实际 MQTT 连接状态，API 请求成功不会被误判为 MQTT 在线。broker 的 `device/{sn}/online` retained 消息仍可维护该状态。
- 返回：`heartbeat_interval` + `status`（设备当前审核状态，终端据此在 MQTT 通知丢失时也能发现被禁用）。

### 5. `POST /api/device/report/status`
- 入参：完整状态（同 5.6 上报内容），并携带 `msg_id`（来自 `report_now` 指令）和 `mqtt_online`（终端 MQTT 实际连接状态）。后端把 `msg_id` 原样写入 `last_status`，并按 `mqtt_online` 修正设备 MQTT 状态。
- 返回：确认。

### 6. `POST /api/device/report/event`
- 入参：`sn`、`event_type`、`content`、`extra`、`success`。
- 写入 `business_logs`。

### 7. `GET /api/device/app/latest`
- 返回：最新版本信息 `{version_code, version_name, changelog, file_url, file_hash}`。

### 8. `GET /api/time`
- 返回：`{time: 1734000000}`，用于老设备校正时间。

## 5.4 管理后台接口（前缀 `/api/admin`，需鉴权）

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/admin/login` | 登录，返回 token |
| POST | `/api/admin/logout` | 登出 |
| PUT | `/api/admin/password` | 修改管理员密码 |
| GET | `/api/admin/devices` | 设备分页列表（status 筛选） |
| POST | `/api/admin/devices/{id}/approve` | 审核通过 |
| POST | `/api/admin/devices/{id}/disable` | 禁用 |
| PUT | `/api/admin/devices/{id}` | 编辑（名称/备注/分组） |
| DELETE | `/api/admin/devices/{id}` | 移出管理 |
| GET/POST/PUT/DELETE | `/api/admin/groups` | 分组 CRUD |
| POST | `/api/admin/assets` | 素材上传（multipart） |
| GET | `/api/admin/assets` | 素材分页 |
| DELETE | `/api/admin/assets/{id}` | 素材删除（校验引用） |
| GET/POST/PUT/DELETE | `/api/admin/plans` | 策略 CRUD |
| POST | `/api/admin/plans/{id}/push` | 推送策略（MQTT plan_notify） |
| POST | `/api/admin/versions` | APK 上传 |
| GET | `/api/admin/versions` | 版本列表 |
| PUT | `/api/admin/versions/{id}/publish` | 发布版本 |
| GET/PUT | `/api/admin/config` | 读取/修改系统配置（MQTT、缓存参数等） |
| POST | `/api/admin/devices/{id}/cmd` | 下发远程指令，成功响应 `data.msg_id` 供页面等待回执 |
| GET | `/api/admin/commands/{msg_id}/ack` | 查询指定指令回执：`data.done/ok/error` |
| GET | `/api/admin/logs` | 业务日志分页/筛选 |
| GET | `/api/admin/logs/export` | 日志导出（CSV） |

## 5.5 素材上传响应

```json
{"code":200,"msg":"ok","data":{"asset_id":1,"asset_hash":"<sha256>","url":"/api/asset/<hash>","deduplicated":true,"file_size":1024,"duration_ms":0,"mime":"image/png"}}
```

## 5.6 状态上报内容（report/status）

```json
{
  "sn":"...","msg_id":"<report_now msg_id>","online":true,"mqtt_online":true,
  "current_plan_hash":"...","current_asset_hash":"...","progress":0.5,
  "storage":{"total":1000000000,"available":500000000,"cache_size":200000000},
  "network":{"type":"wifi","connected":true},
  "app_version":"1.0.0",
  "cache_list":[{"asset_hash":"...","size":1024,"last_access":1734000000}],
  "error":""
}
```
