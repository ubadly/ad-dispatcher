package api

import (
	"context"
	"encoding/json"
	"testing"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
)

func TestPreviewWSSendActionUsesDeviceCommandTypes(t *testing.T) {
	mqtt := &recordingMQTT{}
	app := &service.App{
		Cfg:         &config.Config{},
		Mqtt:        mqtt,
		Events:      fakeEvents{},
		CommandAcks: service.NewCommandAckRegistry(),
	}
	mgr := preview.NewManager()
	sess := mgr.StartSession("sn-1", preview.StartOptions{})
	w := &PreviewWS{Manager: mgr, App: app}

	w.sendAction(context.Background(), "sn-1", "start")
	mgr.StopSession("sn-1")
	w.sendAction(context.Background(), "sn-1", "stop")

	if len(mqtt.payloads) != 2 {
		t.Fatalf("published %d messages, want 2", len(mqtt.payloads))
	}
	var first cmdMsg
	if err := json.Unmarshal(mqtt.payloads[0], &first); err != nil {
		t.Fatal(err)
	}
	if first.Type != "preview_start" {
		t.Fatalf("first type = %q, want preview_start", first.Type)
	}
	if got, _ := first.Payload["session_id"].(string); got != sess.ID {
		t.Fatalf("session_id = %q, want %q", got, sess.ID)
	}
	var second cmdMsg
	if err := json.Unmarshal(mqtt.payloads[1], &second); err != nil {
		t.Fatal(err)
	}
	if second.Type != "preview_stop" {
		t.Fatalf("second type = %q, want preview_stop", second.Type)
	}
}
