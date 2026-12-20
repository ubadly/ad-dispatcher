# 子代理 0｜架构 & 风险评估

> 本目录是 ad-dispatcher 的架构契约文档，是后续子代理 1~4 的开发依据。
> 与根目录 `CLAUDE.md`（项目唯一开发契约）保持一致；冲突时以 CLAUDE.md 为准。

## 0.1 总体架构

```
┌─────────────────────┐         ┌──────────────────────┐
│  Android 电视终端     │  HTTP   │  Go 后端 (backend)    │
│  (android)     │ ◄──────► │  - RESTful API       │
│  - 播放器/缓存/SN     │         │  - HMAC 签名校验      │
│  - MQTT 长连接        │  MQTT   │  - 哈希缓存/策略      │
│  - 开机自启/自动更新  │ ◄──────► │  - MQTT 转发/指令     │
└─────────────────────┘         └──────┬───────┬──────┘
                                        │       │
                                   ┌────▼──┐ ┌──▼─────┐
                                   │Postgres│ │MQTT    │
                                   │(数据)  │ │broker  │
                                   └───────┘ └────────┘
                                        ▲
┌─────────────────────┐                 │ HTTP
│  Vue3 管理后台        │ ◄───────────────┘
│  (web-admin)         │
└─────────────────────┘
```

- **Nginx**：反向代理静态资源（web-admin 打包产物）、素材下载 `/assets/`、API 路由 `/api/`。保留 TLS 1.2，禁止强制 TLS 1.3。
- **通信原则**：可缓存、大体积、一次性内容走 HTTP；实时通知、指令触发走 MQTT。
- **数据流**：终端 bootstrap 上报 SN → 待审核 → 管理员审核 → MQTT 下发 plan/notify → 终端 HTTP 拉策略 + 素材 → 播放；心跳/状态/事件经 HTTP + MQTT 回传。

## 0.2 关键设计决策（ADR 摘要）

| # | 决策 | 结论 | 理由 |
|---|------|------|------|
| 1 | Android 依赖策略 | 纯 Java + 系统 API，不引入 AndroidX | 老电视内存低，减少依赖体积与 Kotlin stdlib；API 19 系统控件足够 |
| 2 | targetSdk | 22 | API 19 设备无运行时权限机制，targetSdk 22 规避运行时权限弹窗 |
| 3 | OkHttp 版本 | 3.12.12（3.x 末版） | 4.x 为 Kotlin 实现且要求 API 21+；3.12.x 支持 API 9+ |
| 4 | MQTT 客户端 | paho.client.mqttv3 自封装 Service | android.service 封装依赖旧 Support Library，自封装更可控 |
| 5 | 素材存储 | 文件系统 `/assets/{hash前2位}/{hash}.ext` | 去重 + 快速定位 + 目录打散 |
| 6 | 签名 | HMAC-SHA256，设备密钥 = SN + 共享 secret | 单密钥内网部署，够用且实现简单 |
| 7 | 时间同步 | `GET /api/time` | 老设备 RTC 漂移导致 TLS 证书时间校验失败，需校时 |

## 0.3 本目录文档索引

| 文档 | 内容 | 对应交付物 |
|------|------|-----------|
| [android-build-chain.md](./android-build-chain.md) | 构建链、依赖版本清单 | 交付物 1 |
| [risk-assessment.md](./risk-assessment.md) | TLS/视频/WebView/自启/更新/缓存淘汰风险 | 交付物 2 |
| [database-schema.md](./database-schema.md) | 数据库表结构 | 交付物 3 |
| [mqtt-topics.md](./mqtt-topics.md) | MQTT 主题与消息格式 | 交付物 3 |
| [api-contract.md](./api-contract.md) | HTTP 接口契约 | 交付物 3 |

## 0.4 开发顺序（严格串行，前序确认再继续）

0. 架构 & 风险评估（本文档）→ **待确认**
1. Go 后端开发
2. Vue3 + Element Plus 后台
3. Android 原生 Java 终端（UI 美化重点）
4. docker-compose & 构建脚本 & 部署文档
