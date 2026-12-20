package bizlog

import (
	"context"
	"encoding/json"

	"ad-dispatcher/backend/internal/db"
)

// EventType 业务事件类型枚举。
const (
	DeviceRegister   = "device_register"
	DeviceApprove    = "device_approve"
	DeviceDisable    = "device_disable"
	DeviceOnline     = "device_online"
	DeviceOffline    = "device_offline"
	AssetUpload      = "asset_upload"
	AssetDelete      = "asset_delete"
	PlanCreate       = "plan_create"
	PlanUpdate       = "plan_update"
	PlanPush         = "plan_push"
	CmdSend          = "cmd_send"
	CmdAck           = "cmd_ack"
	CacheClean       = "cache_clean"
	VersionCheck     = "version_check"
	VersionDownload  = "version_download"
	PlayError        = "play_error"
	Login            = "login"
	ConfigChange     = "config_change"
	AssetDownload    = "asset_download"
	SlotActivate     = "slot_activate"
	// CacheReportError 缓存清单上报失败（设备端上报体异常 / 数据库写入失败）。
	CacheReportError = "cache_report_error"
)

// Writer 业务事件日志入库器。
type Writer struct{ db *db.DB }

func NewWriter(d *db.DB) *Writer { return &Writer{db: d} }

// Write 写入一条业务事件日志；extra 序列化为 JSONB。
func (w *Writer) Write(ctx context.Context, traceID, sn, operator, eventType, content string, success bool, extra map[string]any) {
	extraJSON, _ := json.Marshal(extra)
	if extraJSON == nil {
		extraJSON = []byte("{}")
	}
	if _, err := w.db.Pool.Exec(ctx, `INSERT INTO business_logs
		(trace_id, sn, operator, event_type, content, extra, success) VALUES ($1,$2,$3,$4,$5,$6,$7)`,
		traceID, sn, operator, eventType, content, extraJSON, success); err != nil {
		// 业务日志写入失败不影响主流程，仅记录到服务日志由调用方处理。
		w.db.Log.Error("bizlog write failed", "event", eventType, "err", err)
	}
}
