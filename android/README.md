# android — Android 原生 Java 终端

广告播控平台播放终端。技术栈：纯 Java + 系统控件，`minSdk 19 / targetSdk 24 / compileSdk 34`，不引入 AndroidX/Kotlin。

## 构建

前置：JDK 17、Android SDK（platforms/android-34 + build-tools/34.0.0）。

```bash
# 配置 local.properties 指向 SDK
echo "sdk.dir=D:\\Android\\Sdk" > local.properties
# 使用项目自带的 gradle wrapper（已指向腾讯镜像）
./gradlew assembleDebug
# 产物 app/build/outputs/apk/debug/app-debug.apk
```

依赖：OkHttp 3.12.12 / Paho MQTT 1.2.5 / Gson 2.8.9（全部 API 19 兼容；图片使用项目自定义 `BitmapLoader`，见 `docs/architecture/android-build-chain.md`）。

## 目录结构

```
android/app/src/main/
├── AndroidManifest.xml
├── java/com/addispatcher/tv/
│   ├── MainActivity.java        # 主界面：TV 播放 + 遥控器导航 + 策略调度
│   ├── SettingsActivity.java    # 设置页
│   ├── core/                    # Config / HttpClient(签名) / SnGenerator / Logs / BootReceiver / Api
│   ├── mqtt/MqttService.java    # MQTT 长连接、指数退避重连、指令解析
│   ├── cache/CacheManager.java  # asset_hash 缓存、淘汰保护集
│   ├── plan/Plan.java           # 策略解析 + plan_hash 持久化
│   ├── player/Player.java       # 图片/视频/网页播放封装
│   ├── report/Reporter.java     # 心跳/事件上报
│   └── update/Updater.java      # APK 自动更新
└── res/                         # 布局 + drawable（深色 TV UI）
```

## UI 设计说明

- **深色 TV 风格**：`#0E141F` 底 + `#16202E` 面板 + `#3B82F6` 强调色 + `#F59E0B` 焦点框。
- **遥控器优先**：上下左右切换焦点、确认/返回键；底部操作栏「设置」「清理缓存」可聚焦，焦点高亮放大。
- **播放界面**：顶部信息栏（状态徽标）+ 底部进度条（视频）；图片轮播、视频、网页三态切换，单容器复用防 OOM。
- 触摸兼容：按钮 clickable，可在触屏直接点按。

## 关键逻辑

- **启动流程**：SN 生成 → bootstrap 上报（携带本地 plan_hash）→ unchanged 直接本地开播 / changed 拉新策略 → 预下载缺失素材 → 播放。
- **缓存淘汰**：保护集 = 当前策略全部 asset_hash，过期/超容量淘汰一律跳过；手动清理只清非保护。
- **MQTT 指令**：plan_switch / volume / reboot / clear_cache / report_now / check_version，过期丢弃，回执 QoS 1。
