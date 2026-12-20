package service

import (
	"context"
	"encoding/json"
	"log/slog"
	"strings"

	"ad-dispatcher/backend/internal/bizlog"
	"ad-dispatcher/backend/internal/store"
)

// UplinkHandler 处理设备上行的 ack / event / online 消息。
type UplinkHandler struct {
	Store  *store.Store
	Events EventWriter
	Log    *slog.Logger
	AckReg *CommandAckRegistry
}

// NewHandleUplink 构造可由 MQTT 回调和测试共用的上行处理器。
func NewHandleUplink(st *store.Store, events EventWriter, log *slog.Logger, ackReg *CommandAckRegistry) func(context.Context, string, []byte) {
	h := &UplinkHandler{Store: st, Events: events, Log: log, AckReg: ackReg}
	return h.Handle
}

// Handle 处理单个上行消息。
func (h *UplinkHandler) Handle(ctx context.Context, topic string, payload []byte) {
	parts := strings.Split(topic, "/")
	if len(parts) != 3 || parts[0] != "device" {
		return
	}
	sn, kind := parts[1], parts[2]

	var msg struct {
		MsgID   string         `json:"msg_id"`
		Type    string         `json:"type"`
		OK      *bool          `json:"ok"`
		Error   string         `json:"error"`
		Extra   map[string]any `json:"extra"`
		Content string         `json:"content"`
		Online  *bool          `json:"online"`
	}
	if err := json.Unmarshal(payload, &msg); err != nil {
		return
	}

	switch kind {
	case "ack":
		ok := msg.OK != nil && *msg.OK
		if h.AckReg != nil {
			h.AckReg.Complete(msg.MsgID, ok, msg.Error)
		}
		if h.Events != nil {
			h.Events.Write(ctx, "", sn, "", bizlog.CmdAck, "指令回执: "+msg.Type, ok,
				map[string]any{"msg_id": msg.MsgID, "type": msg.Type, "error": msg.Error})
		}
	case "event":
		eventType := msg.Type
		if eventType == "" {
			eventType = "device_event"
		}
		ok := msg.OK == nil || *msg.OK
		if h.Events != nil {
			h.Events.Write(ctx, "", sn, "", eventType, msg.Content, ok, msg.Extra)
		}
	case "online":
		online := msg.Online == nil || *msg.Online
		if h.Store != nil {
			if err := h.Store.SetDeviceMQTTOnline(ctx, sn, online); err != nil && h.Log != nil {
				h.Log.Warn("update mqtt online failed", "module", "mqtt", "sn", sn, "err", err)
			}
		}
	}
}
