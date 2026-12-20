package api

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"ad-dispatcher/backend/internal/bizlog"
	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/service"
)

// 分片上传（支持断点续传）：
//   POST /api/admin/assets/upload/init        初始化/恢复会话，返回 upload_id 与已接收偏移
//   PUT  /api/admin/assets/upload/{id}        上传一个分片（原始字节 + X-Upload-Offset）
//   POST /api/admin/assets/upload/{id}/complete 合并、校验 hash、入库
//   DELETE /api/admin/assets/upload/{id}      放弃本次上传
//
// 分片落盘在 {AssetDir}/.uploads/{id}.part，刷新页面后凭 upload_id 可从断点继续。

var uploadIDRe = regexp.MustCompile(`^[a-f0-9]{32}$`)

// 临时上传文件保留时长：超过则视为废弃，init 时清理。
const uploadTTL = 24 * time.Hour

type chunkUploadMeta struct {
	Filename string `json:"filename"`
	Size     int64  `json:"size"`
	Name     string `json:"name"`
	Type     int    `json:"type"`
	Remark   string `json:"remark"`
	Created  int64  `json:"created"`
}

func (h *AdminHandler) uploadDir() string {
	return filepath.Join(h.AssetDir(), ".uploads")
}

func (h *AdminHandler) partPath(id string) string {
	return filepath.Join(h.uploadDir(), id+".part")
}

func (h *AdminHandler) metaPath(id string) string {
	return filepath.Join(h.uploadDir(), id+".json")
}

func (h *AdminHandler) readUploadMeta(id string) (*chunkUploadMeta, error) {
	raw, err := os.ReadFile(h.metaPath(id))
	if err != nil {
		return nil, err
	}
	var m chunkUploadMeta
	if err := json.Unmarshal(raw, &m); err != nil {
		return nil, err
	}
	return &m, nil
}

// cleanupUploads 清理超时的临时上传文件。
func (h *AdminHandler) cleanupUploads() {
	entries, err := os.ReadDir(h.uploadDir())
	if err != nil {
		return
	}
	now := time.Now()
	for _, e := range entries {
		info, err := e.Info()
		if err != nil {
			continue
		}
		if now.Sub(info.ModTime()) > uploadTTL {
			_ = os.Remove(filepath.Join(h.uploadDir(), e.Name()))
		}
	}
}

// InitChunkUpload 初始化上传会话；传 upload_id 可恢复未完成的上传。
func (h *AdminHandler) InitChunkUpload(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)

	var req struct {
		UploadID string `json:"upload_id"`
		Filename string `json:"filename"`
		Size     int64  `json:"size"`
		Name     string `json:"name"`
		Type     int    `json:"type"`
		Remark   string `json:"remark"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if req.Filename == "" {
		BadRequest(w, "缺少文件名", traceID)
		return
	}
	if err := os.MkdirAll(h.uploadDir(), 0o755); err != nil {
		ServerError(w, "上传目录创建失败", traceID)
		return
	}
	h.cleanupUploads()

	// 尝试恢复：upload_id 合法、分片存在、且文件信息一致才复用。
	if req.UploadID != "" && uploadIDRe.MatchString(req.UploadID) {
		if meta, err := h.readUploadMeta(req.UploadID); err == nil {
			if meta.Filename == req.Filename && meta.Size == req.Size {
				var offset int64
				if st, err := os.Stat(h.partPath(req.UploadID)); err == nil {
					offset = st.Size()
				}
				OK(w, map[string]any{"upload_id": req.UploadID, "offset": offset, "resumed": offset > 0}, traceID)
				return
			}
			// 文件信息不一致：丢弃旧会话。
			h.removeUpload(req.UploadID)
		}
	}

	id := service.RandomHex(16)
	meta := chunkUploadMeta{
		Filename: req.Filename,
		Size:     req.Size,
		Name:     req.Name,
		Type:     req.Type,
		Remark:   req.Remark,
		Created:  time.Now().Unix(),
	}
	raw, _ := json.Marshal(meta)
	if err := os.WriteFile(h.metaPath(id), raw, 0o644); err != nil {
		ServerError(w, "上传会话创建失败", traceID)
		return
	}
	OK(w, map[string]any{"upload_id": id, "offset": 0, "resumed": false}, traceID)
}

// ChunkUpload 追加一个分片；偏移不匹配时返回当前偏移，客户端据此重同步。
func (h *AdminHandler) ChunkUpload(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	id := r.PathValue("id")
	if !uploadIDRe.MatchString(id) {
		BadRequest(w, "无效的 upload_id", traceID)
		return
	}
	meta, err := h.readUploadMeta(id)
	if err != nil {
		BadRequest(w, "上传会话不存在或已过期", traceID)
		return
	}
	offset, err := strconv.ParseInt(r.Header.Get("X-Upload-Offset"), 10, 64)
	if err != nil || offset < 0 {
		BadRequest(w, "缺少 X-Upload-Offset", traceID)
		return
	}
	part := h.partPath(id)
	var current int64
	if st, err := os.Stat(part); err == nil {
		current = st.Size()
	}
	// 偏移不一致（并发/重复提交）：告知客户端当前偏移，由客户端续传。
	if offset != current {
		FailData(w, 409, "上传偏移不匹配", map[string]any{"offset": current}, traceID)
		return
	}

	// 单个分片上限 64MB，防止异常请求写爆磁盘。
	body := http.MaxBytesReader(w, r.Body, 64<<20)
	f, err := os.OpenFile(part, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o644)
	if err != nil {
		ServerError(w, "分片写入失败", traceID)
		return
	}
	n, copyErr := io.Copy(f, body)
	closeErr := f.Close()
	if copyErr != nil || closeErr != nil {
		ServerError(w, "分片写入失败", traceID)
		return
	}
	next := current + n
	// 超出声明大小：直接报错，避免写入无关数据。
	if meta.Size > 0 && next > meta.Size {
		h.removeUpload(id)
		BadRequest(w, "上传内容超出声明大小", traceID)
		return
	}
	OK(w, map[string]any{"offset": next}, traceID)
}

// CompleteChunkUpload 合并分片：流式计算 hash、去重落盘、写入素材表。
func (h *AdminHandler) CompleteChunkUpload(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	id := r.PathValue("id")
	if !uploadIDRe.MatchString(id) {
		BadRequest(w, "无效的 upload_id", traceID)
		return
	}
	meta, err := h.readUploadMeta(id)
	if err != nil {
		BadRequest(w, "上传会话不存在或已过期", traceID)
		return
	}
	part := h.partPath(id)
	st, err := os.Stat(part)
	if err != nil {
		BadRequest(w, "尚未收到任何分片", traceID)
		return
	}
	if meta.Size > 0 && st.Size() != meta.Size {
		FailData(w, 409, "文件尚未上传完整", map[string]any{"offset": st.Size()}, traceID)
		return
	}

	var req struct {
		Name   string `json:"name"`
		Type   int    `json:"type"`
		Remark string `json:"remark"`
	}
	_ = json.NewDecoder(r.Body).Decode(&req)
	if req.Type == 0 {
		req.Type = meta.Type
	}
	if req.Type == 0 {
		req.Type = model.AssetImage
	}
	name := strings.TrimSpace(req.Name)
	if name == "" {
		name = meta.Name
	}
	if name == "" {
		base := strings.TrimSuffix(meta.Filename, filepath.Ext(meta.Filename))
		name = base + "_" + time.Now().Format("150405") + filepath.Ext(meta.Filename)
	}
	remark := req.Remark
	if remark == "" {
		remark = meta.Remark
	}

	// 流式计算 hash（大视频不整体读入内存）。
	hash, size, err := fileSHA256(part)
	if err != nil {
		ServerError(w, "文件读取失败", traceID)
		return
	}
	ext := strings.ToLower(filepath.Ext(meta.Filename))
	assetHandler := &AssetHandler{AssetDir: h.AssetDir()}
	dest := assetHandler.assetPath(hash, ext)

	dedup := false
	if _, statErr := os.Stat(dest); statErr == nil {
		dedup = true
		_ = os.Remove(part)
	} else {
		if err := os.MkdirAll(filepath.Dir(dest), 0o755); err != nil {
			ServerError(w, "素材存储失败", traceID)
			return
		}
		if err := os.Rename(part, dest); err != nil {
			// 跨设备/文件系统 rename 失败时回退为复制。
			if copyErr := copyFile(part, dest); copyErr != nil {
				ServerError(w, "素材存储失败", traceID)
				return
			}
			_ = os.Remove(part)
		}
	}
	_ = os.Remove(h.metaPath(id))

	if dedup {
		if exist, _ := h.App.Store.GetAssetByHash(ctx, hash); exist != nil {
			OK(w, map[string]any{
				"asset_id": exist.ID, "asset_hash": exist.AssetHash,
				"url": "/api/asset/" + exist.AssetHash, "deduplicated": true,
				"file_size": exist.FileSize, "mime": exist.Mime,
			}, traceID)
			return
		}
	}

	asset := &model.Asset{
		Name:      name,
		Remark:    remark,
		Type:      req.Type,
		AssetHash: hash,
		FileExt:   ext,
		FileSize:  size,
		Mime:      mimeByExt(ext),
	}
	assetID, err := h.App.Store.InsertAsset(ctx, asset)
	if err != nil {
		ServerError(w, "素材入库失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.AssetUpload, "上传素材: "+name, true,
		map[string]any{"asset_hash": hash, "type": req.Type, "size": size, "chunked": true})
	OK(w, map[string]any{
		"asset_id": assetID, "asset_hash": hash, "url": "/api/asset/" + hash,
		"deduplicated": dedup, "file_size": size, "mime": asset.Mime,
	}, traceID)
}

// AbortChunkUpload 放弃上传，清理临时文件。
func (h *AdminHandler) AbortChunkUpload(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !uploadIDRe.MatchString(id) {
		BadRequest(w, "无效的 upload_id", traceFrom(r.Context()))
		return
	}
	h.removeUpload(id)
	OK(w, nil, traceFrom(r.Context()))
}

func (h *AdminHandler) removeUpload(id string) {
	_ = os.Remove(h.partPath(id))
	_ = os.Remove(h.metaPath(id))
}

// copyFile 复制文件（rename 跨文件系统失败时的回退）。
func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		_ = os.Remove(dst)
		return err
	}
	return out.Close()
}

// fileSHA256 流式计算文件哈希与大小。
func fileSHA256(path string) (string, int64, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", 0, err
	}
	defer f.Close()
	hasher := sha256.New()
	n, err := io.Copy(hasher, f)
	if err != nil {
		return "", 0, err
	}
	return hex.EncodeToString(hasher.Sum(nil)), n, nil
}

func mimeByExt(ext string) string {
	switch ext {
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".gif":
		return "image/gif"
	case ".webp":
		return "image/webp"
	case ".mp4":
		return "video/mp4"
	case ".webm":
		return "video/webm"
	case ".3gp":
		return "video/3gpp"
	case ".apk":
		return "application/vnd.android.package-archive"
	default:
		return "application/octet-stream"
	}
}
