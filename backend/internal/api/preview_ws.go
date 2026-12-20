package api

import (
	"context"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
)

// wsWriteWait 单帧写入超时；帧按 1 秒左右间隔到达，保留余量。
const wsWriteWait = 5 * time.Second

// wsPongWait 等待客户端 pong 的超时。
const wsPongWait = 60 * time.Second

// wsPingPeriod 服务端 ping 间隔，须小于 pongWait。
const wsPingPeriod = 30 * time.Second

// wsFrameLimit 客户端上行消息上限：只允许 ping/pong 与关闭，不接收业务数据。
const wsFrameLimit = 1024

// wsUpgrader 升级 WebSocket；JWT 鉴权由路由中间件负责，故放开 Origin 校验。
var wsUpgrader = websocket.Upgrader{
	CheckOrigin: func(*http.Request) bool { return true },
}

// PreviewWS 是管理后台屏幕预览的 WebSocket 处理器。
// 每个连接订阅指定 SN 的帧流；首个订阅者启动预览会话、最后一个订阅者停止会话，
// 帧以原始 JPEG 二进制消息推送。
type PreviewWS struct {
	Manager *preview.Manager
	Hub     *preview.Hub
	App     *service.App
	// lifecycleMu 串行化同一 PreviewWS 实例的订阅/退订与会话启停，
	// 防止旧 WebSocket cleanup 在新连接建立后误删新会话。
	lifecycleMu sync.Mutex
}

// NewPreviewWS 创建预览 WebSocket 处理器。
func NewPreviewWS(manager *preview.Manager, hub *preview.Hub, app *service.App) *PreviewWS {
	return &PreviewWS{Manager: manager, Hub: hub, App: app}
}

// PreviewWSHandlerForTest 返回供测试直接使用的处理器；不依赖 service.App，
// 通过 onAction 回调观察启动/停止动作。SN 取自请求路径（如 /sn1）。
func PreviewWSHandlerForTest(m *preview.Manager, h *preview.Hub, onAction func(action string)) http.Handler {
	w := &PreviewWS{Manager: m, Hub: h}
	return http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		if r.PathValue("sn") == "" {
			r.SetPathValue("sn", strings.TrimPrefix(r.URL.Path, "/"))
		}
		w.serve(rw, r, onAction)
	})
}

// Serve 处理 GET /api/admin/devices/{sn}/preview/ws。
// 生产路径不注入 onAction，由 serve 内部通过 MQTT 下发指令。
func (w *PreviewWS) Serve(rw http.ResponseWriter, r *http.Request) {
	w.serve(rw, r, nil)
}

func (w *PreviewWS) ensurePreviewSessionLocked(sn string) string {
	if id := w.Manager.GetSessionID(sn); id != "" {
		return id
	}
	return w.Manager.StartSession(sn, preview.StartOptions{}).ID
}

// sendAction 通过 MQTT 向设备下发 preview_start / preview_stop 指令。
func (w *PreviewWS) sendAction(ctx context.Context, sn, action string) {
	if w.App == nil {
		return
	}
	trace := traceFrom(ctx)
	operator := adminFrom(ctx)
	// preview_stop 也携带会话 ID，避免延迟到达的旧 stop 误停新会话；
	// 设备端会按 session_id 忽略过期的 stop。
	payload := map[string]any{"session_id": w.Manager.GetSessionID(sn)}
	// 指令下发失败不阻塞流建立：帧流依赖设备端帧上传，失败仅影响设备开始推流。
	commandType := "preview_stop"
	if action == "start" {
		commandType = "preview_start"
	}
	_, cmdErr := w.App.SendCommand(ctx, sn, commandType, payload, operator, trace)
	if cmdErr != nil {
		// MQTT 指令失败不应让 WS 直接失败，但必须留痕，便于定位「已连接无画面」。
		slog.Warn("preview command send failed",
			"module", "mqtt", "sn", sn, "type", commandType, "trace_id", trace, "err", cmdErr.Error())
	}
}

// serve 是连接处理的核心：升级、订阅、写循环、退订与会话启停。
// onAction 非 nil 时在需要启动/停止预览时被调用（测试用），
// 为 nil 时改用 MQTT 下发 preview_start / preview_stop（生产路径）。
func (w *PreviewWS) serve(rw http.ResponseWriter, r *http.Request, onAction func(action string)) {
	ctx := r.Context()
	sn := strings.TrimSpace(r.PathValue("sn"))
	if sn == "" {
		BadRequest(rw, "缺少设备 SN", traceFrom(ctx))
		return
	}

	conn, err := wsUpgrader.Upgrade(rw, r, nil)
	if err != nil {
		return // Upgrade 已写入错误响应。
	}

	w.lifecycleMu.Lock()
	sub, _ := w.Hub.Subscribe(sn, conn)
	// 每次新 WS 连接都重发 preview_start：设备端 start 幂等（重启本地抓帧循环）。
	// 订阅登记、会话创建/复用和 session_id 快照必须在同一把锁内完成，
	// 这样旧连接 cleanup 不会在新连接建立过程中删除当前会话。
	sessionID := w.ensurePreviewSessionLocked(sn)
	w.lifecycleMu.Unlock()

	// fire 在需要启动/停止预览时触发：测试注入 onAction，生产通过 MQTT 下发指令。
	fire := func(action string) {
		if onAction != nil {
			onAction(action)
			return
		}
		w.sendAction(ctx, sn, action)
	}
	fire("start")

	// 首帧迟迟不到时重发 preview_start：常见于 WebSocket 已连上但 MQTT 指令丢失/设备暂未在线。
	// 重发不会清掉已有会话和帧；设备收到旧新两条 start 都会按当前 sessionId 开始抓帧。
	done := make(chan struct{})
	go func() {
		timers := []*time.Timer{time.NewTimer(3 * time.Second), time.NewTimer(8 * time.Second)}
		defer func() {
			for _, t := range timers {
				t.Stop()
			}
		}()
		for _, timer := range timers {
			select {
			case <-done:
				return
			case <-timer.C:
				if _, ok := w.Manager.GetFrame(sn); ok {
					return
				}
				// 旧连接 cleanup 或后端重启可能已经清掉会话；重试 start 前必须
				// 重新创建 session，否则会下发空 session_id，设备后续上传全部失败。
				w.lifecycleMu.Lock()
				w.ensurePreviewSessionLocked(sn)
				w.lifecycleMu.Unlock()
				fire("start")
			}
		}
	}()

	go func() {
		defer close(done)
		conn.SetReadLimit(wsFrameLimit)
		_ = conn.SetReadDeadline(time.Now().Add(wsPongWait))
		conn.SetPongHandler(func(string) error {
			return conn.SetReadDeadline(time.Now().Add(wsPongWait))
		})
		for {
			if _, _, err := conn.ReadMessage(); err != nil {
				break
			}
		}
		_ = conn.Close()
	}()

	go func() {
		defer conn.Close()
		// 写循环就绪后再补发缓存帧：主 goroutine 提前入队会和 WriteMessage 的
		// 起跑竞速（非阻塞缓冲容量 1，测试中偶发丢帧/超时）。此处入队必然先于
		// select 读出，时序确定。
		if frame, ok := w.Manager.GetFrame(sn); ok && len(frame) > 0 {
			sub.EnqueueFrame(frame)
		}
		w.writeLoop(conn, sub, done)
	}()

	<-done
	w.cleanup(sn, sub, sessionID, fire)
}

// cleanup 退订连接；当该 SN 已无订阅者时，仅停止本连接建立/复用的那一代会话。
func (w *PreviewWS) cleanup(sn string, sub *preview.Subscriber, sessionID string, fire func(action string)) {
	w.lifecycleMu.Lock()
	defer w.lifecycleMu.Unlock()
	if last := w.Hub.Unsubscribe(sn, sub); last {
		if w.Manager.StopSessionIfID(sn, sessionID) {
			fire("stop")
		}
	}
}

// writeLoop 从订阅缓冲读取帧并以二进制消息写入连接；缓冲空时发送 ping 保活。
// done 关闭或发送失败时退出。
func (w *PreviewWS) writeLoop(conn *websocket.Conn, sub *preview.Subscriber, done <-chan struct{}) {
	ticker := time.NewTicker(wsPingPeriod)
	defer ticker.Stop()

	for {
		select {
		case <-done:
			return
		case frame, ok := <-sub.Messages():
			_ = conn.SetWriteDeadline(time.Now().Add(wsWriteWait))
			if !ok {
				_ = conn.WriteMessage(websocket.CloseMessage, nil)
				return
			}
			if err := conn.WriteMessage(websocket.BinaryMessage, frame); err != nil {
				return
			}
		case <-ticker.C:
			_ = conn.SetWriteDeadline(time.Now().Add(wsWriteWait))
			if err := conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}
