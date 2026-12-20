# 排期 + 预加载 + 冲突校验 + 加载事件上报 设计

日期：2026-12-12
状态：待批准

## 1. 意图（Intent & Why）

当前广告（plan）只有「一个素材队列 + 一个时间段」，无法表达：
- 今天播 A、明天播 B
- 上午播 A、下午播 B
- 单设备同时间多广告叠加

本次增量解决四个问题：
1. **预加载开关**：素材是否在策略下发时预下载（减少设备集中下载抢带宽）。
2. **定制排期**：一个广告内含多个「时段（slot）」，每个时段有独立的日期规则、时间段、素材队列。
3. **单设备冲突校验**：同一设备同一时间只允许一个广告生效，冲突时提示。
4. **事件上报**：App 上报资源下载成功/失败、广告时段生效等事件，后台可查。

## 2. 目标 / 非目标 / 反目标

**目标**
- 广告支持多时段排期（每周循环 + 具体日期两种日期规则）。
- 素材可按时段配置是否预加载。
- 保存策略时做冲突校验，冲突返回明确提示并拒绝保存。
- 设备端按时段自动切换播放，上报加载与生效事件。

**非目标**
- 不做跨午夜时段（如 23:00–01:00）——本期限制，时段必须 start_time < end_time。
- 不做时区多租户（单时区，服务器本地时间）。
- 不做素材 CDN 调度、带宽限速——只做「是否预加载」开关。

**反目标（做了就算失败）**
- 冲突校验漏检：同设备同时间出现两个生效广告。
- 预加载导致未播素材误删（必须纳入保护集）。
- 排期改动破坏现有 plan_hash 缓存语义（相同内容不重复下载）。

## 3. 约束

- 沿用现有 `plans` 表与 `business_logs` 表，增量迁移（新增 `0002` 迁移脚本）。
- 设备端 `minSdk 19`，纯 Java，不引入新依赖。
- 优先级不变：单设备 > 分组 > 全局（冲突校验需三层叠加）。
- `plan_hash` 继续作为策略指纹，设备端据此判断变更（新增字段纳入哈希）。

## 4. 方案对比（Approaches）

### 方案 A：plans 主表 + plan_slots 子表（**选定**）

- `plans` 保留主属性（name / scope_type / group_id / device_id / enabled），移除单时段字段。
- 新增 `plan_slots` 子表，一行一个时段：日期规则 + 时间段 + 素材队列 + preload。

| 权衡 | 说明 |
|------|------|
| 优点 | 结构清晰，一个广告多个时段天然表达；时段可独立启停；未来按日期建索引 |
| 缺点 | 多一张表，CRUD 需联表 |

### 方案 B：plans 表内塞 slots_json（JSONB 数组）

| 权衡 | 说明 |
|------|------|
| 优点 | 不改表结构，少一张表 |
| 缺点 | 冲突校验、按日期过滤都要在应用层展开 JSON，难维护；无法对时段做 SQL 级查询 |

### 方案 C：时段扁平化（一个时段即一条广告）

| 权衡 | 说明 |
|------|------|
| 优点 | 最简单 |
| 缺点 | 违背「一个广告」的管理心智，同广告多时段变成多个广告，管理混乱 |

**选定 A**：冲突校验虽在应用层做（需三层展开），但子表让 CRUD 与未来扩展（如按日期清理历史时段）更干净。

## 5. 数据模型

### 5.1 新表 `plan_slots`

```sql
CREATE TABLE IF NOT EXISTS plan_slots (
    id BIGSERIAL PRIMARY KEY,
    plan_id BIGINT NOT NULL REFERENCES plans(id) ON DELETE CASCADE,
    date_type SMALLINT NOT NULL DEFAULT 0,   -- 0=每周循环 1=具体日期
    weekdays JSONB NOT NULL DEFAULT '[]',    -- date_type=0 时：如 [1,2,3,4,5]（1=周一 … 7=周日）
    date DATE,                               -- date_type=1 时：如 2026-12-25
    start_time VARCHAR(5) NOT NULL DEFAULT '00:00',  -- HH:MM
    end_time VARCHAR(5) NOT NULL DEFAULT '23:59',    -- HH:MM，必须 > start_time
    items_json JSONB NOT NULL DEFAULT '[]',  -- 素材队列（结构同现有 PlanItem）
    preload BOOLEAN NOT NULL DEFAULT true,   -- 是否预加载
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_plan_slots_plan ON plan_slots(plan_id);
```

### 5.2 `plans` 表调整（迁移内 ALTER）

- 移除：`items_json`、`start_at`、`end_at`（迁到 slots）。
- 保留：`id`、`name`、`scope_type`、`group_id`、`device_id`、`plan_hash`、`enabled`。
- `plan_hash` 改由「所有 slot」规范化计算（见 5.3）。

> 迁移策略：`0002` 脚本将旧 `plans.items_json/start_at/end_at` 数据**平移**为一条 `plan_slots`（date_type=0、weekdays=[]、start/end 取原值或全天），保证升级不丢数据。

### 5.3 plan_hash 计算

规范化对象 = `{name, scope_type, group_id, device_id, slots:[{date_type, weekdays, date, start_time, end_time, items(仅 asset_hash), preload}]}`，key 排序、去 null 后 SHA-256。规则延续 CLAUDE.md 3.2（只引用 asset_hash，不写入域名/临时 URL）。

## 6. 冲突校验（三层叠加）

### 6.1 校验对象

对某设备 `D`，取三层生效策略的所有 enabled slot：
- 全局（scope=0）
- 该设备分组（scope=1）
- 单设备（scope=2，device=D）

### 6.2 时间重叠判定

两个 slot A、B 冲突当且仅当：
1. **日期有交集**：
   - 每周 vs 每周：weekdays 数组有交集。
   - 每周 vs 具体：具体日期的星期 ∈ 每周的 weekdays。
   - 具体 vs 具体：date 相等。
2. **时间区间重叠**：`A.start_time < B.end_time && B.start_time < A.end_time`（半开区间，边界相接不算冲突，如 A 12:00 结束、B 12:00 开始不冲突）。

### 6.3 校验时机与行为

- **保存策略时**（创建/更新），对该策略 scope 覆盖的每个设备执行三层叠加校验。
- 发现冲突 → **拒绝保存**，HTTP 400，返回冲突详情（两个冲突 slot 的描述：所属广告名、日期规则、时间段）。
- 前端弹窗展示冲突详情，管理员调整后重试。

### 6.4 边界

- 全局/分组策略保存时，若覆盖设备数量很大，校验可能较重；本期设备规模（企业内部电视）可接受全量扫描。若未来量大再引入「受影响设备缓存」。

## 7. 设备端返回结构（bootstrap / plan）

```json
{
  "plan_hash": "...",
  "name": "示例广告",
  "slots": [
    {
      "date_type": 0,
      "weekdays": [1,2,3,4,5],
      "date": null,
      "start_time": "09:00",
      "end_time": "12:00",
      "preload": true,
      "items": [
        {"type":1,"asset_hash":"<hash>","duration":8,"url":"/api/asset/<hash>"}
      ]
    }
  ]
}
```

## 8. 设备端调度逻辑

1. **加载**：bootstrap/plan 拿到 slots 后，按 `preload=true` 的 slot 预下载素材（进入保护集）。
2. **选时段**：每分钟（或每 30s）判断当前本地时间命中的 slot（日期规则 + 时间区间）；命中变化时切换播放队列。
3. **preload=false 的时段**：到点命中时才下载素材，下载完成前播放占位/上一时段（避免黑屏）。
4. **保护集**：所有 slot 的 asset_hash 都纳入保护集，未播素材不被淘汰误删。
5. **事件上报**：
   - 资源下载成功/失败 → `asset_download`（extra 含 asset_hash、slot 描述、success）。
   - 时段即将生效（命中前上报一次）→ `slot_activate`（extra 含日期规则、时间段）。

## 9. 新增业务事件枚举

在 `business_logs.event_type` 扩展两个值（VARCHAR，无需迁移）：

- `asset_download`：资源下载成功/失败
- `slot_activate`：广告时段生效（生效前上报）

同时更新 CLAUDE.md 4.2 枚举清单与前端事件类型下拉。

## 10. 涉及改动清单

| 端 | 文件/模块 | 改动 |
|----|-----------|------|
| 后端 | `migrations/0002_plan_slots.sql` | 新表 + plans 平移 |
| 后端 | `model.go` | 新增 PlanSlot；Plan 去掉单时段字段 |
| 后端 | `store.go` | plan_slots CRUD、按设备取三层策略+slots |
| 后端 | `service/hash.go` | plan_hash 纳入 slots |
| 后端 | `service/conflict.go`（新增） | 三层叠加冲突校验 |
| 后端 | `api/admin.go` | 策略保存时校验、plan_slots 增删改查 |
| 后端 | `api/device.go` | bootstrap/plan 返回 slots 结构 |
| 前端 | `Plans.vue` | 多时段编辑器（时段列表 + 日期规则 + 时间段 + 素材队列 + preload 开关）+ 冲突提示弹窗 |
| App | `plan/Plan.java` | 解析多时段、本地缓存 slots |
| App | `MainActivity.java` | 时段调度、预加载、事件上报 |
| App | `report/Reporter.java` | 新增 asset_download / slot_activate 上报方法 |

## 11. 验收口径

1. 后台可配「每周循环 + 具体日期」两类时段，一个广告多时段。
2. 保存冲突策略被拒，前端弹窗显示冲突详情。
3. 三层叠加：全局 + 分组 + 单设备同时覆盖某设备时，冲突能被检出。
4. 设备端按当前时间自动切换时段；preload=true 预下载、false 到点再下。
5. 后台业务日志可查 `asset_download` / `slot_activate` 事件。
6. plan_hash 变化仍能触发设备重新拉取；不变则 unchanged。

## 12. 我的调用（已按默认决定，可提异议）

- 冲突时**拒绝保存**（而非仅警告）——因为需求要求「确保同一时间只有一个广告生效」，硬约束最稳妥。
- 时间段表达用 `HH:MM` 字符串 + `start < end`，不支持跨午夜。
- 预加载素材与所有时段素材**统一纳入保护集**，避免误删。
