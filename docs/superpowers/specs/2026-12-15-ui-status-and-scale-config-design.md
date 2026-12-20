# UI 状态角标、显示模式配置与后台链接设计

日期：2026-12-15

## 目标

1. Android 播放页右上角状态改为无边框、紧凑两行：API 与 MQTT 各自显示状态和颜色。
2. Web 后台新增全局“默认显示模式”，播放策略素材项、设备控制命令支持全屏、等比、固定比例、自定义比例、自定义像素；优先级为素材项 > 单设备指令 > 策略默认 > 全局默认。
3. Web 登录页去掉 `ad-dispatcher`，改为业务描述；Web 后台右上角加 GitHub 图标跳转项目地址。
4. Android 设置页底部项目主页文本补 `https://` 前缀。

## 方案选择

用户明确表示当前处于开发阶段，无真实上线，不需要兼容老 APK / 老策略。因此采用干净的结构化配置方案，不额外保留老 `scale_mode` 字符串双轨。

- 状态 UI：直接替换现有 badge 布局与文案工具。
- 显示模式：新增统一 `scale_config` 对象，以 JSONB/JSON 保存。
- 默认值：系统配置页保存全局默认，默认 `fill`（全屏铺满），只影响未配置项。
- 优先级：在 Android 端解析最终配置时按 `素材项 > 单设备指令 > 策略默认 > 全局默认` 生效。
- Web 链接：使用文本/SVG GitHub 图标，避免新增图标依赖。

## 数据结构

`scale_config` 统一格式：

```json
{
  "mode": "fill | fit | ratio | pixel",
  "preset": "16:9 | 4:3 | 1:1 | custom",
  "ratio_width": 16,
  "ratio_height": 9,
  "width_px": 1920,
  "height_px": 1080
}
```

- `fill`：全屏铺满，默认值。
- `fit`：等比缩放居中。
- `ratio`：固定比例，使用 preset 或自定义宽高比。
- `pixel`：固定像素区域，超过屏幕时按屏幕等比约束。
- 网页素材暂不应用显示模式。

存储位置：

- 全局默认：`settings.default_scale_mode`（JSONB），默认 `{"mode":"fill"}`。
- 策略默认：`plans.default_scale_config`（JSONB，可空）。
- 素材项：继续存在 `plan_slots.items_json` 的 item 内，字段替换为 `scale_config`。
- 设备指令：通过 MQTT payload 下发 `scale_config`，设备本地持久化并上报到 `last_status`。

## 显示逻辑

Android 最终配置优先级：

1. 素材项自身 `scale_config`
2. 单设备指令持久化的 `scale_config`
3. 当前策略/分组的 `default_scale_config`
4. 系统配置下发的 `default_scale_mode`
5. 兜底 `fill`

图片：

- `fill`：ImageView `FIT_XY`，铺满屏幕。
- `fit`：居中等比，留黑边。
- `ratio`：按目标宽高比在屏幕内计算最大居中区域；图片等比填充该区域。
- `pixel`：按像素尺寸计算目标区域，超过屏幕时等比缩放到屏幕内。

视频：

- `fill`：SurfaceView 全屏拉伸。
- `fit`：按视频比例在屏幕内居中。
- `ratio`：按指定显示比例计算 SurfaceView 区域，视频等比居中。
- `pixel`：按指定像素区域居中，超过屏幕时等比约束。

设备指令必须同时携带 `scale_config`；不再写旧 `mode` 字段。

## 界面变更

### Android 播放页

移除右上角 badge 背景和补充状态行，仅保留两行紧凑文本：

```text
API: 在线
MQTT: 未配置
```

- label 普通颜色。
- 状态：在线绿色，离线红色，未配置灰色。
- API 状态：`在线` / `离线`。
- MQTT 状态：`在线` / `离线` / `未配置`；未配置由 broker 为空或 `mqttError=未配置 broker` 判定。

### Web

- `Login.vue`：`ad-dispatcher` 改为 `多终端广告播控调度平台`。
- `Layout.vue`：右上角 header 增加 GitHub 图标链接，目标 `https://github.com/ubadly/ad-dispatcher`，`target="_blank"`。
- `Config.vue`：新增默认显示模式配置。
- `Plans.vue`：策略默认显示模式、素材项显示模式。
- `Devices.vue`：远程指令 `scale_mode` 改为完整 `scale_config` 参数。

### Android 设置页

项目主页文本由 `github.com/ubadly/ad-dispatcher` 改为 `https://github.com/ubadly/ad-dispatcher`。

## 设计裁定

1. 策略默认只取当前选中的有效策略：设备策略未配置默认时直接回退全局默认，不跨设备/分组/全局多层策略继承。
2. 所有影响播放显示的配置都纳入 `plan_hash`：素材项 `scale_config`、策略默认 `default_scale_config` 都参与 hash；全局默认通过配置轮询下发，配置变化时立即按新默认值重排当前画面。
3. 设备指令类型保持 `scale_mode`，payload 使用 `scale_config`；支持 `reset` 清除设备级覆盖，恢复下层默认。
4. 后端统一归一化校验 `scale_config`：非法值拒绝或归一，预设比例与等价自定义比例归一为同一结构，保证 hash 稳定。
5. 图片与视频统一采用目标区域居中、等比 letterbox，不做 center-crop，避免广告内容被裁切。
6. 状态上报同时携带最终生效配置与设备级覆盖标记；后台详情优先展示最终生效配置。

## 非目标

- 不改变网页素材的布局逻辑。
- 不实现多租户/多角色。
- 不保留老 `scale_mode` 字符串兼容。
- 不改 MQTT 通信原则，指令仍只传信令。

## 验收

1. 播放页右上角无边框，两行紧凑显示 API/MQTT，状态颜色正确，MQTT 未配置可识别。
2. 系统配置默认全屏；配置默认值后，未单独配置的策略项继承该值，已配置项不变。
3. 策略素材项与设备指令均可设置固定比例、自定义比例、自定义像素。
4. 图片/视频按最终模式显示；优先级正确。
5. Web 登录页不再出现 `ad-dispatcher`，右上角 GitHub 图标可跳转。
6. Android 设置页项目主页有 `https://` 前缀。
