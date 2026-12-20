# 排期 + 预加载 + 冲突校验 + 加载事件上报 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 广告支持多时段排期（每周循环 + 具体日期）、素材预加载开关、单设备三层叠加冲突校验、资源加载/时段生效事件上报。

**Architecture:** 后端 `plans` 主表 + 新增 `plan_slots` 子表（一个广告多时段）；冲突校验为纯函数（service 层），保存时对覆盖设备做三层叠加扫描；设备端按时段命中自动切换并上报事件。

**Tech Stack:** Go 1.22（标准库 testing）/ PostgreSQL / Vue3 + Element Plus / Android Java（minSdk 19，无新依赖）。

**Spec:** `docs/superpowers/specs/2026-12-12-scheduling-preload-design.md`

## Global Constraints

- 数据库增量迁移：新增 `backend/migrations/0002_plan_slots.sql`，不修改 `0001`。
- `plan_hash` 仍只引用 asset_hash，不写域名/临时 URL（延续 CLAUDE.md 3.2）。
- 时段时间用 `HH:MM` 字符串，约束 `start_time < end_time`，不支持跨午夜。
- 冲突即**拒绝保存**（HTTP 400 + 冲突详情），不是仅警告。
- 具体日期 `date` 字段在 Go 层用 `string`（格式 `2006-01-02`），避免时区坑。
- 三层叠加：全局 + 分组 + 单设备，`enabled=false` 的 slot 不参与校验。
- Go 测试用标准库 `testing`，不引入新依赖；前端/Android 用构建验证（项目无测试框架）。

## Review Focus

1. **边界相接不误判**：A `12:00` 结束、B `12:00` 开始 → 不算冲突。
2. **具体日期 vs 每周循环交集**：具体日期（如 2026-12-25 周五）与 weekdays `[5]` 相交 → 冲突；与 `[1]` 不相交。
3. **同 plan 内部 slot 冲突也检出**：不只跨 plan。
4. **禁用 slot 不参与校验**：`enabled=false` 的 slot 被忽略。
5. **weekdays 顺序无关的哈希**：`[1,5]` 与 `[5,1]` 产生相同 plan_hash。

---

### Task 1: 数据库迁移 + model 层

**Files:**
- Create: `backend/migrations/0002_plan_slots.sql`
- Modify: `backend/internal/model/model.go`（Plan 改 slots、新增 PlanSlot）

**Interfaces:**
- Produces: `model.PlanSlot`（字段见下）、`model.Plan.Slots []PlanSlot`（移除 `Items/StartAt/EndAt`）。

- [ ] **Step 1: 写迁移脚本 `0002_plan_slots.sql`**

创建 `plan_slots` 表（字段与索引按 spec 5.1）；将旧 `plans` 的 `items_json/start_at/end_at` 平移为一条 slot（`date_type=0, weekdays='[]'`，`start_time/end_time` 取原值，无 start_at 则 `00:00`/`23:59`）；然后 `ALTER TABLE plans DROP COLUMN items_json, DROP COLUMN start_at, DROP COLUMN end_at`。

- [ ] **Step 2: 在 model.go 定义 PlanSlot 并改 Plan**

```go
type PlanSlot struct {
    ID        int64      `json:"id"`
    PlanID    int64      `json:"plan_id"`
    DateType  int        `json:"date_type"` // 0=每周循环 1=具体日期
    Weekdays  []int      `json:"weekdays"`
    Date      string     `json:"date"`      // date_type=1 时 "2006-01-02"
    StartTime string     `json:"start_time"` // "HH:MM"
    EndTime   string     `json:"end_time"`
    Items     []PlanItem `json:"items"`
    Preload   bool       `json:"preload"`
    Enabled   bool       `json:"enabled"`
    CreatedAt time.Time  `json:"created_at"`
    UpdatedAt time.Time  `json:"updated_at"`
}
```

`Plan` 删除 `Items/StartAt/EndAt`，加 `Slots []PlanSlot`。

- [ ] **Step 3: 编译验证**

Run: `cd backend && go build ./...`
Expected: 编译失败（store/api 引用旧字段）——预期，后续任务修复。

- [ ] **Step 4: Commit**

`git commit -m "feat(backend): 新增 plan_slots 迁移与 model 层"`

---

### Task 2: plan_hash 纳入 slots

**Files:**
- Modify: `backend/internal/service/hash.go`
- Test: `backend/internal/service/hash_test.go`（新建）

**Interfaces:**
- Consumes: `model.Plan`（含 Slots）、`model.PlanSlot`
- Produces: `func PlanHash(p *model.Plan) string`（替换现有 `PlanHash(items []PlanItem)`）

- [ ] **Step 1: 写失败测试**

```go
func TestPlanHashWeekdayOrderInsensitive(t *testing.T) {
    a := model.Plan{Name:"x", ScopeType:0, Slots: []model.PlanSlot{
        {DateType:0, Weekdays:[]int{1,5}, StartTime:"09:00", EndTime:"12:00", Items:[]model.PlanItem{{Type:1,AssetHash:"h1"}}, Preload:true},
    }}
    b := model.Plan{Name:"x", ScopeType:0, Slots: []model.PlanSlot{
        {DateType:0, Weekdays:[]int{5,1}, StartTime:"09:00", EndTime:"12:00", Items:[]model.PlanItem{{Type:1,AssetHash:"h1"}}, Preload:true},
    }}
    if PlanHash(&a) != PlanHash(&b) { t.Fatal("weekday order must not affect hash") }
}
```

再写一个 `TestPlanHashChangesWhenPreloadChanges`：改 `Preload` 后哈希不同。

- [ ] **Step 2: 运行确认失败**

Run: `cd backend && go test ./internal/service/ -run TestPlanHash -v`
Expected: FAIL（PlanHash 签名还是旧版）

- [ ] **Step 3: 实现 `PlanHash(p *model.Plan) string`**

规范化对象 = `{name, scope_type, group_id, device_id, slots:[{date_type, weekdays(排序后), date, start_time, end_time, items(仅 asset_hash 等), preload, enabled}]}`。需扩展 `canonicalJSON` 支持 `[]int`、`bool`、`string` 类型（当前只支持 map/[]map/默认 fmt）。weekdays 先 sort。

- [ ] **Step 4: 运行通过**

Run: `cd backend && go test ./internal/service/ -run TestPlanHash -v`
Expected: PASS

- [ ] **Step 5: 更新调用处**（`api/admin.go` 两处 `service.PlanHash(p.Items)` 改 `service.PlanHash(p)`），编译

Run: `cd backend && go build ./...`
Expected: 通过

- [ ] **Step 6: Commit**

`git commit -m "feat(backend): plan_hash 纳入 slots 并保证 weekday 顺序无关"`

---

### Task 3: store 层 plan_slots CRUD + 三层查询

**Files:**
- Modify: `backend/internal/store/store.go`（重写 plans 段）
- Test: `backend/internal/store/store_test.go`（可选，若无需真库则跳过测试，改编译验证）

**Interfaces:**
- Consumes: `model.Plan`、`model.PlanSlot`
- Produces:
  - `func (s *Store) ListPlans(ctx) ([]model.Plan, error)`（含 Slots）
  - `func (s *Store) GetPlan(ctx, id int64) (*model.Plan, error)`
  - `func (s *Store) CreatePlan(ctx, p *model.Plan) (int64, error)`（事务内插入 plan + slots）
  - `func (s *Store) UpdatePlan(ctx, p *model.Plan) error`（事务内更新 plan + 重建 slots）
  - `func (s *Store) DeletePlan(ctx, id int64) error`（ON DELETE CASCADE 已处理 slots）
  - `func (s *Store) ResolvePlansForDevice(ctx, deviceID int64, groupID *int64) ([]model.Plan, error)`（**三层全部**返回，不再只取最高优先级单个）

- [ ] **Step 1: 实现 ListPlans/GetPlan 联查 slots**

每个 plan 查询后，用 `plan_id` 查 `plan_slots` 填充 `p.Slots`（items_json 反序列化为 `[]PlanItem`）。

- [ ] **Step 2: 实现 CreatePlan/UpdatePlan 事务**

CreatePlan：插入 plans 后逐个插入 slots（用 `RETURNING id`）。UpdatePlan：`DELETE FROM plan_slots WHERE plan_id=$1` 后重建。签名去掉旧的 `itemsJSON []byte` 参数。

- [ ] **Step 3: 实现 ResolvePlansForDevice（三层全部）**

返回所有 enabled 的三层 plan（单设备 + 分组 + 全局），各带 Slots；不再按优先级裁剪到单个。此函数供设备端下发（仍需优先级选择）与冲突校验（需全部）共用——设备下发优先级选择逻辑另在 service 层处理。

- [ ] **Step 4: 更新调用处并编译**

修改 `api/admin.go`（CreatePlan/UpdatePlan/ListPlans/GetPlan/PushPlan 调用）、`api/device.go`（ResolvePlanForDevice→新函数）。`CountAssetRefs` 改为查 `plan_slots.items_json`。

Run: `cd backend && go build ./...`
Expected: 通过

- [ ] **Step 5: Commit**

`git commit -m "feat(backend): store 层 plan_slots CRUD 与三层查询"`

---

### Task 4: 冲突校验（service/conflict.go）

**Files:**
- Create: `backend/internal/service/conflict.go`
- Test: `backend/internal/service/conflict_test.go`

**Interfaces:**
- Produces:
  ```go
  type SlotRef struct {
      PlanID, PlanName string // 展示用
      DateType int; Weekdays []int; Date string
      StartTime, EndTime string
  }
  type Conflict struct { A, B SlotRef }
  func FindConflicts(slots []SlotRef) []Conflict
  ```
  `slots` 已过滤 `enabled`（调用方保证），FindConflicts 纯函数。

- [ ] **Step 1: 写失败测试（覆盖 Review Focus 1-4）**

```go
func TestBoundaryTouchingNotConflict(t *testing.T) {
    slots := []SlotRef{
        {DateType:0, Weekdays:[]int{1}, StartTime:"09:00", EndTime:"12:00"},
        {DateType:0, Weekdays:[]int{1}, StartTime:"12:00", EndTime:"14:00"},
    }
    if len(FindConflicts(slots)) != 0 { t.Fatal("touching boundary must not conflict") }
}
func TestSpecificDateVsWeeklyIntersection(t *testing.T) {
    // 2026-12-25 是周五(5)：与 [5] 冲突，与 [1] 不冲突
}
func TestSamePlanSlotsConflict(t *testing.T) { /* 同 plan 两 slot 重叠 → 冲突 */ }
```

- [ ] **Step 2: 运行确认失败**

Run: `cd backend && go test ./internal/service/ -run TestBoundary -v` 等
Expected: FAIL（conflict.go 不存在）

- [ ] **Step 3: 实现 FindConflicts**

日期交集：每周 vs 每周=weekdays 交集非空；每周 vs 具体=具体日期的星期 ∈ weekdays（用 `time.Parse("2006-01-02", date)` 取 `Weekday()`）；具体 vs 具体=Date 相等。时间重叠：`A.StartTime < B.EndTime && B.StartTime < A.EndTime`（字符串比较对 HH:MM 有效）。双重循环 O(n²) 即可。

- [ ] **Step 4: 运行通过**

Run: `cd backend && go test ./internal/service/ -run 'TestBoundary|TestSpecificDate|TestSamePlan' -v`
Expected: PASS

- [ ] **Step 5: Commit**

`git commit -m "feat(backend): 冲突校验纯函数（日期交集+时间重叠）"`

---

### Task 5: API 层接入（admin 校验 + device 下发 slots）

**Files:**
- Modify: `backend/internal/api/admin.go`
- Modify: `backend/internal/api/device.go`
- Modify: `backend/internal/bizlog/bizlog.go`（新增事件常量）

**Interfaces:**
- Consumes: `service.FindConflicts`、`store.ResolvePlansForDevice`
- Produces: 新增 `service.CollectConflictsForDevice`（或直接在 admin 内联三层展开）——见 Step 3。

- [ ] **Step 1: bizlog 新增事件常量**

`AssetDownload = "asset_download"`、`SlotActivate = "slot_activate"`。

- [ ] **Step 2: parsePlanBody 改解析 slots**

请求体改为 `{name, scope_type, group_id, device_id, enabled, slots:[{date_type, weekdays, date, start_time, end_time, items, preload, enabled}]}`。返回 `*model.Plan`（含 Slots），不再返回 itemsJSON。校验每个 slot `start_time < end_time`、weekdays 值 ∈ [1,7]、date 格式合法。

- [ ] **Step 3: 保存前冲突校验**

新增 `service.ValidatePlanNoConflict(ctx, store, plan) ([]Conflict, error)`：展开该 plan scope 覆盖的所有设备，对每设备三层叠加收集 enabled slots（含待保存 plan 的 slots），调 `FindConflicts`，返回冲突。admin 的 CreatePlan/UpdatePlan 调用它，冲突则 `JSON(w, 400, 400, "存在时间冲突", conflicts, traceID)` 拒绝保存。

- [ ] **Step 4: device.go 下发 slots 结构**

`planPayload` 改为输出 `{plan_hash, name, slots:[{date_type, weekdays, date, start_time, end_time, preload, items:[...]}]}`（items 内含 asset_hash + url）。Bootstrap/Plan 改用 `ResolvePlansForDevice` 后按优先级（单设备>分组>全局）选一个 plan 下发。

- [ ] **Step 5: 编译 + 全量测试**

Run: `cd backend && go build ./... && go vet ./... && go test ./...`
Expected: 全通过

- [ ] **Step 6: Commit**

`git commit -m "feat(backend): 保存策略冲突校验拒绝 + 设备端下发 slots"`

---

### Task 6: 前端 Plans.vue 多时段编辑器 + 冲突提示

**Files:**
- Modify: `web-admin/src/views/Plans.vue`

**Interfaces:**
- Consumes: `POST/PUT /api/admin/plans` 新 body（slots 结构）、冲突 400 响应 `data` 为冲突数组。

- [ ] **Step 1: 时段列表 UI**

广告编辑弹窗内改为「时段列表」：每时段一行，含日期规则（每周多选 / 具体日期）、时间段（两个时间选择器）、预加载开关、素材队列（复用现有素材添加逻辑）、启用开关、删除按钮；「+ 添加时段」按钮。

- [ ] **Step 2: 保存时组装新 body**

提交 `slots` 数组（weekdays 用 `[1,2,3,4,5]` 数字，date 用 `"YYYY-MM-DD"`，items 复用现有 PlanItem 结构）。

- [ ] **Step 3: 冲突提示弹窗**

保存返回 400 且 `data` 为数组时，弹 `ElMessageBox.alert` 列出冲突详情（每个冲突：广告名 A 与 B 的日期规则 + 时间段）。

- [ ] **Step 4: 构建验证**

Run: `cd web-admin && npm run build`
Expected: 通过

- [ ] **Step 5: Commit**

`git commit -m "feat(web-admin): 多时段排期编辑器 + 冲突提示"`

---

### Task 7: App 端多时段调度 + 事件上报

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/plan/Plan.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/report/Reporter.java`

**Interfaces:**
- Consumes: bootstrap/plan 返回的 `slots` 结构。
- Produces: `Plan.Slot` 内部类（dateType/weekdays/date/startTime/endTime/items/preload）、`MainActivity` 时段调度、`Reporter.assetDownload(...)` 与 `Reporter.slotActivate(...)`。

- [ ] **Step 1: Plan.java 解析 slots**

`Plan.parse` 改为解析 `slots` 数组 → `List<Slot>`；`Plan.assetHashes()` 汇总所有 slot 的 asset_hash（保护集）；本地 plan_hash 持久化逻辑不变。

- [ ] **Step 2: MainActivity 时段调度**

新增 `findActiveSlot()`：用 `java.util.Calendar` 拿当前星期 + `HH:MM`，匹配 `date_type=0`（weekdays 含今天且时间在区间）或 `date_type=1`（date==今天且时间在区间）。每 30s 轮询，命中 slot 变化时切换播放队列。`preload=true` 的 slot 在 applyPlan 时预下载（现逻辑已覆盖，改为遍历所有 slot）；`preload=false` 到点再下。

- [ ] **Step 3: Reporter 新增两个上报方法**

```java
public static void assetDownload(String sn, String assetHash, boolean ok, String slotDesc, String error)
public static void slotActivate(String sn, String slotDesc, String startTime, String endTime)
```
均走 `POST /api/device/report/event`，event_type 分别为 `asset_download`/`slot_activate`。

- [ ] **Step 4: 接入上报**

下载成功/失败后调 `assetDownload`；时段命中（首次激活）调 `slotActivate`。

- [ ] **Step 5: 构建验证**

Run: `cd agent-android && ./gradlew assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

`git commit -m "feat(agent-android): 多时段调度 + 资源加载/时段生效事件上报"`

---

## Self-Review 结果

- **Spec 覆盖**：预加载开关（Task 1/6/7）、排期（Task 1/6/7）、冲突校验（Task 4/5/6）、事件上报（Task 5/7）——全覆盖。
- **类型一致性**：`PlanHash(p *model.Plan)` 全计划统一；`PlanSlot` 字段名（DateType/Weekdays/Date/StartTime/EndTime/Items/Preload/Enabled）在 model/store/service/api 一致；前端 `slots` 字段名与后端 JSON tag 对齐；App `Slot` 内部类字段与 JSON 对齐。
- **Review Focus 5 项**：1-4 在 Task 4 测试覆盖；5 在 Task 2 测试覆盖。
- **比例**：计划长度约为 spec 的一半，无代码誊抄（仅接口签名与测试断言）。
