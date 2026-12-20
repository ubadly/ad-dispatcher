package api

import (
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/service"
)

// DeviceLogHandler 处理设备运行日志压缩包上传与后台下载。
type DeviceLogHandler struct {
	App *service.App
	Dir string
}

const maxDeviceLogUploadBytes = 64 << 20

func (h *DeviceLogHandler) ensureDir() error {
	if h.Dir == "" {
		h.Dir = "../device-logs"
	}
	return os.MkdirAll(h.Dir, 0755)
}

// Upload 设备端上传日志 zip：请求体就是原始 zip 字节，签名覆盖同一份字节。
func (h *DeviceLogHandler) Upload(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	sn := deviceSNFrom(ctx)
	if sn == "" {
		Unauthorized(w, "缺少设备 SN", traceFrom(ctx))
		return
	}
	dev, err := h.App.Store.GetDeviceBySN(ctx, sn)
	if err != nil || dev == nil {
		Unauthorized(w, "设备未注册", traceFrom(ctx))
		return
	}
	if err := h.ensureDir(); err != nil {
		ServerError(w, "创建日志目录失败", traceFrom(ctx))
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxDeviceLogUploadBytes)
	data, err := io.ReadAll(r.Body)
	if err != nil {
		BadRequest(w, "日志文件过大或读取失败", traceFrom(ctx))
		return
	}
	if len(data) == 0 {
		BadRequest(w, "日志文件为空", traceFrom(ctx))
		return
	}
	sha := service.SHA256Hex(data)
	date := time.Now().Format("20060102-150405")
	name := fmt.Sprintf("%s-%s.zip", sn, date)
	name = strings.NewReplacer("/", "_", "\\", "_", "..", "_").Replace(name)
	rel := filepath.Join(date[:8], name)
	full := filepath.Join(h.Dir, rel)
	if err := os.MkdirAll(filepath.Dir(full), 0755); err != nil {
		ServerError(w, "创建日志目录失败", traceFrom(ctx))
		return
	}
	if err := os.WriteFile(full, data, 0644); err != nil {
		ServerError(w, "保存日志失败", traceFrom(ctx))
		return
	}
	rec := &model.DeviceLogUpload{
		DeviceID:   dev.ID,
		SN:         sn,
		FilePath:   rel,
		FileName:   name,
		FileSize:   int64(len(data)),
		SHA256:     sha,
		AppVersion: dev.AppVersion,
		Mime:       "application/zip",
	}
	if err := h.App.Store.InsertDeviceLogUpload(ctx, rec); err != nil {
		ServerError(w, "记录日志上传失败", traceFrom(ctx))
		return
	}
	if h.App.Events != nil {
		h.App.Events.Write(ctx, traceFrom(ctx), sn, "", "device_log_upload", "设备运行日志上传", true,
			map[string]any{"id": rec.ID, "file_name": name, "file_size": rec.FileSize})
	}
	OK(w, map[string]any{"id": rec.ID, "file_size": rec.FileSize, "sha256": sha}, traceFrom(ctx))
}

// List 查询某设备的日志上传历史。
func (h *DeviceLogHandler) List(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if id == 0 {
		BadRequest(w, "无效设备 id", traceFrom(ctx))
		return
	}
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	if page <= 0 {
		page = 1
	}
	if size <= 0 {
		size = 20
	}
	list, total, err := h.App.Store.ListDeviceLogUploads(ctx, id, (page-1)*size, size)
	if err != nil {
		ServerError(w, "查询日志上传记录失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list, "total": total, "page": page, "size": size}, traceFrom(ctx))
}

// Download 后台下载日志压缩包。
func (h *DeviceLogHandler) Download(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	rec, err := h.App.Store.GetDeviceLogUpload(ctx, id)
	if err != nil || rec == nil {
		Fail(w, http.StatusNotFound, "日志不存在", traceFrom(ctx))
		return
	}
	full := filepath.Join(h.Dir, rec.FilePath)
	if _, err := os.Stat(full); err != nil {
		Fail(w, http.StatusNotFound, "日志文件不存在", traceFrom(ctx))
		return
	}
	w.Header().Set("Content-Type", rec.Mime)
	w.Header().Set("Content-Disposition", "attachment; filename=\""+rec.FileName+"\"")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	http.ServeFile(w, r, full)
}
