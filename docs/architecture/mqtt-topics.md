# MQTT 主题 & 消息格式

> 交付物 3。MQTT 3.1.1，只传信令/通知/指令；大素材文件禁止走 MQTT。

## 4.1 主题规范

| 方向 | 主题 | 说明 |
|------|------|------|
| 下行 | `device/{sn}/notify` | 通知（plan 变更等） |
| 下行 | `device/{sn}/cmd` | 控制指令 |
| 上行 | `device/{sn}/ack` | 指令回执 |
| 上行 | `device/{sn}/event` | 事件上报 |
| 上行 | `device/{sn}/online` | 在线声明（retained）+ 遗嘱离线 |

- `{sn}` 为设备唯一编号。
- 未审核设备不订阅下行主题（仅 bootstrap 上报后进入待审核，不接收策略/指令）。

### 在线状态（`device/{sn}/online`）

后台「在线状态」列分别展示 API 与 MQTT 两条链路：

- **API 在线**：最近一次 HTTP 请求（心跳 / bootstrap）在 150 秒内，由后端在查询时现算。
- **MQTT 在线**：由本主题维护。
  - 终端连接成功后发布 `{"online": true}`（QoS 1，retained）。
  - 连接时设置遗嘱消息 `{"online": false}`（QoS 1，retained），异常断线由 broker 代发。
  - 终端正常退出时主动发布 `{"online": false}`（遗嘱只在异常断线时触发）。
  - 终端配置变更、主动重连、断线重试调度、无 broker 配置断开时，也尽量先发布 retained 离线，避免保留旧的“在线”状态。
  - 终端心跳会额外上报 `mqtt_online`（来自实际 MQTT 连接状态），后端据此同步修正 MQTT 在线标记；API 请求成功不会被当成 MQTT 在线。
- 使用 retained 消息，后端重启后无需重建状态即可读到每台设备最后的状态。

## 4.2 消息通用信封

所有下行指令/通知统一 JSON：

```json
{
  "msg_id": "uuid",
  "expires_at": 1734000000,
  "type": "plan_switch",
  "payload": {}
}
```

- `msg_id`：幂等标识，终端已处理过则忽略重复。
- `expires_at`：unix 秒，过期指令延迟到达时丢弃。

## 4.3 下行指令列表（type）

| type | payload | 说明 |
|------|---------|------|
| `plan_switch` | `{"plan_hash":"<sha256>"}` | 切换策略（终端收到后 HTTP 拉取） |
| `volume` | `{"volume":0-100,"muted":false}` | 音量调节/静音 |
| `reboot` | `{}` | 重启设备 |
| `clear_cache` | `{}` | 清除非保护缓存 |
| `report_now` | `{}` | 强制通过 HTTP `POST /api/device/report/status` 上报完整状态，成功后向 `device/{sn}/ack` 回执同一 `msg_id` |
| `check_version` | `{}` | 触发版本检查 |

## 4.4 下行通知（notify）

```json
{
  "msg_id": "uuid",
  "expires_at": 1734000000,
  "type": "plan_notify",
  "payload": {"plan_hash":"<sha256>"}
}
```

> `plan/notify` 只下发新 `plan_hash`，终端据此判断是否需 HTTP 拉完整策略。

## 4.5 上行回执（ack）

```json
{
  "msg_id": "uuid",
  "type": "plan_switch",
  "ok": true,
  "error": "",
  "ts": 1734000000
}
```

- 后端收到回执写入业务日志 `cmd_ack`，并按 `msg_id` 回填指令完成态。
- `msg_id` 必须与对应 cmd 消息完全一致；后台详情刷新按该 id 等待回执。
- 对 `report_now` 而言，`ok=true` 仅表示设备已成功通过 HTTP 上报完整状态；MQTT 本身不承载状态大包。

## 4.6 上行事件（event）

```json
{
  "type": "play_error",
  "ts": 1734000000,
  "data": {}
}
```

- 终端关键业务事件可走 MQTT 或 HTTP `POST /api/device/report/event`（推荐 HTTP，避免 MQTT 断线丢事件）。

## 4.7 QoS & 保留

- 指令/通知：QoS 1（至少一次），`retain=false`。
- 回执/事件：QoS 1。
- 终端断线重连用指数退避；重连后主动 bootstrap 同步，不依赖 retained 消息。
