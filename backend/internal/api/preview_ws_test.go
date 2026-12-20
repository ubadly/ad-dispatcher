package api

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"

	"ad-dispatcher/backend/internal/preview"
)

// waitUntil 在超时前轮询条件，满足返回 true，超时返回 false。
func waitUntil(t *testing.T, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("condition not met within timeout")
}

// TestPreviewWSStartsOnEveryConnectionAndStopsOnLast 验证每次 WS 连接触发预览启动
// （设备端 start 幂等：设备/App 重启后新连接必须重发 start，否则设备永不推流）、
// 最后一个订阅者断开触发预览停止。
func TestPreviewWSStartsOnEveryConnectionAndStopsOnLast(t *testing.T) {
	m := preview.NewManager()
	h := preview.NewHub()
	started, stopped := 0, 0
	handler := PreviewWSHandlerForTest(m, h, func(action string) {
		if action == "start" {
			started++
		} else {
			stopped++
		}
	})

	server := httptest.NewServer(handler)
	defer server.Close()

	c1, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/sn1", nil)
	if err != nil {
		t.Fatal(err)
	}
	waitUntil(t, func() bool { return started == 1 })

	c2, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/sn1", nil)
	if err != nil {
		t.Fatal(err)
	}
	// 第二个订阅者连接后也必须触发 start（设备重启后靠它恢复推流）。
	waitUntil(t, func() bool { return started == 2 })

	c1.Close()
	c2.Close()
	waitUntil(t, func() bool { return stopped == 1 })
}

// TestPreviewWSStreamsRawJPEGFrames 验证 Hub 广播的帧以二进制消息原样推送给订阅者。
func TestPreviewWSStreamsRawJPEGFrames(t *testing.T) {
	m := preview.NewManager()
	h := preview.NewHub()
	handler := PreviewWSHandlerForTest(m, h, func(action string) {})

	frame := []byte{0xff, 0xd8, 0xff, 0xd9, 0x01, 0x02}
	// 先缓存帧再连接：serve 在写循环 goroutine 开头补发缓存帧（时序确定），
	// 避免「Dial 返回但写循环未就绪，Broadcast 非阻塞入队被丢弃」的测试竞态。
	m.StartSession("sn1", preview.StartOptions{})
	m.SetFrame("sn1", "sid", frame)

	server := httptest.NewServer(handler)
	defer server.Close()

	c, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/sn1", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	c.SetReadDeadline(time.Now().Add(2 * time.Second))
	mt, got, err := c.ReadMessage()
	if err != nil {
		t.Fatalf("read frame: %v", err)
	}
	if mt != websocket.BinaryMessage {
		t.Fatalf("message type = %d, want binary", mt)
	}
	if !bytes.Equal(got, frame) {
		t.Fatalf("frame = %v, want %v", got, frame)
	}

	// 连接稳定后再验证实时广播路径：此时写循环必然已就绪（上一帧已送达）。
	h.Broadcast("sn1", frame)
	c.SetReadDeadline(time.Now().Add(2 * time.Second))
	_, got2, err := c.ReadMessage()
	if err != nil {
		t.Fatalf("read broadcast frame: %v", err)
	}
	if !bytes.Equal(got2, frame) {
		t.Fatalf("broadcast frame = %v, want %v", got2, frame)
	}
}

// TestPreviewWSEmptySNRejected 验证缺少 SN 的路径返回 400。
func TestPreviewWSEmptySNRejected(t *testing.T) {
	m := preview.NewManager()
	h := preview.NewHub()
	handler := PreviewWSHandlerForTest(m, h, func(action string) {})

	req := httptest.NewRequest("GET", "/", nil)
	req.Header.Set("Connection", "upgrade")
	req.Header.Set("Upgrade", "websocket")
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for empty sn, got %d", rec.Code)
	}
}
