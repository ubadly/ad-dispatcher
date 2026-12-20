package api

import (
	"context"
	"errors"
	"io"
	"mime"
	"net/http"
	"strings"

	"ad-dispatcher/backend/internal/preview"
)

// maxPreviewFrameBytes 是单帧上传的硬性上限：60KB，比上限多读 1 字节用于判定超限。
const maxPreviewFrameBytes = 60 * 1024

// PreviewHandler 处理设备屏幕预览帧上传。
// 帧数据仅写入内存会话管理器，绝不落盘或入库。
type PreviewHandler struct {
	Manager *preview.Manager
	// Broadcast 在帧成功写入会话后触发；后续任务注入 WebSocket 广播。
	// 为 nil 时安全跳过。
	Broadcast func(sn string, frame []byte)
	// DeviceManaged 判断设备是否已管理（status==1）；为 nil 时不做设备状态校验
	//（生产路由由 RequireDeviceSign 之后跟 requireManagedDevice 完成）。
	DeviceManaged func(sn string) bool
}

// NewPreviewHandler 创建预览上传处理器。
func NewPreviewHandler(manager *preview.Manager) *PreviewHandler {
	return &PreviewHandler{Manager: manager}
}

// isJPEGContentType 严格解析 Content-Type：媒体类型必须恰为 image/jpeg，
// 允许携带参数（如 image/jpeg; charset=...），拒绝 image/jpegfoo 等前缀误判。
func isJPEGContentType(ct string) bool {
	mediatype, _, err := mime.ParseMediaType(ct)
	if err != nil {
		return false
	}
	return mediatype == "image/jpeg"
}

// UploadFrame 处理 POST /api/device/preview/frame。
func (h *PreviewHandler) UploadFrame(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()

	if ct := r.Header.Get("Content-Type"); !isJPEGContentType(ct) {
		BadRequest(w, "Content-Type 必须为 image/jpeg", traceFrom(ctx))
		return
	}
	sessionID := strings.TrimSpace(r.Header.Get("X-Preview-Session"))
	if sessionID == "" {
		BadRequest(w, "缺少 X-Preview-Session", traceFrom(ctx))
		return
	}
	sn := deviceSNFrom(ctx)
	if sn == "" {
		BadRequest(w, "缺少设备 SN", traceFrom(ctx))
		return
	}
	// 未管理设备（status!=1）不得上传帧；生产路由由中间件兜底，这里兜底直连 handler 的路径。
	if h.DeviceManaged != nil && !h.DeviceManaged(sn) {
		Fail(w, 403, "设备未审核或已禁用", traceFrom(ctx))
		return
	}

	// 读取至多 maxPreviewFrameBytes+1 字节，多读的 1 字节用于判定超限。
	body, err := io.ReadAll(io.LimitReader(r.Body, maxPreviewFrameBytes+1))
	if err != nil {
		BadRequest(w, "读取请求体失败", traceFrom(ctx))
		return
	}
	if len(body) > maxPreviewFrameBytes {
		JSON(w, http.StatusRequestEntityTooLarge, 413, "帧数据超过 60KB 上限", nil, traceFrom(ctx))
		return
	}
	if len(body) == 0 {
		BadRequest(w, "帧数据为空", traceFrom(ctx))
		return
	}

	if err := h.Manager.SetFrame(sn, sessionID, body); err != nil {
		switch {
		case errors.Is(err, preview.ErrFrameTooLarge):
			JSON(w, http.StatusRequestEntityTooLarge, 413, "帧数据超过 60KB 上限", nil, traceFrom(ctx))
		case errors.Is(err, preview.ErrUnknownSession):
			JSON(w, http.StatusConflict, 409, "预览会话不存在", nil, traceFrom(ctx))
		case errors.Is(err, preview.ErrSessionIDMismatch):
			JSON(w, http.StatusConflict, 409, "预览会话不匹配", nil, traceFrom(ctx))
		default:
			ServerError(w, "保存帧失败", traceFrom(ctx))
		}
		return
	}

	// 仅当帧成功写入后才广播。
	if h.Broadcast != nil {
		h.Broadcast(sn, body)
	}
	OK(w, map[string]any{"bytes": len(body)}, traceFrom(ctx))
}

// PreviewFrameHandlerForTest 返回直接可测的 handler；未走签名中间件时从 header 回填 SN。
func PreviewFrameHandlerForTest(m *preview.Manager) http.Handler {
	return PreviewFrameHandlerForTestWithManaged(m, nil)
}

// PreviewFrameHandlerForTestWithManaged 返回带设备状态校验注入的 handler，供测试验证
// 未管理设备被拒绝；managed 为 nil 时不做设备状态校验。
func PreviewFrameHandlerForTestWithManaged(m *preview.Manager, managed func(sn string) bool) http.Handler {
	h := NewPreviewHandler(m)
	h.DeviceManaged = managed
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if sn := r.Header.Get("X-Device-Sn"); sn != "" && deviceSNFrom(r.Context()) == "" {
			r = r.WithContext(context.WithValue(r.Context(), deviceSNKey{}, sn))
		}
		h.UploadFrame(w, r)
	})
}
