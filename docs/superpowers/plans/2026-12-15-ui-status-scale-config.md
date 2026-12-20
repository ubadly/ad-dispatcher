# UI 状态角标与显示模式配置 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (native，本任务已由用户要求直接开发).

**Goal:** 改掉 Android 播放页状态角标样式，新增全屏/等比/固定比例/自定义比例/像素的统一显示配置，并同步 Web 配置、策略、设备命令、Android 适配及链接文案。

**Architecture:** 后端用 JSONB/settings 承载全局与策略默认配置，策略项配置随 `plan_slots.items_json` 下发；Web 复用同一配置结构编辑；Android 按“素材项 > 单设备指令 > 策略默认 > 全局默认 > 全屏”解析最终显示配置。状态角标改为无边框紧凑两行，label 常规色、状态色随状态变化。

**Tech Stack:** Go + PostgreSQL JSONB、Vue3 + Element Plus、Android Java（minSdk 19）、Gson、Paho MQTT。

**Spec:** `docs/superpowers/specs/2026-12-15-ui-status-and-scale-config-design.md`（本地忽略文件）

## Global Constraints

- Android `minSdkVersion = 19`，Java 优先。
- 当前是开发阶段，不需要兼容老 APK / 老策略；不保留旧 `scale_mode` 字符串链路。
- 默认显示模式为 `fill`（全屏铺满）。
- 优先级固定：素材项自身 > 单设备指令 > 策略默认 > 全局默认。
- `docs/` 与 `scripts/` 不纳入 Git 管理。
- 图片和视频统一目标区域居中、等比 letterbox，不做裁剪。
- Web 登录页副标题不得再出现 `ad-dispatcher`；Android 设置页项目地址必须带 `https://`。

## Review Focus

- 未配置 MQTT 时角标显示 `MQTT: 未配置` 且为灰色；API 请求成功/失败分别绿色/红色。
- 全局默认改变后，未单独配置的策略项继承新默认值，已配置项目不变。
- 策略默认与素材项配置改变必须改变 `plan_hash`，避免 bootstrap 返回 unchanged 导致设备不更新。
- 设备命令 `scale_mode` 使用 `payload.scale_config`，`reset` 能清除设备级覆盖。
- Android 最终显示配置的优先级必须正确，且比例/像素配置在图片与视频上都不裁剪、不黑屏。

---

### Task 1: 后端显示配置结构与持久化

**Files:**
- Modify: `backend/migrations/0001_init.sql`
- Modify: `backend/internal/model/model.go`
- Modify: `backend/internal/service/hash.go`
- Modify: `backend/internal/api/admin.go`
- Modify: `backend/internal/api/device.go`
- Test: `backend/internal/api/scale_config_test.go`（新建）
- Test: `backend/internal/service/hash_scale_test.go`（新建）

**Interfaces:**
- Produces: `ScaleConfig` 结构（mode/preset/ratio_width/ratio_height/width_px/height_px）；`NormalizeScaleConfig(raw map[string]any) (map[string]any, error)`；plan/global config 下发字段 `default_scale_config` / `scale_config`。

Steps:
- [ ] 写失败测试：规范化 fill/fit/ratio preset/pixel、非法值拒绝、等价比例归一。
- [ ] 运行测试确认失败。
- [ ] 实现规范化函数与模型字段；迁移中给 settings 加默认 `default_scale_mode={"mode":"fill"}`，plans 加 `default_scale_config JSONB`。
- [ ] 后端策略解析/下发、配置读取、plan_hash 纳入新配置。
- [ ] 全量 Go 测试通过并提交。

### Task 2: Web 显示配置 UI 与链接文案

**Files:**
- Modify: `web-admin/src/views/Login.vue`
- Modify: `web-admin/src/layout/Layout.vue`
- Modify: `web-admin/src/views/Config.vue`
- Modify: `web-admin/src/views/Plans.vue`
- Modify: `web-admin/src/views/Devices.vue`
- Create: `web-admin/src/utils/scaleConfig.js`
- Test: `web-admin/test/scaleConfig.test.js`（新建）

**Interfaces:**
- Consumes: 后端 `default_scale_mode`、`default_scale_config`、`scale_config`。
- Produces: `scaleOptions`、`normalizeScaleConfig`、`describeScaleConfig` 前端工具。

Steps:
- [ ] 写失败测试：预设/自定义比例/像素规范化与描述。
- [ ] 运行测试确认失败。
- [ ] 实现工具与表单；登录页副标题改为“多终端广告播控调度平台”；右上角加 GitHub 链接图标。
- [ ] 系统配置、策略编辑、设备命令面板使用同一配置表单。
- [ ] Vitest + Vite build 通过并提交。

### Task 3: Android 状态角标与项目地址

**Files:**
- Modify: `android/app/src/main/res/layout/activity_main.xml`
- Modify: `android/app/src/main/res/layout/activity_settings.xml`
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/StatusText.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/StatusTextTest.java`

Steps:
- [ ] 写失败测试：状态行文案为 `API: 在线/离线`、`MQTT: 在线/离线/未配置`。
- [ ] 运行测试确认失败。
- [ ] 去掉 badge 背景/边框与补充状态行，改为紧凑两行；label 常规色，状态值颜色随状态变化。
- [ ] Android 设置页项目主页改为 `https://github.com/ubadly/ad-dispatcher`。
- [ ] Android 编译与纯 JVM 测试通过并提交。

### Task 4: Android 显示配置解析与播放适配

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/Config.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/Api.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/plan/Plan.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/player/Player.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/report/Reporter.java`
- Create: `android/app/src/main/java/com/addispatcher/tv/core/ScaleConfig.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/ScaleConfigTest.java`

Steps:
- [ ] 写失败测试：优先级解析、ratio/pixel 目标区域计算、reset。
- [ ] 运行测试确认失败。
- [ ] 实现 `ScaleConfig` 解析、设备持久化、策略默认与配置项读取。
- [ ] Player 图片/视频按目标区域居中 letterbox；网页不改。
- [ ] `scale_mode` 指令支持 `scale_config` 与 `reset`，并回 ack。
- [ ] 状态上报携带最终配置与设备覆盖标记。
- [ ] Android 编译与纯 JVM 测试通过并提交。

### Task 5: 全量验证与交付

Steps:
- [ ] Go、Web Vitest、Android Gradle 全量测试。
- [ ] Web build、Android assembleRelease。
- [ ] WSL 中 docker compose 重新部署并访问首页/API。
- [ ] 提交并最终审查。
