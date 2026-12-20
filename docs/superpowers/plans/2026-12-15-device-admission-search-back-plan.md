# Device Admission, Expiry, Search, and Back Key Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Harden device admission and add practical search/back-navigation compatibility across backend, web admin, and Android client.

**Architecture:** Backend remains the authority: pending devices are filtered by last report time and receive no MQTT configuration; web lists pass server-side `search` query parameters; Android routes all BACK key paths through one debounced handler. This avoids client-side bypasses and pagination inconsistencies.

**Tech Stack:** Go + PostgreSQL, Vue3 + Element Plus, Android Java (minSdk 19, targetSdk 24).

**Spec:** `docs/superpowers/specs/2026-12-15-device-admission-search-back-design.md`

## Global Constraints

- Android baseline remains `minSdk 19`; current `targetSdk 24` must not be lowered.
- Device statuses: `0=pending`, `1=managed`, `2=disabled`, `3=removed`.
- Pending-device expiry is display/query filtering only; do not delete rows or mutate status.
- MQTT configuration must not be returned to devices whose status is not `1`.
- Search must be server-side and compatible with current pagination.
- Web search debounce is 300ms.
- Back hint text is exactly `再次返回即可退出`; hint duration is 3 seconds.
- Use pwsh 7.6 or Git Bash for commands; use WSL for deployment.

## Review Focus

- Pending device stops reporting for 61 seconds: it must disappear from the pending list but remain in the database; test the store query/time boundary.
- Pending device bootstrap/config: response must contain no usable MQTT broker/port/username/password; test the API payload.
- Search with pagination: searching must apply before LIMIT/OFFSET; test each list query with `search`.
- Android one back gesture delivering both ACTION_DOWN and `onBackPressed`: must show hint only once; test debounce path.
- WebView back: if the ad is a web item with history, BACK must go back in WebView instead of showing exit hint; test priority.

---

### Task 1: Backend pending expiry and MQTT redaction

**Files:**
- Modify: `backend/internal/store/store.go`
- Modify: `backend/internal/api/device.go`
- Test: `backend/internal/api/device_status_test.go`
- Test: add `backend/internal/store/device_pending_test.go` only if an existing DB test harness is available; otherwise cover SQL predicate with a focused unit helper test.

**Interfaces:**
- Consumes: existing `Store.ListDevices`, existing bootstrap/config handlers, existing `mqttConfig` settings.
- Produces: `pendingDeviceFreshness = time.Minute`; pending list query excludes stale pending devices; bootstrap/config outputs empty MQTT fields for non-managed devices.

- [ ] **Step 1: Write failing API tests for MQTT redaction**

Add tests asserting:
- managed device bootstrap/config contains MQTT broker fields;
- pending, disabled, and removed device bootstrap/config contain empty/redacted MQTT fields;
- non-MQTT fields are still present.

- [ ] **Step 2: Run tests to verify they fail**

Run with Git Bash:

```bash
cd /d/work/abell-ab-dispatcher/backend
go test ./internal/api -run 'Test.*Mqtt.*Pending|Test.*MqttRedact' -count=1
```

Expected: FAIL because redaction is not implemented.

- [ ] **Step 3: Implement backend redaction and pending freshness**

Implement:
- a helper such as `func mqttPayloadForStatus(raw map[string]any, status int) map[string]any`;
- status check before returning MQTT config from bootstrap/config;
- store-side pending list predicate using `last_online_at >= now() - interval '1 minute'`.

- [ ] **Step 4: Run focused tests**

```bash
cd /d/work/abell-ab-dispatcher/backend
go test ./internal/api ./internal/store -count=1
```

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/internal/store/store.go backend/internal/api/device.go backend/internal/api/device_status_test.go
git commit -m "fix: tighten device admission and mqtt config"
```

---

### Task 2: Backend server-side search for devices, plans, assets

**Files:**
- Modify: `backend/internal/store/store.go`
- Modify: `backend/internal/api/admin.go`
- Test: add focused query tests where harness exists; otherwise extend existing API tests.

**Interfaces:**
- Consumes: existing list handlers and store list functions.
- Produces: query parameter `keyword` for device, plan, and asset list endpoints; store list functions accept a keyword string and apply filters before pagination. Existing assets endpoint already uses `keyword`; devices and plans adopt the same name.

- [ ] **Step 1: Write failing tests for search parsing and query behavior**

Assertions:
- `keyword` query parameter is parsed in admin list handlers;
- devices search matches SN, name, remark, group name, IP/public IP;
- plans search matches name, plan hash, bound group name, and bound device SN/name;
- assets search matches name, remark, and `asset_hash`.

- [ ] **Step 2: Run tests to verify they fail**

```bash
cd /d/work/abell-ab-dispatcher/backend
go test ./internal/api ./internal/store -run 'Test.*Search' -count=1
```

Expected: FAIL.

- [ ] **Step 3: Implement search parameters**

Implementation constraints:
- Add `keyword string` to relevant store list functions; keep existing offset/limit int parameters.
- `ListDevices(ctx, status *int, keyword string, offset, limit int)` must apply `(status = $1 AND pending freshness)` or keyword conditions before `LIMIT/OFFSET`.
- `ListPlans(ctx, keyword string)` is unfiltered today; add keyword filtering before returning plans.
- `ListAssetsFiltered` already has `keyword`; extend its `ILIKE` predicate to name, remark, and asset hash.
- Apply `ILIKE '%' || $n || '%'` before `LIMIT/OFFSET`.
- Empty keyword must preserve current behavior.
- Avoid changing response shape.

- [ ] **Step 4: Run tests**

```bash
cd /d/work/abell-ab-dispatcher/backend
go test ./internal/api ./internal/store -count=1
```

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/internal/store/store.go backend/internal/api/admin.go
git commit -m "feat: add admin list search"
```

---

### Task 3: Web admin search and approval prompt

**Files:**
- Modify: `web-admin/src/views/Devices.vue`
- Modify: `web-admin/src/views/Plans.vue`
- Modify: `web-admin/src/views/Assets.vue`
- Modify: `web-admin/src/api/http.js` or existing request utility if needed.

**Interfaces:**
- Consumes: backend list endpoints accepting `search`.
- Produces: search input state in each page (`search`, `searchTimer`) and `load()` includes `search`.

- [ ] **Step 1: Add failing frontend assertions or manual verification checklist**

Because this repo has no established frontend unit test setup, use a manual checklist recorded in the implementation notes:
- Devices.vue search box exists and calls API with `keyword`;
- Devices.vue "刷新状态" action is visible only when the managed-device tab is active;
- Plans.vue search box exists and calls API with `keyword`;
- Assets.vue existing search box calls backend with `keyword`, whose SQL matches remark and hash;
- Approval confirm text includes device name and SN.

- [ ] **Step 2: Verify current UI does not satisfy checklist**

Run build and inspect current source:

```bash
cd /d/work/abell-ab-dispatcher/web-admin
npm run build
```

Expected: build passes, but checklist items are absent.

- [ ] **Step 3: Implement UI changes**

Implementation constraints:
- Use existing Element Plus input/button/table patterns.
- Debounce input by 300ms and reset page to 1 before reload where pagination exists.
- Devices.vue and Plans.vue add `keyword` to `load()` params; Plans.vue has no pagination today, so do not add pagination in this task.
- Devices.vue wraps the existing "刷新状态" action with `v-if="statusTab === 1"`.
- Assets.vue keeps its existing keyword input and only changes placeholder/copy if needed.
- Approval confirmation text: `确定审核通过设备【{name}】({sn}) 吗？`
- Name fallback order: `row.name`, `row.remark`, `未命名设备`.

- [ ] **Step 4: Build and manually verify**

```bash
cd /d/work/abell-ab-dispatcher/web-admin
npm run build
```

Expected: PASS. Manual smoke test in browser for each search box and approval prompt.

- [ ] **Step 5: Commit**

```bash
git add web-admin/src/views/Devices.vue web-admin/src/views/Plans.vue web-admin/src/views/Assets.vue
git commit -m "feat: add admin search and device approval label"
```

---

### Task 4: Android unified back key handling

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Modify: `android/app/src/main/res/layout/activity_main.xml` if hint copy needs final alignment.

**Interfaces:**
- Consumes: existing `Player.handleBack()`, `exitHintVisible`, `showExitHint()`, `hideExitHint`.
- Produces: `private boolean handleBackPressed()` that all BACK paths call, plus `lastBackEventMs` debounce.

- [ ] **Step 1: Add or extend Android unit-testable logic if a harness exists**

Because this repo has no established Android unit test harness, use a manual checklist:
- `dispatchKeyEvent(ACTION_DOWN, KEYCODE_BACK)` shows hint once.
- `onKeyDown(KEYCODE_BACK)` shows hint once.
- `onBackPressed()` shows hint once.
- one gesture producing multiple events does not immediately exit.

- [ ] **Step 2: Inspect current behavior**

```bash
cd /d/work/abell-ab-dispatcher/android
./gradlew :app:compileDebugJavaWithJavac
```

Expected: PASS, but BACK paths are not unified.

- [ ] **Step 3: Implement unified handler**

Implementation constraints:
- Preserve WebView history priority via `player.handleBack()`.
- Debounce duplicate BACK events within 250ms.
- First accepted BACK: `showExitHint()`.
- Accepted BACK while `exitHintVisible`: `finish()`.
- Hint duration remains 3 seconds.
- Hint copy remains `再次返回即可退出`.

- [ ] **Step 4: Build release APK**

```bash
cd /d/work/abell-ab-dispatcher/android
./gradlew :app:assembleRelease
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/addispatcher/tv/MainActivity.java android/app/src/main/res/layout/activity_main.xml
git commit -m "fix: unify android back key handling"
```

---

### Task 5: Redeploy and repackage

**Files:** None.

**Interfaces:**
- Consumes: passing backend/web/android builds.
- Produces: refreshed Docker images/containers and release APK.

- [ ] **Step 1: Deploy backend/web**

Run via WSL as the user requires:

```bash
wsl.exe -d Ubuntu-26.04 -- bash -lc 'cd /mnt/d/work/abell-ab-dispatcher/compose && docker compose down && docker compose up -d --build'
```

Expected: containers start.

- [ ] **Step 2: Verify endpoints on configured port**

```bash
wsl.exe -d Ubuntu-26.04 -- bash -lc 'curl -sS --max-time 10 -i http://127.0.0.1:28080/api/time; curl -sS --max-time 10 -o /dev/null -w "%{http_code}\n" http://127.0.0.1:28080/'
```

Expected: `/api/time` returns HTTP 200; `/` returns 200.

- [ ] **Step 3: Verify APK metadata**

```bash
cd /d/work/abell-ab-dispatcher/android
'D:/Android/Sdk/build-tools/35.0.0/aapt.exe' dump badging app/build/outputs/apk/release/ad_dispatcher_1.1.1.apk | grep -E "package:|sdkVersion:|targetSdkVersion:"
```

Expected:
```text
sdkVersion:'19'
targetSdkVersion:'24'
```

- [ ] **Step 4: Final status**

```bash
git status --short
```

Expected: no unintended untracked temporary screenshots remain.
