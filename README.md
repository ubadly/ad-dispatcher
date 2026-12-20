# ad-dispatcher

面向企业内部电视、广告屏和信息发布终端的远程播控平台。

它把 **设备准入、素材管理、播放策略、MQTT 指令、缓存管理和业务日志** 集中到一个管理后台；电视端安装一次 APK 后，日常操作尽量通过后台完成。

> 项目适合内网、异地组网和企业内部部署。公网部署时请自行配置 HTTPS、MQTT TLS、强管理员密码和防火墙策略。

## 能解决什么问题

- 多台电视统一查看在线状态、版本、存储和缓存情况；
- 图片、视频、网页素材集中管理，重复文件只保存一份；
- 按全局、分组、单设备下发不同播放内容；
- 通过 MQTT 快速通知策略变化和发送远程指令；
- 网络短暂中断时继续使用本地缓存播放；
- 设备未审核、被禁用或被移出管理后，终端停止使用旧策略；
- 老电视存储空间有限时，自动清理过期和超容量素材，同时保护正在播放的素材；
- 后台可以查询设备注册、审核、指令、播放异常和缓存清理等业务事件。

## 系统组成

```text
┌──────────────────────┐
│ Vue3 管理后台         │  PC / 移动浏览器
└──────────┬───────────┘
           │ HTTP(S) / REST
┌──────────▼───────────┐       MQTT Broker
│ Go 后端               │◄────────────────────┐
│ PostgreSQL + 素材目录 │                     │
└──────────┬───────────┘                     │
           │ HTTP(S)                         │
┌──────────▼───────────┐                     │
│ Android 播放终端      │◄────────────────────┘
│ 图片 / 视频 / WebView │
└──────────────────────┘
```

- **Go 后端**：REST API、设备签名、策略解析、素材托管、业务日志和 MQTT 转发；
- **Vue3 管理后台**：设备、分组、素材、策略、系统配置、远程指令和日志；
- **Android 终端**：播放、缓存、心跳、MQTT 长连接、远程指令和离线兜底；
- **PostgreSQL**：保存设备、素材、策略、版本、系统配置和业务事件；
- **MQTT Broker**：只传通知、指令和回执，不传大素材文件。

## 功能说明

### 1. 设备准入与设备管理

终端首次启动后生成唯一 SN，并调用 bootstrap 上报基础信息。后台会把设备放入“待审核”列表，管理员审核后才允许接收策略和控制指令。

支持：

- 待审核、已管理、已禁用状态；
- 设备名称、备注和分组；
- API 在线与 MQTT 在线分开显示；
- Android 版本、App 版本、IP、Wi-Fi、总存储、可用存储和缓存占用；
- 设备详情和完整状态上报；
- 设备取消授权后终端停止播放旧策略。

### 2. 素材管理

支持三类素材：

- 图片；
- 视频；
- 网页链接。

上传时后端按文件原始字节计算 SHA-256 `asset_hash`：

- 相同文件只保存一份；
- 策略只引用 `asset_hash`；
- 终端按 hash 缓存和校验文件；
- 支持预览、编辑元信息、引用检查和删除；
- 大文件支持分片上传和断点续传；
- 终端下载支持 HTTP Range。

### 3. 播放策略

策略可以作用于：

```text
单设备 > 设备分组 > 全局
```

一个策略支持多个播放时段和素材队列：

- 图片停留时长；
- 视频音量、静音和循环；
- 网页 URL、自动刷新和刷新间隔；
- 显示模式；
- 屏幕旋转；
- 素材切换动画；
- 每周循环或指定日期；
- 生效时间和结束时间；
- 策略冲突校验。

发布策略后，后台通过 MQTT 通知设备。终端只下载变化的素材，并在素材准备好后切换播放。

### 4. 远程指令

后台可以对单台设备发送：

- 查询设备状态；
- 切换策略；
- 调节音量和静音；
- 修改显示模式；
- 修改旋转方向；
- 修改切换动画；
- 重启设备；
- 清理非保护缓存；
- 上传或清理运行日志；
- 检查版本；
- 切回前台；
- 向当前网页素材输入文字；
- 发送遥控器方向键、确认键和返回键。

每条指令包含 `msg_id` 和过期时间，终端会去重并回传执行结果。

### 5. Android 终端与离线播放

终端特性：

- Java 原生实现，`minSdkVersion=19`；
- 启动后自动 bootstrap；
- MQTT 后台长连接和断线重连；
- HTTP HMAC 设备签名；
- 本地策略和素材缓存；
- 缓存文件写入后校验 hash；
- 后台运行时暂停播放，只保留 MQTT 和控制能力；
- 收到策略通知或前台指令时，尽可能切回播放页；
- 服务器不可达或网络断开时才使用旧缓存离线播放；
- 服务器明确返回未审核、禁用或无策略时，不继续播放历史缓存；
- 远程清缓存和设置页手动清缓存；
- 开机启动、状态心跳和业务事件上报；
- APK 版本检查和安装引导。

终端示例状态截图：

![Android 终端待审核状态](readme-assets/android-pending.png)

> 该截图来自测试设备 `100.64.0.4:5555`。实际播放画面由后台策略和设备授权状态决定。

### 6. 缓存清理

缓存清理遵循以下顺序：

1. 保护当前生效策略引用的全部素材；
2. 删除过期且不在保护集中的素材；
3. 超过容量上限时，按最后访问时间从旧到新删除；
4. 永远跳过保护集；
5. 清理结果上报后端业务日志。

因此，空间不足时不会误删当前播放依赖的文件。

### 7. 管理后台配置

后台配置页面包括：

- MQTT Broker、端口、用户名和密码；
- MQTT TLS 开关和 CA 证书；
- 缓存上限、过期天数和扫描周期；
- 心跳间隔；
- 设置页自动返回时间；
- 默认显示模式、旋转和切换动画；
- 管理员密码修改。

开发和生产环境都通过 `REQUIRE_HTTPS` 选择 HTTP 或 HTTPS：

```env
REQUIRE_HTTPS=false   # 内网无证书环境
REQUIRE_HTTPS=true    # 已配置 HTTPS 的环境
```

## 快速部署

### 后端和管理后台

```bash
cd compose
cp .env.example .env
```

编辑 `compose/.env`：

```env
POSTGRES_USER=postgres
POSTGRES_PASSWORD=postgres
POSTGRES_DB=ad_dispatcher

DEVICE_SECRET=<设备签名密钥>
JWT_SECRET=<JWT 密钥>

DEFAULT_ADMIN=admin
DEFAULT_PASSWORD=admin123
HTTP_PORT=28080

# 可选：也可以登录后台后配置 MQTT
MQTT_BROKER=
MQTT_PORT=1883
```

启动：

```bash
docker compose up -d --build
```

检查：

```bash
curl http://127.0.0.1:28080/api/time
docker compose ps
```

管理后台地址：

```text
http://<服务器地址>:28080/
```

可信内网默认账号：

```text
admin / admin123
```

公网或不可信网络部署时，请立即修改管理员密码并配置 HTTPS。

### Android 终端

```bash
cd android
cp .env.example .env
```

填写：

```env
DEFAULT_BASE_URL=http://<后端地址>:28080
REQUIRE_HTTPS=false
```

构建调试包：

```bash
./gradlew test assembleDebug
```

构建 Release 包：

```bash
./gradlew test assembleRelease
```

安装到设备：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

首次安装后：

1. 打开终端；
2. 在后台设备管理中找到待审核设备；
3. 审核通过；
4. 配置素材和播放策略；
5. 发布策略，等待设备同步。

## 开发验证

后端：

```bash
cd backend
go test ./...
go vet ./...
```

管理后台：

```bash
cd web-admin
npm install
npm test -- --run
npm run build
```

Android：

```bash
cd android
./gradlew test assembleDebug
```

## 目录结构

```text
ad-dispatcher/
├── backend/       Go 后端、API、MQTT、数据库访问
├── web-admin/     Vue3 管理后台
├── android/       Java 播放终端
├── compose/       Docker Compose 配置和环境变量模板
├── migrations/    数据库迁移
├── readme-assets/ README 演示图片
└── README.md
```

## 安全边界

- 设备接口使用 HMAC 签名；
- 管理后台使用 JWT；
- 设备未授权时不下发策略和控制配置；
- MQTT 只传控制消息，不传大素材；
- 生产环境建议使用 HTTPS 和 MQTT TLS；
- `compose/.env`、`android/.env`、密码和密钥不要提交到 Git；
- `CLAUDE.md`、`.claude/` 和本地 AI 文件不属于项目源码，不应提交。

## 开源协议

本项目采用 [MIT License](LICENSE) 开源协议。
