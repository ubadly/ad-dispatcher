# ad-dispatcher 广告播控平台

企业内部电视广告播控平台：一套后端 + 管理后台 + 电视终端，用于远程管理多台电视/广告屏的广告播放。

- **后端**：Go + PostgreSQL + MQTT
- **管理后台**：Vue3 + Element Plus（PC / 移动端自适应）
- **播放终端**：Android 原生 Java（支持 Android 4.4.3 老电视）

## 功能特性

- **设备管理**：设备上报 SN 进入待审核，管理员审核后纳入管理；支持分组、禁用、备注。
- **双链路在线状态**：API（HTTP 心跳）与 MQTT（长连接）分别显示在线状态，一眼看出是哪条链路断了。
- **素材管理**：图片 / 视频 / 网页三种素材，SHA-256 哈希去重，同名文件只存一份。
- **播放策略**：一个广告可含多个时段（每周循环 / 具体日期），素材队列支持桌面端拖拽排序，移动端提供上移/下移操作，支持单设备 > 分组 > 全局三级优先级，同层级时间冲突校验。
- **策略详情**：查看生效设备清单，逐台展开可看每个素材的缓存状态（已缓存 / 缓存中带进度 / 已清理）。
- **远程指令**：通过 MQTT 下发切换策略、音量调节、显示比例、旋转、切换动画、重启、清缓存、查询状态等指令，支持回执与幂等处理。
- **哈希缓存**：素材用 `asset_hash`、策略用 `plan_hash` 做缓存，相同内容不重复下载，节省老电视带宽。
- **错峰下载**：全局下载队列，同一时刻只有 N 台设备下载（默认 1 = 严格串行），避免策略发布时带宽被同时打满。
- **断点续传**：素材下载支持 HTTP Range，上传支持 4MB 分片 + 断点续传，中断后可接着传。
- **缓存淘汰**：按过期时间 + 容量上限自动清理，保护当前播放依赖的素材不被误删。
- **免人工自愈**：终端每 60 秒轮询 `/api/device/config`，后台改了 MQTT 配置后后端立即热重建连接、终端自动重连（配置未变则不重连）；云 MQTT / 后端短暂不可用时两端都在后台持续重试，恢复后自动接上，无需重启服务或 App。
- **离线兜底**：断网后继续播放本地缓存内容，联网自动同步。
- **APK 自动更新**：设备检测新版本，本地已有缓存则直接复用，不重复下载。
- **业务日志**：设备注册、审核、播放、指令等事件入库，后台可查询导出。
- **实时预览**：后台可查看设备当前屏幕，图片、视频、网页素材使用独立的真实内容预览。
- **TV 交互**：遥控器优先的焦点导航、蓝色圆角选中态、远程遥控回执、设置页横竖屏适配。
- **视频预览**：TextureView 视频帧回调抓取、MediaMetadataRetriever 回退、预览会话自动重连。
- **后台保活**：MQTT 使用低打扰前台服务，后台收到策略/遥控命令时尝试回到广告播放页。
- **双日志**：服务运行日志（运维）+ 业务事件日志（后台可查）。

## 运行与运维特性

目标是**装完即可用，后续全部由后台远程控制，不需要人去现场操作**。为此做了这些设计：

| 场景 | 处理方式 |
|------|---------|
| 首次安装 | 装 APK → 设备自动上报 SN → 后台审核通过即开始播放，现场只做一次安装 |
| 后台改 MQTT 配置 | 后端立即热重建连接；终端 60 秒内自动拉取新配置并重连（配置未变不重连），全程无需重启 |
| 云 MQTT 短暂不可用 | 后端与终端均持续后台重试，恢复后自动重连并恢复订阅，无需重启服务 / App |
| 后端短暂不可用 | 终端持续重试（不做「在线才轮询」的前置判断），恢复后自动接上 |
| 终端重启后密钥丢失风险 | 设备密钥持久化到本地，重启后即使 bootstrap 暂时失败也能继续签名请求 |
| 改素材 / 改策略 | 后台推送后 MQTT 通知终端，终端增量下载差异素材 |
| 多设备同时下载 | 全局串行排队，一台下完再下一台 |
| 网络中断 | 继续播放本地缓存，恢复后自动同步，播放中断不报错 |
| APK 升级 | 后台上传新版本，终端自动检测、下载、拉起安装 |
| 设备异常 / 待审核 | 终端自身状态轮询兜底，MQTT 通知丢失也能恢复到正确状态 |
| 排障 | 后台「在线状态」列区分 API / MQTT 两条链路，直接定位是哪一段的问题 |

## 当前版本：v1.0.0

v1.0.0 是当前稳定发布版本，重点包含：

- 设备 bootstrap 凭据保护：已有设备必须使用 HMAC 签名，避免按 SN 回显设备密钥；
- 移除公开默认 JWT 密钥和默认管理员密码，首次部署强制配置安全凭据；
- 管理员 JWT 算法和管理员身份校验收紧；
- Release 终端支持生产 HTTPS 强制模式，内网开发可显式使用 HTTP；
- MQTT TLS 配置支持及证书校验，补充后台 MQTT TLS 配置项；
- 设置页打开时提前同步播放页旋转方向，修复横竖屏闪屏；
- 修复 Android 终端与后端内网地址配置，并补充安全配置文档。

## 架构

```
┌──────────────┐   HTTP    ┌─────────────┐
│ Android 电视  │ ◄───────► │  Go 后端     │
│ (播放终端)    │   MQTT    │  REST API   │
└──────────────┘           │  HMAC 签名  │
                           │  哈希缓存   │
                           │  MQTT 转发  │
                           └──┬──────┬──┘
                              │      │
                         ┌────▼─┐ ┌──▼────┐
                         │PostgreSQL│ MQTT  │
                         └──────┘  └───────┘
                              ▲
┌──────────────┐   HTTP        │
│ Vue3 管理后台 │ ◄────────────┘
└──────────────┘
```

## 目录结构

```
ad-dispatcher/
├── backend/          # Go 后端（REST API + MQTT + 哈希缓存 + 业务日志）
├── web-admin/        # Vue3 + Element Plus 管理后台
├── android/          # Android 原生 Java 播放终端（minSdk 19）
├── compose/          # docker-compose 编排 + 部署配置
├── docs/             # 架构 / 接口 / 部署文档
├── backend/migrations/0001_init.sql  # 最终数据库初始结构（新部署只执行这一份）
```

## 快速开始

### 1. 后端 + 后台（Docker 一键启动）

```bash
cd compose
cp .env.example .env        # 修改数据库密码、JWT 密钥等
docker compose up -d --build
```

启动后：
- 管理后台：http://localhost/（默认账号 `admin` / `admin123`，内网环境建议部署后立即修改）
- 后端 API：http://localhost/api/（生产环境应由外部反向代理提供 HTTPS；内网开发可使用 HTTP）
- **MQTT**：本项目不内置 broker，请在后台「系统配置 → MQTT 配置」填写你的 MQTT 地址（支持云 MQTT），保存后立即生效，页面上可直接看到连接状态（未配置 / 连接中 / 已连接 / 失败原因）。

### 1.1 必填环境变量

后端必须配置设备签名密钥和 JWT 密钥；内网旧部署可以继续使用现有值，新部署建议使用随机值并定期轮换。管理员账号在可信内网部署中提供默认值 `admin/admin123`，也可以在 `compose/.env` 中覆盖：

```env
DEVICE_SECRET=<设备签名密钥>
JWT_SECRET=<JWT密钥>
DEFAULT_ADMIN=admin
DEFAULT_PASSWORD=admin123
HTTP_PORT=28080
```

可使用以下命令生成随机密钥：

```bash
openssl rand -hex 32
```

管理员密码不做固定长度限制，但不能为空；由于这是默认内网场景，部署到公网或不可信网络时必须手动修改默认密码并启用 HTTPS。

内网异地组网示例（请将 IP 和端口替换为实际后端地址）：

```env
DEFAULT_BASE_URL=http://100.64.0.2:28080
REQUIRE_HTTPS=false
```

`REQUIRE_HTTPS` 由开发/生产环境分别显式配置，不能假设固定默认值：

- 无证书的内网环境：`REQUIRE_HTTPS=false`
- 已配置 HTTPS 的生产环境：`REQUIRE_HTTPS=true`

两种环境都会使用同一套配置逻辑。

### 2. Android 终端

```bash
cd android
cp .env.example .env        # 复制模板，填写默认后端地址和签名密码
./gradlew assembleDebug     # 调试包
./gradlew assembleRelease   # 正式包（签名）
```

构建时会**自动读取 `android/.env` 文件**（无需手动 export 环境变量），配置项：

| 配置 | 说明 |
|------|------|
| `DEFAULT_BASE_URL` | App 默认连接的后端地址（也可在 App 设置页修改） |
| `REQUIRE_HTTPS` | 由开发/生产环境显式配置 `true` 或 `false` |
| `KEYSTORE_PASSWORD` | keystore 密码（本地或 GitHub Actions 使用） |
| `KEYSTORE_ALIAS` | 签名别名（默认 addispatcher） |
| `CAN_BACKGROUND_LAUNCH` | 是否允许受控电视收到指令后从后台回到播放页，默认 `true` |

### 使用自己的 Android 签名

仓库中的 `android/app/release.keystore` 是项目维护者自己的签名文件。fork 本项目后，如果要发布自己的正式 APK，请先用自己的 keystore 文件直接替换：

```text
android/app/release.keystore
```

然后确保自己的 keystore 使用别名 `addispatcher`，或者在 `android/.env` / GitHub Secret 中设置 `KEYSTORE_ALIAS`。签名密码通过 `KEYSTORE_PASSWORD` 提供。

注意：同一 App 的升级安装必须使用同一个签名文件；更换 keystore 后，旧 APK 不能直接覆盖安装，需要先卸载旧版本或使用新的 applicationId。



向 `master` 推送语义化版本 tag（例如 `v1.2.1`）会自动触发 `.github/workflows/release.yml`：

```bash
git tag -a v1.2.1 -m "v1.2.1"
git push origin v1.2.1
```

工作流会检查 tag 是否与 `android/app/build.gradle` 的 `versionName` 一致，运行 Android 测试，构建 `assembleRelease`，使用 GitHub Models 根据该 tag 到上一个 tag 的提交自动生成中文 Release Notes，然后创建 GitHub Release 并上传 APK 与 SHA-256 校验文件。

在 GitHub 仓库 `Settings → Secrets and variables → Actions` 中配置：

- `KEYSTORE_PASSWORD`：Release keystore 密码；
- `KEYSTORE_ALIAS`：签名别名，可选，默认 `addispatcher`；
- `DEFAULT_BASE_URL`：正式环境后端地址，可选。

#### 本地 `.env` 与 GitHub Secrets 的关系

Android Gradle 的配置优先级是：

```text
android/.env > 系统环境变量 > Gradle 默认值
```

本地构建时使用 `android/.env`：

```bash
cd android
cp .env.example .env
./gradlew assembleRelease
```

GitHub Actions 构建时使用 Repository Secrets，workflow 会把以下 Secrets 注入为环境变量：

```text
KEYSTORE_PASSWORD
KEYSTORE_ALIAS
DEFAULT_BASE_URL
```

GitHub Runner 不使用本地 `android/.env`。`compose/.env` 只用于 Docker Compose 后端部署，不参与 Android 构建。真实 `.env` 文件和密码不要提交到 Git，只提交 `.env.example` 模板。


安装 APK 到电视后，设备启动会自动上报 SN，在后台「设备管理 → 待审核」审核通过后即可下发策略。

### 3. 环境变量

所有敏感配置通过环境变量/`.env` 文件注入，**不提交真实值到 git**：

| 模块 | 配置方式 | 模板文件 |
|------|---------|---------|
| 后端部署 | `compose/.env` | `compose/.env.example` |
| Android 构建 | `android/.env`（Gradle 自动读取） | `android/.env.example` |

## 构建

### 后端

```bash
cd backend
go build ./...
go test ./...
```

### 管理后台

```bash
cd web-admin
npm install
npm run dev       # 开发（代理 /api 到 :8080）
npm run build     # 生产构建
```

### Android

```bash
cd android
./gradlew assembleDebug
```

### Android 正式发布包

```bash
cd android
./gradlew test assembleRelease
```

产物：`android/app/build/outputs/apk/release/ad_dispatcher_1.0.0.apk`。

正式包本地构建会使用 `android/.env` 中的 `KEYSTORE_PASSWORD` 和 `KEYSTORE_ALIAS` 签名；GitHub Actions 构建则使用 Repository Secrets。未提供密码时仍可构建未签名 Release 包。GitHub Release 页面会附带本版本 APK、SHA-256 校验文件和自动生成的变更说明。

## 贡献与发布流程

开发前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，所有问题遵循 Issue → 分支 → PR → CI → 合并 → 发布流程。

## 部署

见 [docs/deploy.md](docs/deploy.md)。支持 docker-compose 一键部署，国内镜像源，数据卷持久化。

## 开源说明

本项目以开源方式发布。源代码托管于 GitHub：

**https://github.com/ubadly/ad-dispatcher**

- Android 签名密钥（keystore）已提交到仓库（`android/app/release.keystore`），用于保证正式版 APK 签名一致、可覆盖安装。
- 签名密码**不提交**，通过 `android/.env` 文件（或环境变量 `KEYSTORE_PASSWORD`）注入。
- 默认后端地址通过 `android/.env` 文件（或环境变量 `DEFAULT_BASE_URL`）注入。

## License

本项目采用 [MIT License](LICENSE) 开源协议，可自由使用、修改、商用。
