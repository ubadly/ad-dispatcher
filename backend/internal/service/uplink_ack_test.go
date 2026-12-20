package service

import (
	"context"
	"log/slog"
	"os"
	"testing"
	"time"
)

// TestUplinkAckCompletesRegistry 验证设备回执按后台下发的 msg_id 回填完成态，
// 否则后台无法把页面等待的指令和回执对应起来。
func TestUplinkAckCompletesRegistry(t *testing.T) {
	registry := NewCommandAckRegistry()
	registry.Register("id1", time.Now().Add(time.Hour))
	handler := NewHandleUplink(nil, nil, slog.New(slog.NewTextHandler(os.Stderr, nil)), registry)
	handler(context.Background(), "device/sn-1/ack", []byte(`{"msg_id":"id1","type":"report_now","ok":true,"error":""}`))
	got, ok := registry.Get("id1")
	if !ok || !got.Done || !got.OK {
		t.Fatalf("ack = %+v, ok=%v; want done and ok", got, ok)
	}
}
