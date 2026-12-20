# 设备实时画面预览设计

日期：2026-12-16  
分支：`feature/device-screen-preview`

## 目标

在 Web 管理后台的遥控器弹窗中，实时查看设备当前 App 页面内容，便于确认当前页面、焦点位置、控制栏状态和播放状态。

图片不保存、不落盘、不进数据库，只在内存中保留最新一帧，Web 端看完即弃。

## 非目标

- 不做系统级截屏；
- 不需要 root / ADB；
- 不做录像、回放、历史截图；
- 不保存任何截图文件；
- 不追求高帧率或高清画质；
- 不改变现有遥控指令语义。

## 总体方案

```text
Web 遥控器弹窗打开
  → 后端通过 MQTT 下发 preview_start
  → App 开始周期性截取当前 App 页面
  → 图片缩小并压缩为极小 JPEG
  → HTTP 上传最新一帧到后端
  → 后端只存内存，并通过 WebSocket 推送给正在查看该设备的 Web 页面
  → Web 在遥控器弹窗内显示图片

Web 遥控器弹窗关闭
  → 后端通过 MQTT 下发 preview_stop
  → App 立即停止截图和上传
```

## 为什么这样设计

- MQTT 继续只传信令，不传图片；
- HTTP 适合上传单帧图片；
- WebSocket 适合把最新一帧实时推给 Web；
- 后端只保存内存中的最新帧，避免占用磁盘；
- 关闭弹窗或订阅断开后立即停止，避免设备端持续截图造成资源浪费。

## 图片规格

- 宽边：480 或 640；
- JPEG quality：35~50；
- 目标大小：几 KB ~ 30KB；
- 单帧上限：60KB；
- 默认频率：1 秒 1 帧；
- 每次 Web 点击遥控按钮后：立即补发一帧；
- 如果当前帧与上一帧差异很小，可跳过上传。

## App 端设计

### 截图方式

要看到真实播放画面，视频渲染需要从：

```text
SurfaceView + MediaPlayer.setDisplay(SurfaceHolder)
```

调整为：

```text
TextureView + MediaPlayer.setSurface(Surface)
```

原因：`SurfaceView` 的画面不在普通 View 绘制层级里，普通 View 截图通常只能截到黑色区域。`TextureView` 可以被 `View.draw(Canvas)` 捕获。

风险：这是播放器核心渲染路径改动，必须重点回归视频播放、切换显示比例、切策略、息屏恢复、循环播放。

### 截图内容

优先截取当前 Activity 的 root view：

- 广告页：播放器容器、状态角标、控制栏、提示层；
- 设置页：ScrollView 当前可视区域与焦点；
- 弹窗：当前 Dialog 可视内容（如能获取 DecorView）。

不截取系统状态栏，不依赖系统悬浮窗权限。

### 生命周期

- 收到 `preview_start`：开始截图；
- 收到 `preview_stop`：立即停止；
- App 进入后台或当前 Activity 销毁：停止；
- 截图频率由后端配置/默认值限制；
- 上传失败不阻塞播放和遥控。

## MQTT 信令

新增命令类型：

```text
preview_start
preview_stop
capture_now
```

payload 示例：

```json
{
  "type": "preview_start",
  "payload": {
    "interval_ms": 1000,
    "max_width": 480,
    "quality": 45,
    "session_id": "..."
  }
}
```

```json
{
  "type": "preview_stop",
  "payload": {
    "session_id": "..."
  }
}
```

```json
{
  "type": "capture_now",
  "payload": {
    "session_id": "..."
  }
}
```

## HTTP 上传

新增设备端接口：

```text
POST /api/device/preview/frame
```

请求体使用 multipart 或 raw JPEG：

- SN；
- session_id；
- image/jpeg bytes。

后端校验：

- 设备是否受管理；
- session 是否有效；
- 图片大小是否超限；
- 上传频率是否超限。

## 后端内存缓存

后端不写磁盘，只维护：

```text
previewFrames[sn] = {
  session_id,
  jpeg_bytes,
  updated_at
}
```

新帧覆盖旧帧。

超时清理：

- session 无订阅者后立即清理；
- 超过 N 秒未收到新帧则清理；
- 后端重启自然清空。

## WebSocket 推送

新增 WebSocket 路径：

```text
/ws/device-preview/{sn}
```

流程：

- Web 打开遥控器弹窗时建立连接；
- 后端为该 SN 注册订阅者；
- 第一个订阅者加入时下发 `preview_start`；
- 收到 App 上传的新帧后广播给该 SN 的订阅者；
- 最后一个订阅者断开时下发 `preview_stop` 并清理内存帧。

消息格式可以是 WebSocket binary，直接发送 JPEG bytes；前端用 Blob + `URL.createObjectURL` 显示。

## Web 端设计

遥控器弹窗新增预览区域：

```text
设备名称（SN）
[实时预览图片]
遥控器按钮
```

- 弹窗打开：创建 WebSocket 订阅；
- 弹窗关闭：关闭 WebSocket；
- 收到 JPEG：更新 `<img>`；
- 断线：显示“预览已断开”，不影响遥控器按钮继续使用。

## 立即停止机制

任意条件触发即停止：

1. Web 关闭遥控器弹窗；
2. WebSocket 最后一个订阅者断开；
3. 后端超过订阅超时未收到心跳；
4. App 收到 `preview_stop`；
5. App 切到后台；
6. 当前 Activity 销毁。

## 验证重点

### App

- 图片页截图正常；
- 设置页截图正常；
- 广告页控制栏与焦点截图正常；
- 视频页能看到实际画面；
- 视频切换、比例切换、策略切换不受影响；
- 收到 stop 后 CPU/网络占用立即回落；
- 上传失败不影响播放。

### 后端

- 图片不落盘；
- 最新帧覆盖旧帧；
- 没有订阅者时不接收/不缓存旧帧；
- 最后一个订阅断开后下发 stop；
- 非法设备或未管理设备不能上传。

### Web

- 弹窗打开后自动预览；
- 关闭后停止；
- 按键后能快速看到页面变化；
- WebSocket 断开不影响遥控按钮；
- 移动端布局不混乱。

## 回退方式

本功能只在 `feature/device-screen-preview` 分支开发。

如果测试不通过：

```bash
git checkout mqtt-front-remote-cmd
git branch -D feature/device-screen-preview
```

稳定版本不受影响。
