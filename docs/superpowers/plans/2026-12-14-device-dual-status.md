# 设备双通道状态与实时刷新 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让设备按约 10 秒上报状态、后台详情通过 MQTT 指令请求最新 HTTP 状态，并在 Android 播放页右上角一列两行显示 API/MQTT 状态。

**Architecture:** 复用现有 bootstrap/config、heartbeat、`report_now`、cmd/ack 链路；MQTT 只下发信令，状态数据继续走 HTTP。后端生成并回传 `msg_id`，设备收到指令后先上报 HTTP 状态，再以同一 `msg_id` 回 ack；后台按 ack 等待，超时回退到上次数据。

**Tech Stack:** Go 标准库 + 现有 store/mqtt/service、Vue3 + Element Plus、Android Java（minSdkVersion 19）、Paho Android。

**Spec:** `docs/superpowers/specs/2026-12-14-device-dual-status-design.md`

## Global Constraints

- Android `minSdkVersion = 19`，优先 Java。
- MQTT 只传递信令、通知、指令；大状态包和素材走 HTTP。
- 单管理员账号，不实现 RBAC。
- 未审核设备不接收策略和控制指令。
- 状态显示文案固定：API 行和 MQTT 行分别显示 `在线` 或 `离线`；MQTT 未配置也显示 `离线`。
- 默认心跳 10 秒；配置值小于 10 秒按 10 秒处理。
- API 在线窗口为 `max(3 * heartbeat_interval, 30s)`。
- 后台详情刷新等待 ack 最多 3 秒；超时必须提示展示的是上次状态。
- 不新增数据库表；ack 完成态保存在后端进程内存并带 TTL。

## Review Focus

- 后台无 MQTT 配置或 broker 断开：设备仍可 bootstrap/heartbeat，API 显示在线，MQTT 显示离线，详情刷新不能无限等待。
- `msg_id` 不一致：后台下发的 id 必须原样出现在设备 ack 中，否则刷新等待失效；由 Task 2、Task 3 的端到端断言覆盖。
- 设备收到 `report_now` 但状态 HTTP 上报失败：ack 的 `ok=false`，后台提示失败；由 Task 3、Task 4 覆盖。
- 心跳间隔从后台改为 10 秒后，已启动的 Android 进程必须重排定时器；由 Task 5 覆盖。
- 策略详情/播放页不得把聚合 `online` 当成某一路连接状态；由 Task 1、Task 6 覆盖。

---

### Task 1: 后端心跳窗口与完整状态状态写入

**Files:**
- Modify: `backend/internal/api/device.go:452-495`
- Modify: `backend/internal/store/store.go:23-33`
- Modify: `backend/internal/store/store.go:113-120`
- Modify: `backend/internal/api/device.go:254-277`
- Test: `backend/internal/store/store_test.go`（新建）
- Test: `backend/internal/api/device_status_test.go`（新建）

**Interfaces:**
- Consumes: `h.App.Store.GetSetting(ctx, key string) ([]byte, error)`；`UpdateDeviceHeartbeat(ctx context.Context, sn, ip string, cacheSize, available int64, planHash, assetHash string, online bool, status []byte) error`；`SetDeviceMQTTOnline(ctx context.Context, sn string, online bool) error`。
- Produces: `DeviceHandler.heartbeatInterval() int` 返回 `max(configured, 10)`；`store.OnlineSelectCols(heartbeatInterval int) string` 或保持包级函数并新增可测试窗口函数；`ReportStatus` 识别 `mqtt_online` 并调用 `SetDeviceMQTTOnline`。

- [ ] **Step 1: 写失败测试——心跳默认值与下限**

在 `backend/internal/api/device_status_test.go` 新建测试，构造 fake store/settings（复用项目已有测试 helper；没有则用最小 stub），断言：
- setting 缺失或 `0` 时 `heartbeatInterval() == 10`
- setting 为 `5` 时 `heartbeatInterval() == 10`
- setting 为 `25` 时 `heartbeatInterval() == 25`

- [ ] **Step 2: 运行测试确认失败**

Run: `cd backend && go test ./internal/api -run TestHeartbeatInterval -count=1`
Expected: FAIL（当前默认值/下限未实现）。

- [ ] **Step 3: 实现心跳间隔归一**

修改 `backend/internal/api/device.go`：
- `configPayload()` 的 `hb <= 0` 改为 `hb = 10`；
- 增加 `const minHeartbeatSeconds = 10`；
- `heartbeatInterval()` 返回 `max(hb, minHeartbeatSeconds)`，避免绕过 `configPayload` 的路径使用过小值。

- [ ] **Step 4: 写失败测试——API 在线窗口**

在 `backend/internal/store/store_test.go` 新建纯函数测试，断言窗口秒数：
- heartbeat=10 → 30
- heartbeat=25 → 75
- heartbeat=1 → 30

- [ ] **Step 5: 运行测试确认失败**

Run: `cd backend && go test ./internal/store -run TestAPIOnlineWindowSeconds -count=1`
Expected: FAIL（纯函数不存在）。

- [ ] **Step 6: 实现动态在线窗口**

修改 `backend/internal/store/store.go`：
- 新增 `func apiOnlineWindowSeconds(heartbeatInterval int) int`，返回 `max(heartbeatInterval*3, 30)`；
- 将包级 `onlineSelectCols` 改为函数 `onlineSelectCols(heartbeatSeconds int) string`，其中 API 在线 cutoff 使用参数生成 SQL 参数占位；
- 更新 `GetDeviceBySN`、`GetDeviceByID`、`ListDevices` 调用方传入统一心跳间隔（从 settings 读取，归一到不小于 10）。
- 保持 `online = api_online AND recent OR mqtt_online` 的语义。

- [ ] **Step 7: 写失败测试——完整状态上报写 MQTT 状态**

在 `backend/internal/api/device_status_test.go` 追加测试，POST JSON `{"mqtt_online":true,"msg_id":"abc","cache_size":1,"storage":{"available":2}}` 到 `ReportStatus`，断言 store 收到 `SetDeviceMQTTOnline(sn, true)`，且 `last_status` JSON 保留 `msg_id`。

- [ ] **Step 8: 运行测试确认失败**

Run: `cd backend && go test ./internal/api -run TestReportStatus -count=1`
Expected: FAIL（当前硬编码且不更新 MQTT 状态）。

- [ ] **Step 9: 实现 `ReportStatus` 归一**

修改 `backend/internal/api/device.go:254-277`：
- 解析 `mqtt_online bool`；
- 保留 raw JSON 写入 `last_status`；
- `UpdateDeviceHeartbeat(..., true, status)` 后调用 `SetDeviceMQTTOnline(ctx, sn, req.MQTTOnline)`；
- 不修改其他设备字段。

- [ ] **Step 10: 运行后端测试**

Run: `cd backend && go test ./internal/api ./internal/store -count=1`
Expected: PASS。

- [ ] **Step 11: Commit**

```bash
git add backend/internal/api/device.go backend/internal/store/store.go backend/internal/api/device_status_test.go backend/internal/store/store_test.go
git commit -m "fix: normalize heartbeat and report status mqtt state"
```

### Task 2: 后端 ACK 注册表与指令 msg_id 回传

**Files:**
- Modify: `backend/internal/service/app.go:143-157`
- Modify: `backend/internal/api/admin.go:254-282`
- Modify: `backend/cmd/server/main.go:32-79`
- Modify: `backend/cmd/server/main.go:221-261`
- Test: `backend/internal/service/command_ack_test.go`（新建）
- Test: `backend/internal/api/admin_cmd_test.go`（新建）

**Interfaces:**
- Consumes: `App.Mqtt.Publish(topic string, payload []byte) error`；`Events.Write(...)`；现有 `handleUplink(ctx, st, events, log, topic, payload)`。
- Produces: `type CommandAck struct { MsgID string; OK bool; Error string; At time.Time }`；`func (a *App) SendCommand(ctx context.Context, sn, cmdType string, payload map[string]any, operator, traceID string) (string, error)`；`func (a *App) CommandAck(msgID string) (CommandAck, bool)`；`func NewHandleUplink(st *store.Store, events *bizlog.Writer, log *slog.Logger, ackReg *service.CommandAckRegistry) func(...)` 或等价可测试注入。

- [ ] **Step 1: 写失败测试——注册表存取与 TTL**

在 `backend/internal/service/command_ack_test.go` 新建测试：
- `Register(msgID, expiresAt)` 后 `CommandAck(msgID)` 返回 ok=true；
- 未注册 id 返回 ok=false；
- 超过 TTL/expiresAt 后返回 ok=false。

- [ ] **Step 2: 运行测试确认失败**

Run: `cd backend && go test ./internal/service -run TestCommandAck -count=1`
Expected: FAIL（类型不存在）。

- [ ] **Step 3: 实现内存 ACK 注册表**

在 `backend/internal/service` 新建最小实现（可放 `command_ack.go`）：
- `CommandAckRegistry` 用 `sync.Mutex` + `map[string]CommandAck`；
- `Register(msgID string, expiresAt time.Time)`；
- `Complete(msgID string, ok bool, errMsg string)`；
- `Get(msgID string) (CommandAck, bool)`；
- 清理到期项：注册/查询时惰性删除，避免后台 goroutine。

- [ ] **Step 4: 运行测试确认通过**

Run: `cd backend && go test ./internal/service -run TestCommandAck -count=1`
Expected: PASS。

- [ ] **Step 5: 写失败测试——SendCommand 返回 msg_id**

在 `backend/internal/api/admin_cmd_test.go` 新建测试：调用 handler 的 `SendDeviceCmd`，断言响应 `data.msg_id` 非空，且 MQTT payload 中 `msg_id` 与响应一致。

- [ ] **Step 6: 运行测试确认失败**

Run: `cd backend && go test ./internal/api -run TestSendDeviceCmd -count=1`
Expected: FAIL（接口未返回 msg_id）。

- [ ] **Step 7: 实现 SendCommand 返回 id 并注册 ack**

修改 `backend/internal/service/app.go`：
- `SendCommand` 签名改为返回 `(string, error)`；
- 生成 `msgID := RandomHex(8)`；
- 调用 `a.CommandAcks.Register(msgID, time.Now().Add(5*time.Minute))`；
- 在 MQTT 命令发布成功后才注册 ack 等待项；发布失败时不要留下无意义记录。
- 在 `App` 上挂 `CommandAcks *CommandAckRegistry`，由 `main.go` 初始化注入。

- [ ] **Step 8: 运行测试确认通过**

Run: `cd backend && go test ./internal/api -run TestSendDeviceCmd -count=1`
Expected: PASS。

- [ ] **Step 9: 写失败测试——ack 回填注册表**

在 `backend/internal/service/command_ack_test.go` 追加测试：调用新的 uplink handler 处理 payload `{"msg_id":"id1","type":"report_now","ok":true}`，断言 `CommandAckRegistry.Get("id1")` 的 OK=true。

- [ ] **Step 10: 运行测试确认失败**

Run: `cd backend && go test ./internal/service -run TestUplinkAck -count=1`
Expected: FAIL（当前 handler 不认识 msg_id）。

- [ ] **Step 11: 实现 uplink ack 回填**

修改 `backend/cmd/server/main.go`：
- `handleUplink` 增加 `ackReg *service.CommandAckRegistry` 参数；
- ack 分支解析 `msg_id`，非空时调用 `Complete(msgID, ok, msg.Error)`；
- 继续写 `cmd_ack` 业务日志；
- 启动时初始化 registry 并传给 `handleUplink`。

- [ ] **Step 12: 运行后端测试**

Run: `cd backend && go test ./backend/... -count=1`
Expected: PASS。

- [ ] **Step 13: Commit**

```bash
git add backend/internal/service/app.go backend/internal/service/command_ack.go backend/internal/service/command_ack_test.go backend/internal/api/admin.go backend/internal/api/admin_cmd_test.go backend/cmd/server/main.go
git commit -m "feat: correlate device command acks"
```

### Task 3: 后端 ACK 查询接口

**Files:**
- Modify: `backend/internal/api/router.go:80-90`
- Modify: `backend/internal/api/admin.go`
- Test: `backend/internal/api/admin_cmd_test.go`

**Interfaces:**
- Consumes: `App.CommandAcks.Get(msgID string) (CommandAck, bool)` from Task 2.
- Produces: `GET /api/admin/commands/{msg_id}/ack` → `OK(w, map[string]any{"done":bool,"ok":bool,"error":string})`.

- [ ] **Step 1: 写失败测试——ack 查询接口**

在 `backend/internal/api/admin_cmd_test.go` 追加测试：
- 注册完成态后 GET 返回 `data.done=true, data.ok=true`；
- 未注册 id 返回 `data.done=false`。

- [ ] **Step 2: 运行测试确认失败**

Run: `cd backend && go test ./internal/api -run TestCommandAckEndpoint -count=1`
Expected: FAIL（路由不存在）。

- [ ] **Step 3: 实现接口与路由**

在 `backend/internal/api/admin.go` 增加 `CommandAckStatus` handler；在 `router.go` 管理端鉴权组内新增 `GET /api/admin/commands/{msg_id}/ack`。

- [ ] **Step 4: 运行测试确认通过**

Run: `cd backend && go test ./internal/api -run TestCommandAckEndpoint -count=1`
Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add backend/internal/api/admin.go backend/internal/api/router.go backend/internal/api/admin_cmd_test.go
git commit -m "feat: expose command ack status"
```

### Task 4: Web 详情刷新按 ACK 等待并提示超时

**Files:**
- Modify: `web-admin/src/views/Devices.vue:265-281`
- Modify: `web-admin/src/views/Devices.vue:360-377`
- Test: `web-admin/src/views/Devices.test.js`（新建，若项目尚未配置 Vitest 则先用现有前端测试命令；没有则手动验证并在计划执行时补最小 Vitest 配置）

**Interfaces:**
- Consumes: `POST /api/admin/devices/{id}/cmd` 返回 `data.msg_id`；`GET /api/admin/commands/{msg_id}/ack` 返回 `done/ok/error` from Task 3；`fetchDetail(id)`.
- Produces: `waitForAck(msgID, timeoutMs=3000)`；`refreshDetail()` 在超时时调用 `ElMessage.warning('设备未响应，展示的是上次状态')`；`refreshAll()` 汇总未响应设备数。

- [ ] **Step 1: 写失败测试——等待 ack**

新建 `Devices.test.js`，mock `http.post`、`http.get`：
- `waitForAck('m1', 3000)` 在第一次 GET 返回 `done=false`、第二次返回 `done=true, ok=true` 时返回 `{done:true,ok:true}`；
- 固定时间超时返回 `{done:false}`；
- `refreshDetail()` 在 ack 超时时调用 warning，不调用 success。

- [ ] **Step 2: 运行测试确认失败**

Run: `npm test -- --run src/views/Devices.test.js`
Expected: FAIL（函数不存在）。

- [ ] **Step 3: 实现等待逻辑**

修改 `web-admin/src/views/Devices.vue`：
- 抽 `waitForAck(msgID, timeoutMs = 3000)`，每 250ms 轮询 `GET /api/admin/commands/${msgID}/ack`，超时返回 `{done:false}`；
- `refreshDetail()`：下发 `report_now` 后拿 `msg_id`，等待 ack；ack ok 成功则详情刷新并提示“已刷新”；失败/超时按设计提示；
- `refreshAll()`：并发下发并收集 `{id,msgID}`，并发等待 ack，刷新列表后提示“N 台设备未响应”（N=0 时不显示警告）。

- [ ] **Step 4: 运行测试确认通过**

Run: `npm test -- --run src/views/Devices.test.js`
Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add web-admin/src/views/Devices.vue web-admin/src/views/Devices.test.js
git commit -m "feat: wait for device report ack"
```

### Task 5: Android 心跳重排与 report_now 完整状态上报

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/Api.java:99-120`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java:100-170`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java:916-936`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java:1014-1036`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java:1082-1089`
- Modify: `android/app/src/main/java/com/addispatcher/tv/mqtt/MqttService.java:277-334`
- Modify: `android/app/src/main/java/com/addispatcher/tv/report/Reporter.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/HeartbeatRescheduleTest.java`（新建，若现有 Android 单元测试可运行）

**Interfaces:**
- Consumes: `Config.heartbeatIntervalMs`；`MqttService.Listener.onCommand(type, payload)`；`Reporter.heartbeat(...)`。
- Produces: `MqttService.Listener.onCommand(type, payload, msgID)` 或新增 `onCommandWithMsgID`；`MqttService.ack(msgID, type, ok, error)`；`Api.applyConfig` 回调 `onHeartbeatIntervalChanged()`；`Reporter.reportFullStatus(sn, msgID)` 返回成功/失败。

- [ ] **Step 1: 写失败测试——心跳间隔变化回调**

新建 Android JVM 单元测试，断言 `Api.applyConfig` 解析 `heartbeat_interval=10` 后写入 `Config.heartbeatIntervalMs=10000` 且触发一次 interval-change 回调。

- [ ] **Step 2: 运行测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests '*HeartbeatRescheduleTest*'`
Expected: FAIL（回调不存在）。

- [ ] **Step 3: 实现配置回调与定时器重排**

修改 `Api.java` 和 `MainActivity.java`：
- `Api.applyConfig` 在 heartbeat 值变化时通知 listener；
- `MainActivity` 保存 heartbeat Runnable，收到变化后 `handler.removeCallbacks(heartbeatRunnable)` 再 `postDelayed(..., newInterval)`；
- 默认间隔按 Global Constraints 为 10 秒。

- [ ] **Step 4: 写失败测试——msg_id 透传与 ack**

新建/扩展 JVM 测试，调用 `MqttService.handleMessage` 模拟 payload `{"msg_id":"m1","type":"report_now","expires_at":<future>,"payload":{}}`，断言 listener 收到 `msg_id="m1"`，且 `ack("m1","report_now",true,"")` 发布 JSON 中 `msg_id=="m1"`。

- [ ] **Step 5: 运行测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests '*MqttMsgIdTest*'`
Expected: FAIL（当前 listener 不传 msg_id，ack 自己生成 UUID）。

- [ ] **Step 6: 实现 msg_id 透传**

修改 `MqttService.java`：
- `handleMessage` 从 `obj` 读取 `msg_id`，通过 listener 新方法传给 MainActivity；
- `ack(String msgID, String type, boolean ok, String error)` 使用传入 id，不再 `UUID.randomUUID()`；
- 保留旧重载兼容其他调用点。

- [ ] **Step 7: 写失败测试——report_now 调用完整状态上报**

新建 JVM 测试：模拟 `onCommand("report_now", payload, "m1")` 后，断言调用 `Reporter.reportFullStatus(sn, "m1")`，成功再 ack(true)，失败 ack(false)。

- [ ] **Step 8: 运行测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests '*ReportNowTest*'`
Expected: FAIL（当前直接 heartbeat，不 ack）。

- [ ] **Step 9: 实现完整状态上报**

修改：
- `Reporter.java` 新增 `reportFullStatus(sn, msgID)`：POST `/api/device/report/status`，body 包含现有 heartbeat 载荷、`msg_id`、`mqtt_online`（读取 `DebugStatus.mqttStatus.equals("已连接")`）；
- `MainActivity.onCommand` 的 `report_now` 分支：后台线程调用 `reportFullStatus`，成功后 `mqttService.ack(msgID, "report_now", true, "")`，失败 `ack(msgID, "report_now", false, e.getMessage())`；
- 普通心跳仍调用 `Reporter.heartbeat`，不要混用。

- [ ] **Step 10: 编译与单元测试**

Run: `cd android && ./gradlew :app:compileDebugJavaWithJavac :app:testDebugUnitTest`
Expected: PASS。

- [ ] **Step 11: Commit**

```bash
git add android/app/src/main/java/com/addispatcher/tv/core/Api.java android/app/src/main/java/com/addispatcher/tv/MainActivity.java android/app/src/main/java/com/addispatcher/tv/mqtt/MqttService.java android/app/src/main/java/com/addispatcher/tv/report/Reporter.java android/app/src/test/java/com/addispatcher/tv
git commit -m "feat: reschedule heartbeat and report full status"
```

### Task 6: Android 播放页一列两行状态 UI

**Files:**
- Modify: `android/app/src/main/res/layout/activity_main.xml:57-91`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java:1168-1177`
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/DebugStatus.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/StatusTextTest.java`（新建）

**Interfaces:**
- Consumes: `DebugStatus.apiStatus`、`DebugStatus.mqttStatus` from Task 5；`setStatus()` call sites.
- Produces: `StatusText.apiLine(boolean online)` → `API  在线` / `API  离线`；`StatusText.mqttLine(boolean online)` → `MQTT 在线` / `MQTT 离线`；`MainActivity.updateConnectionStatus()` 同时刷新两行。

- [ ] **Step 1: 写失败测试——状态文案**

新建 JVM 测试，断言：
- `StatusText.apiLine(true) == "API  在线"`
- `StatusText.apiLine(false) == "API  离线"`
- `StatusText.mqttLine(true) == "MQTT 在线"`
- `StatusText.mqttLine(false) == "MQTT 离线"`

- [ ] **Step 2: 运行测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests '*StatusTextTest*'`
Expected: FAIL（类不存在）。

- [ ] **Step 3: 实现状态文案工具**

在 `core/StatusText.java` 新建纯 Java 工具类，按 Global Constraints 固定文案（API 后两个空格用于对齐）。

- [ ] **Step 4: 运行测试确认通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests '*StatusTextTest*'`
Expected: PASS。

- [ ] **Step 5: 修改布局为两行**

修改 `activity_main.xml` 的 `top_bar` 右上角区域：
- 保留外层宽度/位置，新增垂直 `LinearLayout`；
- 包含两个 `TextView`：`tv_api_status`、`tv_mqtt_status`；
- 删除或隐藏原 `tv_status` 的显示职责（保留 id 仅当其他代码引用，否则移除并更新 MainActivity）。

- [ ] **Step 6: 实现状态刷新**

修改 `MainActivity.java`：
- 新增 `tvApiStatus`、`tvMqttStatus` 绑定；
- `updateConnectionStatus()` 从 `DebugStatus` 读取 API/MQTT 状态并设置文案与颜色；
- heartbeat 成功/失败更新 `DebugStatus.apiStatus` 并调用 `updateConnectionStatus()`；
- MQTT 连接回调更新 `DebugStatus.mqttStatus` 并调用 `updateConnectionStatus()`；
- 原 `setStatus()` 保留待审核/禁用补充状态，可显示在单独小 badge 或 Toast，不再覆盖连接状态两行。

- [ ] **Step 7: 编译与单元测试**

Run: `cd android && ./gradlew :app:compileDebugJavaWithJavac :app:testDebugUnitTest`
Expected: PASS。

- [ ] **Step 8: Commit**

```bash
git add android/app/src/main/res/layout/activity_main.xml android/app/src/main/java/com/addispatcher/tv/MainActivity.java android/app/src/main/java/com/addispatcher/tv/core/DebugStatus.java android/app/src/main/java/com/addispatcher/tv/core/StatusText.java android/app/src/test/java/com/addispatcher/tv/StatusTextTest.java
git commit -m "feat: show api and mqtt status rows"
```

### Task 7: 契约文档与端到端验收

**Files:**
- Modify: `docs/architecture/api-contract.md`
- Modify: `docs/architecture/mqtt-topics.md`
- Modify: `docs/architecture/database-schema.md`（如 Task 1 未新增列则只补充窗口说明）
- Test: 手工端到端步骤（本任务无新增自动化测试）

**Interfaces:**
- Consumes: 前六任务全部接口与 UI。
- Produces: 可复核的验收记录：未配置 MQTT、配置 MQTT、详情刷新 ack 成功、详情刷新超时、播放页双行状态五种场景。

- [ ] **Step 1: 更新接口文档**

在 `docs/architecture/api-contract.md`：
- 心跳默认 `10`，最小 `10`；
- `report/status` 请求体补充 `msg_id`、`mqtt_online`；
- `POST /api/admin/devices/{id}/cmd` 成功响应补充 `data.msg_id`；
- 新增 `GET /api/admin/commands/{msg_id}/ack` 说明。

- [ ] **Step 2: 更新 MQTT 文档**

在 `docs/architecture/mqtt-topics.md` 明确：
- `report_now` 的设备行为是先 HTTP `report/status` 再 MQTT ack；
- ack 的 `msg_id` 必须与 cmd 一致；
- `ok` 仅表示 HTTP 状态上报成功。

- [ ] **Step 3: 更新数据库说明**

在 `docs/architecture/database-schema.md` 补充 API 在线窗口为 `max(3*heartbeat,30s)`，本变更不新增列。

- [ ] **Step 4: 运行全量自动化测试**

Run:
```bash
(cd backend && go test ./... -count=1)
(cd web-admin && npm test -- --run)
(cd android && ./gradlew :app:testDebugUnitTest)
```
Expected: PASS。若某目录尚无测试框架，执行其现有可用测试/构建命令并在提交说明中注明。

- [ ] **Step 5: 手工端到端验收**

按以下顺序验证并记录结果：
1. MQTT 未配置：设备 bootstrap 成功，后台待审核可见，API 在线/MQTT 离线，播放页两行显示正确。
2. 后台配置 MQTT：设备重连，MQTT 行变在线。
3. 设备详情刷新：下发 `report_now`，设备上报完整状态并回 ack，后台提示已刷新且详情时间变化。
4. 手动停止 MQTT 或让设备离线：详情刷新超时，后台提示“设备未响应，展示的是上次状态”。
5. 播放页状态区：固定两行，不再用单个“在线/离线”覆盖。

- [ ] **Step 6: Commit**

```bash
git add docs/architecture/api-contract.md docs/architecture/mqtt-topics.md docs/architecture/database-schema.md
git commit -m "docs: update dual channel status contract"
```
