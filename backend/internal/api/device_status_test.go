package api

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/service"
)

// TestHeartbeatIntervalDefaultAndFloor 验证缺失/过小配置都按最小 10 秒下发，正常配置原样保留。
func TestHeartbeatIntervalDefaultAndFloor(t *testing.T) {
	tests := []struct {
		name  string
		value int
		want  int
	}{
		{name: "missing", value: 0, want: 10},
		{name: "below floor", value: 5, want: 10},
		{name: "configured", value: 25, want: 25},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if got := normalizeHeartbeatSeconds(tc.value); got != tc.want {
				t.Fatalf("normalizeHeartbeatSeconds(%d) = %d, want %d", tc.value, got, tc.want)
			}
		})
	}
}

// TestIdleReturnSecondsNormalization 验证设置页无操作返回秒数的边界处理。
func TestIdleReturnSecondsNormalization(t *testing.T) {
	tests := []struct{ in, want int }{
		{-10, 0}, {0, 0}, {180, 180}, {99999999, 86400},
	}
	for _, tc := range tests {
		if got := normalizeIdleReturnSeconds(tc.in); got != tc.want {
			t.Fatalf("normalizeIdleReturnSeconds(%d) = %d, want %d", tc.in, got, tc.want)
		}
	}
	if got := decodeIdleReturnSeconds(nil); got != 180 {
		t.Fatalf("decodeIdleReturnSeconds(nil) = %d, want 180", got)
	}
	if got := decodeIdleReturnSeconds(json.RawMessage(`0`)); got != 0 {
		t.Fatalf("decodeIdleReturnSeconds(0) = %d, want 0", got)
	}
}

// TestReportStatusWritesMQTTOnlineAndKeepsMsgID 验证完整状态上报会把设备 MQTT 连接状态写入 store，
// 并把 msg_id 保留在 last_status 中，避免刷新回执关联丢失。
func TestReportStatusWritesMQTTOnlineAndKeepsMsgID(t *testing.T) {
	body := `{"msg_id":"abc","mqtt_online":true,"cache_size":1,"storage":{"available":2}}`
	req := httptest.NewRequest("POST", "/api/device/report/status", strings.NewReader(body))
	req = req.WithContext(context.WithValue(req.Context(), deviceSNKey{}, "sn-1"))
	rec := httptest.NewRecorder()

	var lastStatus []byte
	mqttCalled := false
	h := &DeviceHandler{
		updateHeartbeatFn: func(_ context.Context, sn, _ string, cacheSize, available int64, _, _ string, online bool, status []byte) error {
			if sn != "sn-1" {
				t.Fatalf("heartbeat sn = %q, want sn-1", sn)
			}
			if cacheSize != 1 || available != 2 {
				t.Fatalf("heartbeat sizes = (%d,%d), want (1,2)", cacheSize, available)
			}
			if !online {
				t.Fatalf("heartbeat online = false, want true")
			}
			lastStatus = append([]byte(nil), status...)
			return nil
		},
		setMQTTOnlineFn: func(_ context.Context, sn string, online bool) error {
			mqttCalled = true
			if sn != "sn-1" || !online {
				t.Fatalf("SetDeviceMQTTOnline(%q,%v), want (sn-1,true)", sn, online)
			}
			return nil
		},
	}

	h.ReportStatus(rec, req)

	if rec.Code != 200 {
		t.Fatalf("status code = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if !mqttCalled {
		t.Fatalf("SetDeviceMQTTOnline was not called")
	}
	if len(lastStatus) == 0 {
		t.Fatalf("last_status was not written")
	}
	var saved map[string]any
	if err := json.Unmarshal(lastStatus, &saved); err != nil {
		t.Fatalf("last_status is not JSON: %v", err)
	}
	if got, _ := saved["msg_id"].(string); got != "abc" {
		t.Fatalf("last_status msg_id = %q, want abc", got)
	}
}

// TestMqttPayloadForStatusRedactsNonManagedDevices 验证只有已管理设备能拿到 MQTT broker 信息。
func TestMqttPayloadForStatusRedactsNonManagedDevices(t *testing.T) {
	raw := map[string]any{
		"broker":        "mqtt.example.com",
		"port":          1883,
		"username":      "device",
		"password":      "secret",
		"client_prefix": "ad",
	}
	tests := []struct {
		name       string
		status     int
		wantBroker string
	}{
		{name: "managed", status: model.DeviceManaged, wantBroker: "mqtt.example.com"},
		{name: "pending", status: model.DevicePending, wantBroker: ""},
		{name: "disabled", status: model.DeviceDisabled, wantBroker: ""},
		{name: "removed", status: model.DeviceRemoved, wantBroker: ""},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			got := mqttPayloadForStatus(raw, tc.status)
			payload := got.(map[string]any)
			if broker, _ := payload["broker"].(string); broker != tc.wantBroker {
				t.Fatalf("broker = %q, want %q (payload=%v)", broker, tc.wantBroker, payload)
			}
			if _, ok := payload["cache"]; ok {
				t.Fatalf("mqtt payload should not contain unrelated cache settings: %v", payload)
			}
		})
	}
}

// TestAppLatestFileURLHasApkSuffix 验证版本接口返回带 .apk 的下载地址，
// 否则后端 APK 存储带扩展名、下载接口却按无扩展名路径找文件，导致校验失败。
func TestAppLatestFileURLHasApkSuffix(t *testing.T) {
	h := &DeviceHandler{
		latestVersionFn: func(ctx context.Context) (*model.Version, error) {
			return &model.Version{VersionCode: 3, VersionName: "1.1.1", FileHash: "abc123", Changelog: "line1\nline2"}, nil
		},
		App: &service.App{Cfg: &config.Config{}, Events: fakeEvents{}},
	}
	req := httptest.NewRequest("GET", "/api/device/app/latest", nil)
	rec := httptest.NewRecorder()
	h.AppLatest(rec, req)

	var resp struct {
		Data struct {
			Version struct {
				FileURL string `json:"file_url"`
			} `json:"version"`
		} `json:"data"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("decode: %v; body=%s", err, rec.Body.String())
	}
	if resp.Data.Version.FileURL != "/api/asset/abc123.apk" {
		t.Fatalf("file_url = %q, want /api/asset/abc123.apk", resp.Data.Version.FileURL)
	}
}
