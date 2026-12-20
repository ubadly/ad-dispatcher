# 版本发布交互与电视遥控器适配 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (native，用户已要求直接开发).

**Goal:** 改 Web 版本发布为模态框流程，修复 Android APK 校验失败，加入更新进度与缓存复用，并补齐电视遥控器交互适配。

**Architecture:** Web 侧用 el-dialog 收集 4 个 multipart 字段（契约不变）。Android 侧 Updater 增加 HTTP 状态校验、下载进度回调、apk_cache 清理；SettingsActivity 改为静默检查 + 入口状态 + 自定义 TV 更新弹窗；主界面/设置页补焦点与返回键策略。

**Tech Stack:** Vue3 + Element Plus、Go、Android Java（minSdk 19）、OkHttp 3.12。

**Spec:** `docs/superpowers/specs/2026-12-15-version-publish-tv-ux-design.md`（本地忽略文件）

## Global Constraints

- Android minSdk 19，Java 优先。
- 更新日志纯文本多行，不引入富文本库，不存 HTML。
- 后端 multipart 契约不变：file/version_name/version_code/changelog。
- 清理缓存必须同时清空 apk_cache。
- docs/ 与 scripts/ 不纳入 Git 管理。

## Review Focus

- APK 下载 URL 必须带 `.apk`，且 Android 对非 200 响应直接报错，避免把错误页当 APK。
- 已缓存 APK 哈希一致时点「更新」直接安装；缓存损坏时重新下载。
- 打开设置页不弹窗，仅更新入口状态；点击入口才弹窗。
- 更新弹窗下载进度条展示，下载完成自动拉起安装。
- 遥控器在设置页可聚焦输入框、可达所有按钮；主界面下键不锁死导航、返回键不误退。

---

### Task 1: 后端 APK 下载 URL 修复

**Files:**
- Modify: `backend/internal/api/device.go:448-471`
- Test: `backend/internal/api/device_status_test.go`（追加）

**Interfaces:**
- Produces: `file_url = "/api/asset/"+hash+".apk"`。

Steps:
- [ ] 写失败测试：AppLatest 响应 file_url 以 `.apk` 结尾。
- [ ] 运行确认失败。
- [ ] 实现 file_url 带 `.apk`。
- [ ] Go 测试通过并提交。

### Task 2: Android Updater 进度与状态校验

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/update/Updater.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/UpdaterTest.java`（新建，纯 JVM 可测部分）

**Interfaces:**
- Produces: `onProgress(int percent)` 回调；`clearCache(Context)`；`downloadLatest` 使用 `file_url`（含 .apk）并校验 HTTP 状态。

Steps:
- [ ] 写失败测试：下载 URL 拼接 `.apk`、HTTP 非 200 报错逻辑（抽可测纯函数）。
- [ ] 运行确认失败。
- [ ] 实现进度回调和状态校验。
- [ ] Android 编译与纯 JVM 测试通过并提交。

### Task 3: Web 版本发布模态框

**Files:**
- Modify: `web-admin/src/views/Versions.vue`
- Test: `web-admin/test/Versions.test.js`（新建）

**Interfaces:**
- Consumes: 后端 `/api/admin/versions` multipart 契约。
- Produces: `openCreate()` / `submitVersion()` / `handleFile()`。

Steps:
- [ ] 写失败测试：submitVersion 构造 FormData 含 4 字段且 file 为 File 实例。
- [ ] 运行确认失败。
- [ ] 实现模态框（版本号/码/多行日志/拖拽点击上传）。
- [ ] Vitest + build 通过并提交。

### Task 4: Android 更新弹窗与入口状态

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/SettingsActivity.java`
- Modify: `android/app/src/main/res/layout/activity_settings.xml`
- Test: 纯 JVM 测试更新状态文案映射。

Steps:
- [ ] 写失败测试：状态文案映射（检查中/有新版/无新版/已最新）。
- [ ] 运行确认失败。
- [ ] 打开页静默检查不弹窗；入口状态更新；点击入口弹更新日志 TV Dialog；点更新后弹窗内进度条；下载完自动安装；缓存复用直接安装。
- [ ] Android 编译与测试通过并提交。

### Task 5: 电视遥控器适配

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/SettingsActivity.java`
- Modify: `android/app/src/main/res/layout/activity_settings.xml`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Modify: `android/app/src/main/res/layout/activity_main.xml`
- Modify: `android/app/src/main/java/com/addispatcher/tv/player/Player.java`

Steps:
- [ ] 设置页输入框可聚焦；全部按钮 nextFocus 导航；btn_retry_mqtt 动态隐藏前清焦点；onBackPressed。
- [ ] MainActivity 下键不抢隐藏按钮焦点；栏显隐联动焦点；onBackPressed 先控制栏再退出；状态层 ScrollView。
- [ ] WebView KEYCODE_BACK 优先处理。
- [ ] Android 编译通过并提交。

### Task 6: 全量验证与交付

Steps:
- [ ] Go/Web/Android 全量测试。
- [ ] Web build、Android assembleRelease（1.1.1 / versionCode 3）。
- [ ] WSL 重新部署验证。
- [ ] 合并、推送、最终审查。
