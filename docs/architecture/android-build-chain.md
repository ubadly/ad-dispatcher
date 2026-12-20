# Android API 19 Java 构建链 & 依赖版本清单

> 交付物 1。目标：`minSdkVersion = 19`（Android 4.4.3），优先 Java，构建链在国内镜像源可离线/低延迟获取。

## 1.1 构建工具链

| 项 | 版本 | 说明 |
|----|------|------|
| JDK | **17**（或 11） | AGP 7.x 兼容 11/17；8.x 强制 17。优先 17，为后续留升级余地 |
| Gradle | **7.6.4** | 与 AGP 7.4.2 匹配，稳定 |
| Android Gradle Plugin (AGP) | **7.4.2** | 支持 minSdk 19；避免 AGP 8 的强约束 |
| compileSdk | **34** | 编译期 API，不影响运行设备 |
| minSdk | **19** | 硬性约束 |
| targetSdk | **22** | 规避运行时权限；API 19 无运行时权限机制 |
| buildToolsVersion | 34.0.0 | 由 AGP 默认 |

**国内镜像**：`gradle-wrapper.properties` 的 `distributionUrl` 指向腾讯/阿里镜像；`build.gradle` 仓库使用 `maven { url 'https://maven.aliyun.com/repository/google' }` + `central` + `public`。

## 1.2 依赖版本清单（全部兼容 API 19）

| 依赖 | 版本 | 用途 | 兼容性依据 |
|------|------|------|-----------|
| `com.squareup.okhttp3:okhttp` | **3.12.12** | HTTP 客户端 | 3.x 支持 API 9+；4.x 为 Kotlin 且要求 API 21+ |
| `com.squareup.okhttp3:logging-interceptor` | 3.12.12 | 调试日志（仅 debug） | 同上 |
| `org.eclipse.paho:org.eclipse.paho.client.mqttv3` | **1.2.5** | MQTT 3.1.1 客户端 | 纯 Java，无 Android 依赖，自封装 Service |
| `com.google.code.gson:gson` | **2.8.9** | JSON 序列化 | 纯 Java，兼容老 Android |
| `androidx` | **不使用** | — | 系统 Activity/控件即可，避免 Kotlin stdlib 与额外体积 |
| 图片加载 | **自定义 BitmapLoader** | BitmapFactory 降采样 + LruCache | Glide 4.x 强制传递依赖 AndroidX（fragment/annotation 等），与纯 Java 零 AndroidX 架构冲突；自研更轻（8MB 内存缓存 + RGB_565） |

> **说明**：Paho 的 `org.eclipse.paho.android.service`（Android Service 封装）依赖旧 Android Support Library，故弃用，改用 `paho.client.mqttv3` 在自有 `MqttService` 中维护长连接（见子代理 3）。

## 1.3 关键依赖能力说明

- **OkHttp 3.12.12**：支持 TLS 1.2、连接复用、断点续传（Range）。API 19 环境需保证后端仅用 TLS 1.2。
- **Glide 4.12.0**：`diskCacheStrategy`、`skipMemoryCache` 可精细控制；老设备上禁用动画、按需降采样，防止 OOM。
- **Gson 2.8.9**：策略 JSON 规范化（plan_hash 计算）与 MQTT 消息解析共用。
- **系统组件**：`MediaPlayer`（视频）、`WebView`（Chromium 33）、`javax.crypto.Mac`（HMAC-SHA256）、`android.provider.Settings.Secure.ANDROID_ID` + WiFi MAC（SN 生成）。

## 1.4 工程骨架（android/）

```
android/
├── build.gradle                 # 顶层：仓库镜像、插件版本
├── settings.gradle
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties   # distributionUrl 指向国内镜像
├── gradlew / gradlew.bat
└── app/
    ├── build.gradle             # minSdk 19 / targetSdk 22 / compileSdk 34
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/addispatcher/tv/...   # 见子代理 3 模块拆分
        └── res/                       # 布局/字符串/图标（UI 美化在此落地）
```

## 1.5 编译验证口径

- `./gradlew assembleDebug` 在本地或 CI 通过，无脱糖、无 API 兼容告警。
- Lint `NewApi` 级别针对 minSdk 19 清零。
- 产物 `app-debug.apk` 在 Android 4.4.3 真机/模拟器可安装运行。
