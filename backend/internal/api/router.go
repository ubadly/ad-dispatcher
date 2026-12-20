package api

import (
	"net/http"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
	"log/slog"
)

// Server 聚合所有 HTTP handler 与依赖。
type Server struct {
	Cfg        *config.Config
	App        *service.App
	Log        *slog.Logger
	Mw         *Middleware
	Dev        *DeviceHandler
	Admin      *AdminHandler
	Asset      *AssetHandler
	LogFile    *DeviceLogHandler
	Preview    *PreviewHandler
	PreviewHub *preview.Hub
	PreviewWS  *PreviewWS
}

// Routes 构建路由（Go 1.22 方法路由）。
func (s *Server) Routes() http.Handler {
	mux := http.NewServeMux()

	// 设备端接口（无需签名：bootstrap 首次上报 / time / asset 下载）。
	mux.HandleFunc("GET /api/time", s.timeHandler)
	mux.HandleFunc("POST /api/device/bootstrap", s.Dev.Bootstrap)
	mux.HandleFunc("GET /api/asset/", s.Asset.Download)

	// 设备端接口（需 HMAC 签名）。
	mux.Handle("GET /api/device/plan", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.Plan)))
	// 配置轮询：终端每 60 秒拉一次，MQTT 配置变更后自动重连（无需重启 App）。
	mux.Handle("GET /api/device/config", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.Config)))
	mux.Handle("POST /api/device/heartbeat", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.Heartbeat)))
	mux.Handle("POST /api/device/report/status", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.ReportStatus)))
	mux.Handle("POST /api/device/report/event", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.ReportEvent)))
	mux.Handle("GET /api/device/app/latest", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.AppLatest)))
	// 下载排队：控制设备同时下载数量（默认严格串行，一台下完再下一台）。
	mux.Handle("POST /api/device/download/acquire", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.AcquireDownloadSlot)))
	mux.Handle("POST /api/device/download/release", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.ReleaseDownloadSlot)))
	// 本地缓存清单上报（已缓存 / 下载中进度 / 已清理）。
	mux.Handle("POST /api/device/report/log", s.Mw.RequireDeviceSign(http.HandlerFunc(s.LogFile.Upload)))
	mux.Handle("POST /api/device/report/cache", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Dev.ReportCache)))
	// 屏幕预览帧上传（仅内存，不落盘/不入库）。
	// 签名校验前限制请求体读取上限（60KB），超限直接 413，避免大 body 被无界读入内存；
	// 签名后校验设备为已管理（status==1），未审核/禁用设备不得上传。
	mux.Handle("POST /api/device/preview/frame",
		s.Mw.RequireDeviceSignWithBodyLimit(s.Mw.requireManagedDevice(http.HandlerFunc(s.Preview.UploadFrame)), maxPreviewFrameBytes))

	// 管理后台接口（需 JWT）。
	admin := s.Mw.RequireAdmin
	mux.HandleFunc("POST /api/admin/login", s.Admin.Login)
	mux.Handle("POST /api/admin/logout", admin(http.HandlerFunc(s.Admin.Logout)))
	mux.Handle("PUT /api/admin/password", admin(http.HandlerFunc(s.Admin.ChangePassword)))
	mux.Handle("GET /api/admin/devices", admin(http.HandlerFunc(s.Admin.ListDevices)))
	mux.Handle("GET /api/admin/devices/{id}/detail", admin(http.HandlerFunc(s.Admin.DeviceDetail)))
	mux.Handle("POST /api/admin/devices/{id}/approve", admin(http.HandlerFunc(s.Admin.ApproveDevice)))
	mux.Handle("POST /api/admin/devices/{id}/disable", admin(http.HandlerFunc(s.Admin.DisableDevice)))
	mux.Handle("PUT /api/admin/devices/{id}", admin(http.HandlerFunc(s.Admin.UpdateDevice)))
	mux.Handle("DELETE /api/admin/devices/{id}", admin(http.HandlerFunc(s.Admin.DeleteDevice)))
	mux.Handle("GET /api/admin/devices/{id}/logs", admin(http.HandlerFunc(s.LogFile.List)))
	mux.Handle("GET /api/admin/device-logs/{id}/download", s.Mw.RequireAdminWithQueryToken(http.HandlerFunc(s.LogFile.Download)))
	mux.Handle("POST /api/admin/devices/{id}/cmd", admin(http.HandlerFunc(s.Admin.SendDeviceCmd)))
	mux.Handle("GET /api/admin/commands/{msg_id}/ack", admin(http.HandlerFunc(s.Admin.CommandAckStatus)))
	mux.Handle("GET /api/admin/groups", admin(http.HandlerFunc(s.Admin.ListGroups)))
	mux.Handle("POST /api/admin/groups", admin(http.HandlerFunc(s.Admin.CreateGroup)))
	mux.Handle("DELETE /api/admin/groups/{id}", admin(http.HandlerFunc(s.Admin.DeleteGroup)))
	mux.Handle("POST /api/admin/assets", admin(http.HandlerFunc(s.Admin.UploadAsset)))
	// 分片上传（断点续传）：init → 多次 PUT 分片 → complete。
	mux.Handle("POST /api/admin/assets/upload/init", admin(http.HandlerFunc(s.Admin.InitChunkUpload)))
	mux.Handle("PUT /api/admin/assets/upload/{id}", admin(http.HandlerFunc(s.Admin.ChunkUpload)))
	mux.Handle("POST /api/admin/assets/upload/{id}/complete", admin(http.HandlerFunc(s.Admin.CompleteChunkUpload)))
	mux.Handle("DELETE /api/admin/assets/upload/{id}", admin(http.HandlerFunc(s.Admin.AbortChunkUpload)))
	mux.Handle("GET /api/admin/assets", admin(http.HandlerFunc(s.Admin.ListAssets)))
	mux.Handle("GET /api/admin/assets/{hash}/preview.mp4", s.Mw.RequireAdminWithQueryToken(http.HandlerFunc(s.Asset.PreviewVideo)))
	mux.Handle("PUT /api/admin/assets/{id}", admin(http.HandlerFunc(s.Admin.UpdateAsset)))
	mux.Handle("GET /api/admin/assets/{id}/refs", admin(http.HandlerFunc(s.Admin.AssetRefPlans)))
	mux.Handle("POST /api/admin/assets/batch-delete", admin(http.HandlerFunc(s.Admin.BatchDeleteAssets)))
	mux.Handle("DELETE /api/admin/assets/{id}", admin(http.HandlerFunc(s.Admin.DeleteAsset)))
	mux.Handle("GET /api/admin/plans", admin(http.HandlerFunc(s.Admin.ListPlans)))
	mux.Handle("POST /api/admin/plans", admin(http.HandlerFunc(s.Admin.CreatePlan)))
	mux.Handle("PUT /api/admin/plans/{id}", admin(http.HandlerFunc(s.Admin.UpdatePlan)))
	mux.Handle("DELETE /api/admin/plans/{id}", admin(http.HandlerFunc(s.Admin.DeletePlan)))
	mux.Handle("POST /api/admin/plans/{id}/push", admin(http.HandlerFunc(s.Admin.PushPlan)))
	mux.Handle("GET /api/admin/plans/{id}/detail", admin(http.HandlerFunc(s.Admin.PlanDetail)))
	mux.Handle("POST /api/admin/versions", admin(http.HandlerFunc(s.Admin.UploadVersion)))
	mux.Handle("GET /api/admin/versions", admin(http.HandlerFunc(s.Admin.ListVersions)))
	mux.Handle("PUT /api/admin/versions/{id}/publish", admin(http.HandlerFunc(s.Admin.PublishVersion)))
	mux.Handle("DELETE /api/admin/versions/{id}", admin(http.HandlerFunc(s.Admin.DeleteVersion)))
	mux.Handle("GET /api/admin/config", admin(http.HandlerFunc(s.Admin.GetConfig)))
	mux.Handle("PUT /api/admin/config", admin(http.HandlerFunc(s.Admin.UpdateConfig)))
	// MQTT 实时连接状态：配置了无效 broker 时后台能立刻看到错误。
	mux.Handle("GET /api/admin/mqtt/status", admin(http.HandlerFunc(s.Admin.MQTTStatus)))
	// 预览 WebSocket：浏览器原生 WebSocket 无法带 Authorization 头，
	// 用专用中间件回落到 ?token= 查询参数（头部 token 仍优先）。
	// 鉴权后再校验设备为已管理（status==1），未审核/禁用设备不得订阅预览流。
	mux.Handle("GET /api/admin/devices/{sn}/preview/ws",
		s.Mw.RequireAdminWithQueryToken(s.Mw.RequireManagedDevice(http.HandlerFunc(s.PreviewWS.Serve))))
	mux.Handle("GET /api/admin/logs", admin(http.HandlerFunc(s.Admin.ListLogs)))
	mux.Handle("GET /api/admin/logs/export", admin(http.HandlerFunc(s.Admin.ExportLogs)))

	// 中间件包裹顺序：trace -> logging。
	return s.Mw.WithLogging(s.Mw.WithTrace(mux))
}

func (s *Server) timeHandler(w http.ResponseWriter, r *http.Request) {
	OK(w, map[string]any{"time": timeNowUnix()}, traceFrom(r.Context()))
}
