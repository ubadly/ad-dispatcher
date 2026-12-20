package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"

	"ad-dispatcher/backend/internal/service"
)

// AssetHandler 素材下载与文件管理。
type AssetHandler struct {
	App      *service.App
	AssetDir string
}

// 视频转码预览缓存文件同一时刻只允许一个进程写入，避免并发请求把同一个临时文件写坏。
var previewTranscodeMu sync.Mutex

// assetPath 由 hash 计算存储路径：/assets/{hash前2位}/{hash}.ext。
func (h *AssetHandler) assetPath(hash, ext string) string {
	if len(hash) < 2 {
		return filepath.Join(h.AssetDir, hash+ext)
	}
	prefix := hash[:2]
	return filepath.Join(h.AssetDir, prefix, hash+ext)
}

// PreviewVideo 将视频素材实时转码为浏览器可播放的 H.264 MP4。
// 老浏览器（含 Edge/Chrome 桌面版）通常无法播放 HEVC/H.265 视频轨，
// 管理后台预览统一走此接口，设备端下载仍使用原始文件。
func (h *AssetHandler) PreviewVideo(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	hash := strings.TrimSpace(r.PathValue("hash"))
	if len(hash) < 2 {
		BadRequest(w, "缺少素材标识", traceFrom(ctx))
		return
	}
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		ServerError(w, "视频转码组件不可用", traceFrom(ctx))
		return
	}
	// 从数据库查扩展名，避免 hash 路径猜错。
	var ext string
	if h.App != nil && h.App.Store != nil {
		if a, err := h.App.Store.GetAssetByHash(ctx, hash); err == nil && a != nil {
			ext = a.FileExt
		}
	}
	path := h.assetPath(hash, ext)
	if _, err := os.Stat(path); err != nil {
		Fail(w, http.StatusNotFound, "素材不存在", traceFrom(ctx))
		return
	}

	w.Header().Set("Content-Type", "video/mp4")
	w.Header().Set("Cache-Control", "private, max-age=3600")
	w.Header().Set("X-Content-Type-Options", "nosniff")

	tmp := filepath.Join(os.TempDir(), "preview-"+hash+".mp4")
	previewTranscodeMu.Lock()
	defer previewTranscodeMu.Unlock()
	if info, err := os.Stat(tmp); err == nil && info.Size() > 0 {
		http.ServeFile(w, r, tmp)
		return
	}

	cmd := exec.CommandContext(ctx, "ffmpeg",
		"-y", "-loglevel", "error",
		"-i", path,
		"-map", "0:v:0", "-map", "0:a?",
		"-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
		"-pix_fmt", "yuv420p",
		"-vf", "scale='min(1280,iw)':-2",
		"-c:a", "aac", "-b:a", "128k",
		"-movflags", "+faststart",
		"-f", "mp4", tmp,
	)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		_ = os.Remove(tmp)
		slog.Warn("video preview transcode failed", "err", err.Error(), "stderr", stderr.String())
		ServerError(w, "视频转码失败", traceFrom(ctx))
		return
	}
	http.ServeFile(w, r, tmp)
}

// Download 素材下载：ETag、Cache-Control: immutable、Range 断点续传。
func (h *AssetHandler) Download(w http.ResponseWriter, r *http.Request) {
	// 路径形如 /api/asset/{hash}（可能带 .ext）。
	rest := strings.TrimPrefix(r.URL.Path, "/api/asset/")
	if rest == "" {
		BadRequest(w, "缺少素材标识", traceFrom(r.Context()))
		return
	}
	// 去掉可能的扩展名，取 hash 主体。
	hash := rest
	if i := strings.LastIndex(rest, "."); i > 0 {
		hash = rest[:i]
	}
	if len(hash) < 2 {
		BadRequest(w, "无效素材标识", traceFrom(r.Context()))
		return
	}

	// 优先从数据库查文件扩展名（存储文件名含 ext）。
	ext := ""
	if a, err := h.App.Store.GetAssetByHash(r.Context(), hash); err == nil && a != nil {
		ext = a.FileExt
	}
	// 回退：URL 里带了扩展名。
	if ext == "" {
		if i := strings.LastIndex(rest, "."); i > 0 {
			ext = rest[i:]
		}
	}

	path := h.assetPath(hash, ext)
	f, err := os.Open(path)
	if err != nil {
		if os.IsNotExist(err) {
			ServerError(w, "素材不存在", traceFrom(r.Context()))
			return
		}
		ServerError(w, "素材读取失败", traceFrom(r.Context()))
		return
	}
	defer f.Close()

	stat, err := f.Stat()
	if err != nil {
		ServerError(w, "素材读取失败", traceFrom(r.Context()))
		return
	}

	w.Header().Set("ETag", `"`+hash+`"`)
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	if ct := guessMime(path); ct != "" {
		w.Header().Set("Content-Type", ct)
	}

	// 条件请求：If-None-Match 命中返回 304。
	if inm := r.Header.Get("If-None-Match"); inm != "" && strings.Contains(inm, hash) {
		w.WriteHeader(http.StatusNotModified)
		return
	}

	// Range 断点续传。
	rangeHeader := r.Header.Get("Range")
	if rangeHeader != "" {
		start, end, ok := parseRange(rangeHeader, stat.Size())
		if !ok {
			w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", stat.Size()))
			w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
			return
		}
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, stat.Size()))
		w.Header().Set("Content-Length", strconv.FormatInt(end-start+1, 10))
		w.Header().Set("Accept-Ranges", "bytes")
		w.WriteHeader(http.StatusPartialContent)
		f.Seek(start, io.SeekStart)
		_, _ = io.CopyN(w, f, end-start+1)
		return
	}

	w.Header().Set("Content-Length", strconv.FormatInt(stat.Size(), 10))
	w.Header().Set("Accept-Ranges", "bytes")
	w.WriteHeader(http.StatusOK)
	_, _ = io.Copy(w, f)
}

// parseRange 解析单段 Range: bytes=start-end。
func parseRange(header string, size int64) (int64, int64, bool) {
	if !strings.HasPrefix(header, "bytes=") {
		return 0, 0, false
	}
	spec := strings.TrimPrefix(header, "bytes=")
	parts := strings.SplitN(spec, "-", 2)
	if len(parts) != 2 {
		return 0, 0, false
	}
	start, err1 := strconv.ParseInt(strings.TrimSpace(parts[0]), 10, 64)
	var end int64
	if strings.TrimSpace(parts[1]) == "" {
		end = size - 1
	} else {
		end, err1 = strconv.ParseInt(strings.TrimSpace(parts[1]), 10, 64)
	}
	if err1 != nil || start < 0 || end < start || start >= size {
		return 0, 0, false
	}
	if end >= size {
		end = size - 1
	}
	return start, end, true
}

func guessMime(path string) string {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".gif":
		return "image/gif"
	case ".webp":
		return "image/webp"
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".webm":
		return "video/webm"
	case ".3gp":
		return "video/3gpp"
	case ".mov":
		return "video/quicktime"
	case ".mkv":
		return "video/x-matroska"
	case ".avi":
		return "video/x-msvideo"
	case ".ts":
		return "video/mp2t"
	case ".flv":
		return "video/x-flv"
	default:
		return "application/octet-stream"
	}
}

// SaveUpload 流式保存上传文件：边写临时文件边计算 SHA-256，避免大视频整体读入内存。
// 返回 asset_hash、文件大小、是否命中已有文件（去重）。
func (h *AssetHandler) SaveUpload(src io.Reader, ext string) (string, int64, bool, error) {
	if err := os.MkdirAll(h.AssetDir, 0o755); err != nil {
		return "", 0, false, err
	}
	tmp, err := os.CreateTemp(h.AssetDir, ".upload-*")
	if err != nil {
		return "", 0, false, err
	}
	tmpName := tmp.Name()
	defer func() {
		tmp.Close()
		os.Remove(tmpName)
	}()

	hasher := sha256.New()
	size, err := io.Copy(io.MultiWriter(tmp, hasher), src)
	if err != nil {
		return "", 0, false, err
	}
	if err := tmp.Sync(); err != nil {
		return "", 0, false, err
	}
	hash := hex.EncodeToString(hasher.Sum(nil))

	full := h.assetPath(hash, ext)
	// 已存在同内容文件：直接复用（去重）。
	if _, statErr := os.Stat(full); statErr == nil {
		return hash, size, true, nil
	}
	if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
		return "", 0, false, err
	}
	if err := os.Rename(tmpName, full); err != nil {
		return "", 0, false, err
	}
	return hash, size, false, nil
}

// SaveFile 写入素材文件到 assets 目录，返回相对路径；若已存在（哈希去重）返回 deduplicated。
func (h *AssetHandler) SaveFile(hash, ext string, src io.Reader) (string, bool, error) {
	prefix := hash[:2]
	dir := filepath.Join(h.AssetDir, prefix)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", false, err
	}
	rel := filepath.Join(prefix, hash+ext)
	full := filepath.Join(h.AssetDir, rel)

	// 去重：已存在则直接返回。
	if _, err := os.Stat(full); err == nil {
		return rel, true, nil
	}

	tmp := full + ".tmp"
	out, err := os.Create(tmp)
	if err != nil {
		return "", false, err
	}
	hasher := sha256.New()
	if _, err := io.Copy(io.MultiWriter(out, hasher), src); err != nil {
		out.Close()
		os.Remove(tmp)
		return "", false, err
	}
	if err := out.Close(); err != nil {
		os.Remove(tmp)
		return "", false, err
	}
	// 校验哈希。
	if got := hex.EncodeToString(hasher.Sum(nil)); got != hash {
		os.Remove(tmp)
		return "", false, fmt.Errorf("hash mismatch: got %s want %s", got, hash)
	}
	if err := os.Rename(tmp, full); err != nil {
		os.Remove(tmp)
		return "", false, err
	}
	return rel, false, nil
}
