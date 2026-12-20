package api

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
)

// recordingMQTT 记录所有发布的消息，供测试断言下发顺序。
type recordingMQTT struct {
	topics   []string
	payloads [][]byte
}

func (f *recordingMQTT) Publish(topic string, payload []byte) error {
	f.topics = append(f.topics, topic)
	f.payloads = append(f.payloads, append([]byte(nil), payload...))
	return nil
}

func (f *recordingMQTT) IsConnected() bool { return true }

type cmdMsg struct {
	MsgID   string         `json:"msg_id"`
	Type    string         `json:"type"`
	Payload map[string]any `json:"payload"`
}

// TestSendDeviceCmdCapturesWhenPreviewActive 验证预览会话活跃时，指令下发成功后
// 会紧接着补发一条带 session_id 的 capture_now 指令。
func TestSendDeviceCmdCapturesWhenPreviewActive(t *testing.T) {
	mqtt := &recordingMQTT{}
	app := &service.App{
		Cfg:         &config.Config{},
		Mqtt:        mqtt,
		Events:      fakeEvents{},
		CommandAcks: service.NewCommandAckRegistry(),
	}
	mgr := preview.NewManager()
	sess := mgr.StartSession("sn-1", preview.StartOptions{})

	h := &AdminHandler{
		App:            app,
		PreviewManager: mgr,
		deviceSNLookup: func(context.Context, int64) string { return "sn-1" },
	}
	req := httptest.NewRequest("POST", "/api/admin/devices/1/cmd", strings.NewReader(`{"type":"remote_cmd","payload":{"cmd":"ok"}}`))
	rec := httptest.NewRecorder()

	h.SendDeviceCmd(rec, req)

	if rec.Code != 200 {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if len(mqtt.payloads) != 2 {
		t.Fatalf("published %d messages, want 2 (remote_cmd + capture_now)", len(mqtt.payloads))
	}

	var first cmdMsg
	if err := json.Unmarshal(mqtt.payloads[0], &first); err != nil {
		t.Fatalf("decode first publish: %v", err)
	}
	if first.Type != "remote_cmd" {
		t.Fatalf("first type = %q, want remote_cmd", first.Type)
	}

	var second cmdMsg
	if err := json.Unmarshal(mqtt.payloads[1], &second); err != nil {
		t.Fatalf("decode second publish: %v", err)
	}
	if second.Type != "capture_now" {
		t.Fatalf("second type = %q, want capture_now", second.Type)
	}
	if second.Payload == nil || second.Payload["session_id"] != sess.ID {
		t.Fatalf("capture_now session_id = %v, want %q", second.Payload["session_id"], sess.ID)
	}
}

// TestSendDeviceCmdNoCaptureWithoutPreview 验证无活跃预览会话时不补发 capture_now。
func TestSendDeviceCmdNoCaptureWithoutPreview(t *testing.T) {
	mqtt := &recordingMQTT{}
	app := &service.App{
		Cfg:         &config.Config{},
		Mqtt:        mqtt,
		Events:      fakeEvents{},
		CommandAcks: service.NewCommandAckRegistry(),
	}
	h := &AdminHandler{
		App:            app,
		PreviewManager: preview.NewManager(), // 无会话
		deviceSNLookup: func(context.Context, int64) string { return "sn-1" },
	}
	req := httptest.NewRequest("POST", "/api/admin/devices/1/cmd", strings.NewReader(`{"type":"reboot","payload":{}}`))
	rec := httptest.NewRecorder()

	h.SendDeviceCmd(rec, req)

	if rec.Code != 200 {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if len(mqtt.payloads) != 1 {
		t.Fatalf("published %d messages, want 1 (no capture_now)", len(mqtt.payloads))
	}
	var only cmdMsg
	if err := json.Unmarshal(mqtt.payloads[0], &only); err != nil {
		t.Fatalf("decode publish: %v", err)
	}
	if only.Type != "reboot" {
		t.Fatalf("type = %q, want reboot", only.Type)
	}
}

// TestSendDeviceCmdNoCaptureForNonRemoteCmd 验证即便预览会话活跃，非 remote_cmd 指令
// （如 reboot）也不补发 capture_now，抓帧仅针对遥控器指令。
func TestSendDeviceCmdNoCaptureForNonRemoteCmd(t *testing.T) {
	mqtt := &recordingMQTT{}
	app := &service.App{
		Cfg:         &config.Config{},
		Mqtt:        mqtt,
		Events:      fakeEvents{},
		CommandAcks: service.NewCommandAckRegistry(),
	}
	mgr := preview.NewManager()
	mgr.StartSession("sn-1", preview.StartOptions{}) // 活跃预览会话

	h := &AdminHandler{
		App:            app,
		PreviewManager: mgr,
		deviceSNLookup: func(context.Context, int64) string { return "sn-1" },
	}
	req := httptest.NewRequest("POST", "/api/admin/devices/1/cmd", strings.NewReader(`{"type":"reboot","payload":{}}`))
	rec := httptest.NewRecorder()

	h.SendDeviceCmd(rec, req)

	if rec.Code != 200 {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if len(mqtt.payloads) != 1 {
		t.Fatalf("published %d messages, want 1 (no capture_now for reboot)", len(mqtt.payloads))
	}
	var only cmdMsg
	if err := json.Unmarshal(mqtt.payloads[0], &only); err != nil {
		t.Fatalf("decode publish: %v", err)
	}
	if only.Type != "reboot" {
		t.Fatalf("type = %q, want reboot", only.Type)
	}
}
