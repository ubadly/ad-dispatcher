package api

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/service"
)

type fakeMQTT struct {
	payload []byte
}

func (f *fakeMQTT) Publish(_ string, payload []byte) error {
	f.payload = append([]byte(nil), payload...)
	return nil
}

func (f *fakeMQTT) IsConnected() bool { return true }

type fakeEvents struct{}

func (fakeEvents) Write(context.Context, string, string, string, string, string, bool, map[string]any) {
}

// TestSendDeviceCmdReturnsMsgID 验证指令接口把 MQTT 下发的 msg_id 回传给页面，
// 否则页面无法等待特定指令的回执。
func TestSendDeviceCmdReturnsMsgID(t *testing.T) {
	mqtt := &fakeMQTT{}
	app := &service.App{
		Cfg:         &config.Config{},
		Mqtt:        mqtt,
		Events:      fakeEvents{},
		CommandAcks: service.NewCommandAckRegistry(),
	}
	h := &AdminHandler{
		App:            app,
		deviceSNLookup: func(context.Context, int64) string { return "sn-1" },
	}
	req := httptest.NewRequest("POST", "/api/admin/devices/1/cmd", strings.NewReader(`{"type":"report_now","payload":{}}`))
	rec := httptest.NewRecorder()

	h.SendDeviceCmd(rec, req)

	if rec.Code != 200 {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	var resp struct {
		Code int `json:"code"`
		Data struct {
			MsgID string `json:"msg_id"`
		} `json:"data"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("decode response: %v; body=%s", err, rec.Body.String())
	}
	if resp.Code != 200 {
		t.Fatalf("code = %d, want 200; body=%s", resp.Code, rec.Body.String())
	}
	if resp.Data.MsgID == "" {
		t.Fatalf("msg_id missing in response: %s", rec.Body.String())
	}
	var cmd struct {
		MsgID string `json:"msg_id"`
		Type  string `json:"type"`
	}
	if err := json.Unmarshal(mqtt.payload, &cmd); err != nil {
		t.Fatalf("decode mqtt payload: %v", err)
	}
	if cmd.MsgID != resp.Data.MsgID || cmd.Type != "report_now" {
		t.Fatalf("mqtt cmd = %+v, want msg_id=%s type=report_now", cmd, resp.Data.MsgID)
	}
}

// TestCommandAckEndpoint 验证页面能按 msg_id 查询完成态；未注册的 id 不应被误判为成功。
func TestCommandAckEndpoint(t *testing.T) {
	registry := service.NewCommandAckRegistry()
	registry.Register("done-1", time.Now().Add(time.Hour))
	registry.Register("pending-1", time.Now().Add(time.Hour))
	registry.Complete("done-1", true, "")
	h := &AdminHandler{App: &service.App{CommandAcks: registry}}

	tests := []struct {
		name     string
		msgID    string
		wantDone bool
		wantOK   bool
	}{
		{name: "completed", msgID: "done-1", wantDone: true, wantOK: true},
		{name: "pending", msgID: "pending-1", wantDone: false, wantOK: false},
		{name: "unknown", msgID: "missing", wantDone: false, wantOK: false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			req := httptest.NewRequest("GET", "/api/admin/commands/"+tc.msgID+"/ack", nil)
			req.SetPathValue("msg_id", tc.msgID)
			rec := httptest.NewRecorder()
			if tc.msgID == "missing" {
				(&AdminHandler{App: &service.App{}}).CommandAckStatus(rec, req)
			} else {
				h.CommandAckStatus(rec, req)
			}
			if rec.Code != 200 {
				t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
			}
			var resp struct {
				Data struct {
					Done  bool   `json:"done"`
					OK    bool   `json:"ok"`
					Error string `json:"error"`
				} `json:"data"`
			}
			if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
				t.Fatalf("decode response: %v; body=%s", err, rec.Body.String())
			}
			if resp.Data.Done != tc.wantDone || resp.Data.OK != tc.wantOK {
				t.Fatalf("ack status = %+v, want done=%v ok=%v", resp.Data, tc.wantDone, tc.wantOK)
			}
		})
	}
}
