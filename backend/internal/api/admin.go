package api

import (
	"bytes"
	"context"
	"encoding/csv"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"ad-dispatcher/backend/internal/bizlog"
	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
)

// AdminHandler 管理后台接口处理器。
type AdminHandler struct {
	App            *service.App
	deviceSNLookup func(context.Context, int64) string
	// PreviewManager 预览会话注册表；用于指令下发成功后补发 capture_now 抓帧。
	PreviewManager *preview.Manager
}

// ---- 认证 ----

// Login 管理员登录。
func (h *AdminHandler) Login(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)

	var req struct {
		Username string `json:"username"`
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if req.Username != h.App.Cfg.DefaultAdmin {
		Fail(w, 401, "用户名或密码错误", traceID)
		return
	}
	if !h.App.VerifyAdminPassword(req.Password) {
		h.App.Events.Write(ctx, traceID, "", req.Username, bizlog.Login, "登录失败", false, nil)
		Fail(w, 401, "用户名或密码错误", traceID)
		return
	}
	token := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{
		"sub": req.Username,
		"iat": time.Now().Unix(),
		"exp": time.Now().Add(h.App.Cfg.JWTExpire).Unix(),
	})
	signed, err := token.SignedString([]byte(h.App.Cfg.JWTSecret))
	if err != nil {
		ServerError(w, "令牌生成失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", req.Username, bizlog.Login, "登录成功", true, nil)
	OK(w, map[string]any{"token": signed, "username": req.Username}, traceID)
}

// Logout 登出（JWT 无状态，仅记日志）。
func (h *AdminHandler) Logout(w http.ResponseWriter, r *http.Request) {
	h.App.Events.Write(r.Context(), traceFrom(r.Context()), "", adminFrom(r.Context()), bizlog.Login, "登出", true, nil)
	OK(w, nil, traceFrom(r.Context()))
}

// ChangePassword 修改管理员密码。
func (h *AdminHandler) ChangePassword(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	var req struct {
		OldPassword string `json:"old_password"`
		NewPassword string `json:"new_password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if !h.App.VerifyAdminPassword(req.OldPassword) {
		Fail(w, 401, "原密码错误", traceID)
		return
	}
	if strings.TrimSpace(req.NewPassword) == "" {
		Fail(w, 400, "新密码不能为空", traceID)
		return
	}
	if err := h.App.SetAdminPassword(ctx, adminFrom(ctx), req.NewPassword); err != nil {
		ServerError(w, "密码修改失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.ConfigChange, "修改管理员密码", true, nil)
	OK(w, nil, traceID)
}

// ---- 设备 ----

func (h *AdminHandler) ListDevices(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var status *int
	if s := r.URL.Query().Get("status"); s != "" {
		if n, err := strconv.Atoi(s); err == nil {
			status = &n
		}
	}
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	if page <= 0 {
		page = 1
	}
	if size <= 0 {
		size = 20
	}
	keyword := r.URL.Query().Get("keyword")
	list, total, err := h.App.Store.ListDevices(ctx, status, keyword, (page-1)*size, size)
	if err != nil {
		ServerError(w, "查询设备失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list, "total": total, "page": page, "size": size}, traceFrom(ctx))
}

// fillStatusFromDevice 用设备主表字段补齐 last_status 展示数据。
// 设备上报字段优先，缺失时才用设备表字段兜底。
func fillStatusFromDevice(status map[string]any, d *model.Device) {
	if status == nil || d == nil {
		return
	}
	putIfAbsent := func(k string, v any) {
		if _, ok := status[k]; !ok || status[k] == nil || status[k] == "" {
			status[k] = v
		}
	}
	putIfAbsent("api_online", d.APIOnline)
	putIfAbsent("mqtt_online", d.MQTTOnline)
	putIfAbsent("online", d.Online)
	putIfAbsent("ip", d.IP)
	putIfAbsent("android_version", d.AndroidVersion)
	putIfAbsent("app_version", d.AppVersion)
	putIfAbsent("app_version_code", d.AppVersionCode)
	putIfAbsent("total_storage", d.TotalStorage)
	putIfAbsent("available_storage", d.AvailableStorage)
	putIfAbsent("cache_size", d.CacheSize)
	putIfAbsent("screen_width", d.ScreenWidth)
	putIfAbsent("screen_height", d.ScreenHeight)
	putIfAbsent("screen_density", d.ScreenDensity)
	putIfAbsent("manufacturer", d.Manufacturer)
	putIfAbsent("brand", d.Brand)
	putIfAbsent("network_type", d.NetworkType)
	putIfAbsent("cpu_model", d.CpuModel)
	putIfAbsent("cpu_cores", d.CpuCores)
	putIfAbsent("total_ram", d.TotalRAM)
}

// DeviceDetail 返回设备详情（含 last_status 完整状态）。
func (h *AdminHandler) DeviceDetail(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if id == 0 {
		BadRequest(w, "无效 id", traceFrom(ctx))
		return
	}
	d, err := h.App.Store.GetDeviceByID(ctx, id)
	if err != nil || d == nil {
		ServerError(w, "设备不存在", traceFrom(ctx))
		return
	}
	var lastStatus map[string]any
	if len(d.LastStatus) > 0 {
		_ = json.Unmarshal(d.LastStatus, &lastStatus)
	}
	if lastStatus == nil {
		lastStatus = map[string]any{}
	}
	// 用设备表字段补齐上报体缺失项，确保 report_now 后详情仍然完整。
	fillStatusFromDevice(lastStatus, d)
	// 反查 hash 对应的名称，附加到 last_status 便于前端展示。
	if lastStatus != nil {
		if ph, ok := lastStatus["current_plan_hash"].(string); ok && ph != "" {
			if name, err := h.App.Store.GetPlanNameByHash(ctx, ph); err == nil && name != "" {
				lastStatus["current_plan_name"] = name
			}
		}
		if ah, ok := lastStatus["current_asset_hash"].(string); ok && ah != "" {
			if a, err := h.App.Store.GetAssetByHash(ctx, ah); err == nil && a != nil {
				lastStatus["current_asset_name"] = a.Name
			}
		}
	}
	OK(w, map[string]any{
		"device":      d,
		"last_status": lastStatus,
	}, traceFrom(ctx))
}

func (h *AdminHandler) ApproveDevice(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if id == 0 {
		BadRequest(w, "无效 id", traceFrom(ctx))
		return
	}
	if err := h.App.Store.UpdateDeviceStatus(ctx, id, model.DeviceManaged); err != nil {
		ServerError(w, "审核失败", traceFrom(ctx))
		return
	}
	sn := h.deviceSN(ctx, id)
	h.App.Events.Write(ctx, traceFrom(ctx), sn, adminFrom(ctx), bizlog.DeviceApprove, "审核通过设备", true, nil)
	// 通过 MQTT 通知设备已审核，触发立即重新 bootstrap 拉策略。
	if sn != "" && h.App.Mqtt != nil && h.App.Mqtt.IsConnected() {
		msg, _ := json.Marshal(map[string]any{
			"msg_id":     service.RandomHex(8),
			"expires_at": time.Now().Add(5 * time.Minute).Unix(),
			"type":       "approved",
			"payload":    map[string]any{},
		})
		_ = h.App.Mqtt.Publish(service.TopicNotify(sn), msg)
	}
	OK(w, nil, traceFrom(ctx))
}

func (h *AdminHandler) DisableDevice(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if id == 0 {
		BadRequest(w, "无效 id", traceFrom(ctx))
		return
	}
	if err := h.App.Store.UpdateDeviceStatus(ctx, id, model.DeviceDisabled); err != nil {
		ServerError(w, "禁用失败", traceFrom(ctx))
		return
	}
	sn := h.deviceSN(ctx, id)
	h.App.Events.Write(ctx, traceFrom(ctx), sn, adminFrom(ctx), bizlog.DeviceDisable, "禁用设备", true, nil)
	// 通过 MQTT 通知设备已禁用：终端立即停止播放并清空展示。
	notifyDeviceDisabled(h, sn)
	OK(w, nil, traceFrom(ctx))
}

// notifyDeviceDisabled 下发 disabled 通知（客户端收到后立即停止播放、清空本地策略）。
func notifyDeviceDisabled(h *AdminHandler, sn string) {
	if sn == "" || h.App.Mqtt == nil || !h.App.Mqtt.IsConnected() {
		return
	}
	msg, _ := json.Marshal(map[string]any{
		"msg_id":     service.RandomHex(8),
		"expires_at": time.Now().Add(5 * time.Minute).Unix(),
		"type":       "disabled",
		"payload":    map[string]any{},
	})
	_ = h.App.Mqtt.Publish(service.TopicNotify(sn), msg)
}

func (h *AdminHandler) UpdateDevice(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	var req struct {
		Name    string `json:"name"`
		Remark  string `json:"remark"`
		GroupID *int64 `json:"group_id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceFrom(ctx))
		return
	}
	if err := h.App.Store.UpdateDevice(ctx, id, req.Name, req.Remark, req.GroupID); err != nil {
		ServerError(w, "更新失败", traceFrom(ctx))
		return
	}
	if sn := h.deviceSN(ctx, id); sn != "" && h.App.Mqtt != nil {
		_, _ = h.App.SendCommand(ctx, sn, "device_name", map[string]any{"name": req.Name}, adminFrom(ctx), traceFrom(ctx))
	}
	OK(w, nil, traceFrom(ctx))
}

// DeleteDevice 移出管理：软删除为「已禁用」，终端立即停止播放，可在已禁用列表恢复。
// 不做物理删除，避免设备继续上报时又回到待审核列表。
func (h *AdminHandler) DeleteDevice(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if err := h.App.Store.UpdateDeviceStatus(ctx, id, model.DeviceDisabled); err != nil {
		ServerError(w, "移出失败", traceFrom(ctx))
		return
	}
	sn := h.deviceSN(ctx, id)
	h.App.Events.Write(ctx, traceFrom(ctx), sn, adminFrom(ctx), bizlog.DeviceDisable, "移出管理（已禁用）", true, nil)
	notifyDeviceDisabled(h, sn)
	OK(w, nil, traceFrom(ctx))
}

// SendDeviceCmd 下发远程指令。
func (h *AdminHandler) SendDeviceCmd(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	sn := h.deviceSN(ctx, pathID(r))
	if sn == "" {
		BadRequest(w, "设备不存在", traceFrom(ctx))
		return
	}
	var req struct {
		Type    string         `json:"type"`
		Payload map[string]any `json:"payload"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceFrom(ctx))
		return
	}
	if req.Type == "" {
		BadRequest(w, "缺少 type", traceFrom(ctx))
		return
	}
	if req.Payload == nil {
		req.Payload = map[string]any{}
	}
	msgID, err := h.App.SendCommand(ctx, sn, req.Type, req.Payload, adminFrom(ctx), traceFrom(ctx))
	if err != nil {
		Fail(w, 500, "指令下发失败: "+err.Error(), traceFrom(ctx))
		return
	}
	// 预览会话活跃且为遥控器指令时补发 capture_now：遥控按键执行后立即抓一帧刷新预览。
	// 其他指令类型（重启、清缓存等）不抓帧。
	if req.Type == "remote_cmd" && h.PreviewManager != nil {
		if sid := h.PreviewManager.GetSessionID(sn); sid != "" {
			_, _ = h.App.SendCommand(ctx, sn, "capture_now", map[string]any{"session_id": sid}, adminFrom(ctx), traceFrom(ctx))
		}
	}
	OK(w, map[string]any{"msg_id": msgID}, traceFrom(ctx))
}

// CommandAckStatus 返回某条指令的回执完成态，供后台详情刷新等待设备响应。
func (h *AdminHandler) CommandAckStatus(w http.ResponseWriter, r *http.Request) {
	msgID := r.PathValue("msg_id")
	var ack service.CommandAck
	var ok bool
	if h.App.CommandAcks != nil {
		ack, ok = h.App.CommandAcks.Get(msgID)
	}
	OK(w, map[string]any{
		"done":  ok && ack.Done,
		"ok":    ok && ack.OK,
		"error": ack.Error,
	}, traceFrom(r.Context()))
}

// ---- 分组 ----

func (h *AdminHandler) ListGroups(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	list, err := h.App.Store.ListGroups(ctx)
	if err != nil {
		ServerError(w, "查询分组失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list}, traceFrom(ctx))
}

func (h *AdminHandler) CreateGroup(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var req struct {
		Name string `json:"name"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.Name == "" {
		BadRequest(w, "缺少 name", traceFrom(ctx))
		return
	}
	id, err := h.App.Store.CreateGroup(ctx, req.Name)
	if err != nil {
		Fail(w, 400, "创建失败（名称可能重复）", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"id": id}, traceFrom(ctx))
}

func (h *AdminHandler) DeleteGroup(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if err := h.App.Store.DeleteGroup(ctx, id); err != nil {
		ServerError(w, "删除分组失败", traceFrom(ctx))
		return
	}
	OK(w, nil, traceFrom(ctx))
}

// ---- 素材 ----

// isJSONContentType 判断请求是否为 JSON。
func isJSONContentType(r *http.Request) bool {
	ct := r.Header.Get("Content-Type")
	return strings.Contains(ct, "application/json")
}

// uploadWebAsset 处理网页素材（JSON 请求：name + url）。
func (h *AdminHandler) uploadWebAsset(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	var req struct {
		Name   string `json:"name"`
		Remark string `json:"remark"`
		URL    string `json:"url"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if req.Name == "" {
		BadRequest(w, "缺少 name", traceID)
		return
	}
	if req.URL == "" {
		BadRequest(w, "网页素材缺少 url", traceID)
		return
	}
	asset := &model.Asset{
		Name:      req.Name,
		Remark:    req.Remark,
		Type:      model.AssetWeb,
		URL:       req.URL,
		AssetHash: service.SHA256Hex([]byte(req.URL)),
		Mime:      "text/html",
	}
	id, err := h.App.Store.InsertAsset(ctx, asset)
	if err != nil {
		ServerError(w, "素材入库失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.AssetUpload, "上传网页素材: "+req.Name, true, map[string]any{"asset_hash": asset.AssetHash, "type": model.AssetWeb})
	OK(w, map[string]any{
		"asset_id": id, "asset_hash": asset.AssetHash, "url": "/api/asset/" + asset.AssetHash,
		"deduplicated": false, "file_size": 0, "mime": "text/html",
	}, traceID)
}

func (h *AdminHandler) UploadAsset(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)

	// JSON 请求：网页素材（无文件上传）。
	if isJSONContentType(r) {
		h.uploadWebAsset(w, r)
		return
	}

	// multipart：file + name + type + url(网页)。
	// 参数放到内存（32MB 以内），文件本体按需流式读取写盘，避免大视频整体驻留内存。
	if err := r.ParseMultipartForm(32 << 20); err != nil {
		BadRequest(w, "上传解析失败: "+err.Error(), traceID)
		return
	}
	assetType, _ := strconv.Atoi(r.FormValue("type"))
	name := r.FormValue("name")
	if assetType == 0 {
		assetType = model.AssetImage
	}

	// 网页素材必须有 name；文件素材 name 为空时用「原始文件名 + 时分秒」自动命名。
	if assetType != model.AssetWeb && name == "" {
		if fhs, ok := r.MultipartForm.File["file"]; ok && len(fhs) > 0 {
			orig := fhs[0].Filename
			base := strings.TrimSuffix(orig, filepath.Ext(orig))
			ext := filepath.Ext(orig)
			name = base + "_" + time.Now().Format("150405") + ext
		}
	}
	if name == "" {
		BadRequest(w, "缺少 name", traceID)
		return
	}
	remark := r.FormValue("remark")

	asset := &model.Asset{Name: name, Remark: remark, Type: assetType}

	if assetType == model.AssetWeb {
		url := r.FormValue("url")
		if url == "" {
			BadRequest(w, "网页素材缺少 url", traceID)
			return
		}
		asset.URL = url
		asset.AssetHash = service.SHA256Hex([]byte(url))
		asset.FileExt = ""
		asset.Mime = "text/html"
	} else {
		file, header, err := r.FormFile("file")
		if err != nil {
			BadRequest(w, "缺少文件", traceID)
			return
		}
		defer file.Close()
		// 流式落盘 + 计算 hash（大视频不整体读入内存）。
		ext := strings.ToLower(filepath.Ext(header.Filename))
		hash, size, dedup, err := (&AssetHandler{AssetDir: h.AssetDir()}).SaveUpload(file, ext)
		if err != nil {
			ServerError(w, "素材存储失败: "+err.Error(), traceID)
			return
		}
		asset.AssetHash = hash
		asset.FileExt = ext
		asset.FileSize = size
		asset.Mime = header.Header.Get("Content-Type")
		if dedup {
			// 已有同 hash 记录则复用，避免重复入库。
			if exist, _ := h.App.Store.GetAssetByHash(ctx, hash); exist != nil {
				OK(w, map[string]any{
					"asset_id": exist.ID, "asset_hash": exist.AssetHash,
					"url": "/api/asset/" + exist.AssetHash, "deduplicated": true,
					"file_size": exist.FileSize, "mime": exist.Mime,
				}, traceID)
				return
			}
		}
	}
	id, err := h.App.Store.InsertAsset(ctx, asset)
	if err != nil {
		ServerError(w, "素材入库失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.AssetUpload, "上传素材: "+name, true, map[string]any{"asset_hash": asset.AssetHash, "type": assetType})
	OK(w, map[string]any{
		"asset_id": id, "asset_hash": asset.AssetHash, "url": "/api/asset/" + asset.AssetHash,
		"deduplicated": false, "file_size": asset.FileSize, "mime": asset.Mime,
	}, traceID)
}

func (h *AdminHandler) ListAssets(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	if page <= 0 {
		page = 1
	}
	if size <= 0 {
		size = 20
	}
	keyword := r.URL.Query().Get("keyword")
	assetType, _ := strconv.Atoi(r.URL.Query().Get("type"))
	list, total, err := h.App.Store.ListAssetsFiltered(ctx, keyword, assetType, (page-1)*size, size)
	if err != nil {
		ServerError(w, "查询素材失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list, "total": total, "page": page, "size": size}, traceFrom(ctx))
}

func (h *AdminHandler) DeleteAsset(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	a, err := h.App.Store.GetAsset(ctx, id)
	if err != nil || a == nil {
		ServerError(w, "素材不存在", traceFrom(ctx))
		return
	}
	// 级联删除：移除策略引用 + 重算 hash + 删素材记录。
	refs, affectedPlans, err := h.App.DeleteAssetCascade(ctx, id)
	if err != nil {
		ServerError(w, "删除失败", traceFrom(ctx))
		return
	}
	h.App.Events.Write(ctx, traceFrom(ctx), "", adminFrom(ctx), bizlog.AssetDelete,
		fmt.Sprintf("删除素材: %s（被 %d 个策略引用，已同步清理）", a.Name, refs), true,
		map[string]any{"asset_hash": a.AssetHash, "refs": refs, "affected_plans": affectedPlans})
	OK(w, map[string]any{"referenced_count": refs, "affected_plans": affectedPlans}, traceFrom(ctx))
}

// UpdateAsset 更新素材名称与备注（落库路径仍用 asset_hash，不变）。
func (h *AdminHandler) UpdateAsset(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	var req struct {
		Name   string `json:"name"`
		Remark string `json:"remark"`
		URL    string `json:"url"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.Name == "" {
		BadRequest(w, "缺少 name", traceFrom(ctx))
		return
	}
	if err := h.App.Store.UpdateAsset(ctx, id, req.Name, req.Remark, req.URL); err != nil {
		ServerError(w, "更新失败", traceFrom(ctx))
		return
	}
	OK(w, nil, traceFrom(ctx))
}

// AssetRefPlans 返回引用某素材的策略名称列表。
func (h *AdminHandler) AssetRefPlans(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	a, err := h.App.Store.GetAsset(ctx, id)
	if err != nil || a == nil {
		ServerError(w, "素材不存在", traceFrom(ctx))
		return
	}
	names, err := h.App.Store.GetAssetRefPlans(ctx, a.AssetHash)
	if err != nil {
		ServerError(w, "查询失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"plans": names}, traceFrom(ctx))
}

// BatchDeleteAssets 批量删除素材（级联清理策略引用）。
func (h *AdminHandler) BatchDeleteAssets(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var req struct {
		IDs []int64 `json:"ids"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || len(req.IDs) == 0 {
		BadRequest(w, "缺少 ids", traceFrom(ctx))
		return
	}
	var totalRefs, totalAffected int
	for _, id := range req.IDs {
		refs, affected, err := h.App.DeleteAssetCascade(ctx, id)
		if err != nil {
			ServerError(w, "批量删除失败", traceFrom(ctx))
			return
		}
		totalRefs += refs
		totalAffected += affected
	}
	h.App.Events.Write(ctx, traceFrom(ctx), "", adminFrom(ctx), bizlog.AssetDelete,
		fmt.Sprintf("批量删除素材 %d 个", len(req.IDs)), true,
		map[string]any{"count": len(req.IDs), "refs": totalRefs, "affected_plans": totalAffected})
	OK(w, map[string]any{"deleted": len(req.IDs), "refs": totalRefs, "affected_plans": totalAffected}, traceFrom(ctx))
}

// ---- 策略 ----

func (h *AdminHandler) ListPlans(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	keyword := r.URL.Query().Get("keyword")
	list, err := h.App.Store.ListPlans(ctx, keyword)
	if err != nil {
		ServerError(w, "查询策略失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list}, traceFrom(ctx))
}

func (h *AdminHandler) CreatePlan(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	p, err := parsePlanBody(r)
	if err != nil {
		BadRequest(w, err.Error(), traceID)
		return
	}
	// 冲突校验：三层叠加。
	if conflicts, err := h.App.ValidatePlanNoConflict(ctx, p); err != nil {
		ServerError(w, "冲突校验失败", traceID)
		return
	} else if len(conflicts) > 0 {
		FailData(w, 400, "存在时间冲突", conflicts, traceID)
		return
	}
	p.PlanHash = service.PlanHash(p)
	id, err := h.App.Store.CreatePlan(ctx, p)
	if err != nil {
		ServerError(w, "创建策略失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.PlanCreate, "新建策略: "+p.Name, true, map[string]any{"plan_id": id, "plan_hash": p.PlanHash})
	OK(w, map[string]any{"id": id, "plan_hash": p.PlanHash}, traceID)
}

func (h *AdminHandler) UpdatePlan(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	p, err := parsePlanBody(r)
	if err != nil {
		BadRequest(w, err.Error(), traceID)
		return
	}
	p.ID = pathID(r)
	// 更新前先拿到旧策略的生效设备，更新后一起通知（范围可能变了）。
	old, _ := h.App.Store.GetPlan(ctx, p.ID)
	// 冲突校验：三层叠加（排除自身）。
	if conflicts, err := h.App.ValidatePlanNoConflict(ctx, p); err != nil {
		ServerError(w, "冲突校验失败", traceID)
		return
	} else if len(conflicts) > 0 {
		FailData(w, 400, "存在时间冲突", conflicts, traceID)
		return
	}
	p.PlanHash = service.PlanHash(p)
	if err := h.App.Store.UpdatePlan(ctx, p); err != nil {
		ServerError(w, "更新策略失败", traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.PlanUpdate, "更新策略: "+p.Name, true, map[string]any{"plan_id": p.ID, "plan_hash": p.PlanHash})
	// 更新后通知受影响设备：停用策略时设备也需要知道（否则会继续播旧策略）。
	seen := map[string]bool{}
	var affected []string
	if old != nil {
		affected = append(affected, h.scopeSNs(ctx, old)...)
	}
	affected = append(affected, h.scopeSNs(ctx, p)...)
	for _, sn := range affected {
		if sn == "" || seen[sn] {
			continue
		}
		seen[sn] = true
		_ = h.App.NotifyPlanChange(ctx, sn, p.PlanHash, traceID)
	}
	OK(w, map[string]any{"plan_hash": p.PlanHash}, traceID)
}

func (h *AdminHandler) DeletePlan(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	id := pathID(r)
	// 删除前先拿到策略与生效设备：删完后需要通知这些设备重新拉取，
	// 否则设备仍会按旧策略继续播放（后台清空策略后设备还在放广告）。
	p, _ := h.App.Store.GetPlan(ctx, id)
	var sns []string
	if p != nil {
		sns = h.scopeSNs(ctx, p)
	}
	if err := h.App.Store.DeletePlan(ctx, id); err != nil {
		ServerError(w, "删除策略失败", traceID)
		return
	}
	// 通知受影响设备重新 bootstrap / 拉策略：此时后端已无该策略，终端会停播并显示「暂无广告策略」。
	for _, sn := range sns {
		_ = h.App.NotifyPlanChange(ctx, sn, "", traceID)
	}
	OK(w, nil, traceID)
}

// PlanDetail 策略详情：策略内容 + 生效设备列表 + 每台设备对该策略素材的缓存情况。
func (h *AdminHandler) PlanDetail(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	id := pathID(r)
	if id == 0 {
		BadRequest(w, "无效 id", traceID)
		return
	}
	p, err := h.App.Store.GetPlan(ctx, id)
	if err != nil || p == nil {
		ServerError(w, "策略不存在", traceID)
		return
	}

	// 策略涉及的全部 asset_hash（去重，保持顺序）。
	hashSet := map[string]bool{}
	var hashes []string
	for _, sl := range p.Slots {
		for _, it := range sl.Items {
			if it.AssetHash != "" && !hashSet[it.AssetHash] {
				hashSet[it.AssetHash] = true
				hashes = append(hashes, it.AssetHash)
			}
		}
	}
	// asset_hash -> 素材名称/大小，便于前端展示。
	assetInfo := map[string]map[string]any{}
	for _, hash := range hashes {
		if a, err := h.App.Store.GetAssetByHash(ctx, hash); err == nil && a != nil {
			assetInfo[hash] = map[string]any{
				"name": a.Name, "remark": a.Remark, "type": a.Type, "file_size": a.FileSize,
			}
		} else {
			assetInfo[hash] = map[string]any{"name": hash, "remark": "", "type": 0, "file_size": 0}
		}
	}

	// 生效设备。
	sns := h.scopeSNs(ctx, p)
	devices := make([]map[string]any, 0, len(sns))
	for _, sn := range sns {
		d, err := h.App.Store.GetDeviceBySN(ctx, sn)
		if err != nil || d == nil {
			continue
		}
		// 该设备的缓存清单：只保留本策略涉及的素材。
		caches, _ := h.App.Store.ListDeviceCaches(ctx, d.ID)
		cacheMap := map[string]*model.DeviceCache{}
		for i := range caches {
			cacheMap[caches[i].AssetHash] = &caches[i]
		}
		items := make([]map[string]any, 0, len(hashes))
		cachedCount := 0
		for _, hash := range hashes {
			row := map[string]any{
				"asset_hash": hash,
				"name":       assetInfo[hash]["name"],
				"remark":     assetInfo[hash]["remark"],
				"type":       assetInfo[hash]["type"],
				"file_size":  assetInfo[hash]["file_size"],
				// 默认：未知（设备尚未上报）
				"state":    -1,
				"progress": 0,
			}
			if c := cacheMap[hash]; c != nil {
				row["state"] = c.State
				row["progress"] = c.Progress
				if c.State == 0 {
					cachedCount++
				}
			}
			items = append(items, row)
		}
		devices = append(devices, map[string]any{
			"id":             d.ID,
			"sn":             d.SN,
			"name":           d.Name,
			"remark":         d.Remark,
			"online":         d.Online,
			"last_online_at": d.LastOnlineAt,
			"group_id":       d.GroupID,
			"cache_size":     d.CacheSize,
			// 本策略素材的缓存统计。
			"asset_total":  len(hashes),
			"asset_cached": cachedCount,
			"items":        items,
		})
	}

	OK(w, map[string]any{
		"plan":    p,
		"devices": devices,
		// 策略素材汇总（无设备时也能看策略内容）。
		"assets": func() []map[string]any {
			out := make([]map[string]any, 0, len(hashes))
			for _, hash := range hashes {
				row := map[string]any{"asset_hash": hash}
				for k, v := range assetInfo[hash] {
					row[k] = v
				}
				out = append(out, row)
			}
			return out
		}(),
	}, traceID)
}

// PushPlan 推送策略：向生效范围内设备下发 plan_notify。
func (h *AdminHandler) PushPlan(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	id := pathID(r)
	p, err := h.App.Store.GetPlan(ctx, id)
	if err != nil || p == nil {
		ServerError(w, "策略不存在", traceID)
		return
	}
	// 收集生效设备 SN。
	sns := h.scopeSNs(ctx, p)
	var failed []string
	for _, sn := range sns {
		if err := h.App.NotifyPlanChange(ctx, sn, p.PlanHash, traceID); err != nil {
			failed = append(failed, sn)
		}
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.PlanPush, "推送策略: "+p.Name, len(failed) == 0,
		map[string]any{"plan_id": p.ID, "plan_hash": p.PlanHash, "devices": len(sns), "failed": failed})
	OK(w, map[string]any{"devices": len(sns), "failed": failed}, traceID)
}

// ---- 版本 ----

func (h *AdminHandler) UploadVersion(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	if err := r.ParseMultipartForm(256 << 20); err != nil {
		BadRequest(w, "上传解析失败", traceID)
		return
	}
	file, header, err := r.FormFile("file")
	if err != nil {
		BadRequest(w, "缺少文件", traceID)
		return
	}
	defer file.Close()
	data, err := io.ReadAll(file)
	if err != nil {
		ServerError(w, "文件读取失败", traceID)
		return
	}
	code, _ := strconv.Atoi(r.FormValue("version_code"))
	name := r.FormValue("version_name")
	changelog := r.FormValue("changelog")
	if name == "" || code <= 0 {
		BadRequest(w, "缺少版本信息", traceID)
		return
	}
	hash := service.SHA256Hex(data)
	ext := strings.ToLower(filepath.Ext(header.Filename))
	rel, _, err := (&AssetHandler{AssetDir: h.AssetDir()}).SaveFile(hash, ext, bytes.NewReader(data))
	if err != nil {
		ServerError(w, "APK 存储失败", traceID)
		return
	}
	v := &model.Version{
		VersionCode: code, VersionName: name, FilePath: rel,
		FileSize: int64(len(data)), FileHash: hash, Changelog: changelog,
	}
	id, err := h.App.Store.InsertVersion(ctx, v)
	if err != nil {
		ServerError(w, "版本入库失败", traceID)
		return
	}
	OK(w, map[string]any{"id": id, "file_hash": hash}, traceID)
}

func (h *AdminHandler) ListVersions(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	list, err := h.App.Store.ListVersions(ctx)
	if err != nil {
		ServerError(w, "查询版本失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list}, traceFrom(ctx))
}

func (h *AdminHandler) PublishVersion(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	var req struct {
		Published bool `json:"published"`
	}
	_ = json.NewDecoder(r.Body).Decode(&req)
	if err := h.App.Store.SetVersionPublished(ctx, id, req.Published); err != nil {
		ServerError(w, "发布失败", traceFrom(ctx))
		return
	}
	OK(w, nil, traceFrom(ctx))
}

// DeleteVersion 软删除版本。
func (h *AdminHandler) DeleteVersion(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := pathID(r)
	if id == 0 {
		BadRequest(w, "无效 id", traceFrom(ctx))
		return
	}
	if err := h.App.Store.DeleteVersion(ctx, id); err != nil {
		ServerError(w, "删除失败", traceFrom(ctx))
		return
	}
	OK(w, nil, traceFrom(ctx))
}

// ---- 配置 ----

func (h *AdminHandler) GetConfig(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	keys := []string{"mqtt", "cache", "heartbeat_interval", "settings_idle_return_seconds", "version_url", "download_concurrency", "default_scale_mode", "default_rotation", "default_transition", "default_item_duration"}
	out := map[string]any{}
	for _, k := range keys {
		raw, _ := h.App.Store.GetSetting(ctx, k)
		if raw != nil {
			var v any
			json.Unmarshal(raw, &v)
			out[k] = v
		}
	}
	// mqtt.broker 为空时回落环境变量，后台展示实际生效的地址，避免出现空输入框。
	if m, ok := out["mqtt"].(map[string]any); ok {
		if s, _ := m["broker"].(string); s == "" {
			m["broker"] = h.App.Cfg.MQTTBroker
			if p, _ := m["port"].(float64); p == 0 {
				m["port"] = h.App.Cfg.MQTTPort
			}
		}
	}
	OK(w, out, traceFrom(ctx))
}

func (h *AdminHandler) UpdateConfig(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	var body map[string]any
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	for k, v := range body {
		if k == "default_rotation" {
			r := 0
			if f, ok := v.(float64); ok {
				r = int(f)
			}
			if r != 0 && r != 90 && r != 180 && r != 270 {
				r = 0
			}
			v = r
		}
		if k == "default_transition" {
			m, _ := v.(map[string]any)
			normalized, err := NormalizeTransition(m)
			if err != nil {
				BadRequest(w, "默认切换动画无效", traceID)
				return
			}
			v = normalized
		}
		if k == "default_item_duration" {
			d := 8
			if f, ok := v.(float64); ok {
				d = int(f)
			}
			if d < 1 {
				d = 1
			}
			if d > 3600 {
				d = 3600
			}
			v = d
		}
		if err := h.App.Store.SetSetting(ctx, k, v); err != nil {
			ServerError(w, "配置保存失败", traceID)
			return
		}
		// 下载并发数变更：立即生效，无需重启服务。
		if k == "download_concurrency" {
			if f, ok := v.(float64); ok && h.App.Downloads != nil {
				h.App.Downloads.SetLimit(int(f))
			}
		}
		// MQTT 配置变更：热重建连接，无需重启后端；终端侧 60 秒轮询也会自动拿到新配置。
		if k == "mqtt" && h.App.OnMQTTConfigChanged != nil {
			if raw, err := json.Marshal(v); err == nil {
				h.App.OnMQTTConfigChanged(raw)
			}
		}
	}
	h.App.Events.Write(ctx, traceID, "", adminFrom(ctx), bizlog.ConfigChange, "修改系统配置", true, map[string]any{"keys": mapKeys(body)})
	OK(w, nil, traceID)
}

// MQTTStatus 返回 MQTT 连接状态，供后台把「配置是否真的生效」看得见。
func (h *AdminHandler) MQTTStatus(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	st := service.MQTTStatus{Configured: false, Connected: false, Error: "status unavailable"}
	if h.App.MQTTStatusFn != nil {
		st = h.App.MQTTStatusFn()
	}
	OK(w, st, traceFrom(ctx))
}

// ---- 日志 ----

func (h *AdminHandler) ListLogs(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	q := r.URL.Query()
	var success *bool
	if s := q.Get("success"); s != "" {
		b := s == "true" || s == "1"
		success = &b
	}
	var from, to *time.Time
	if s := q.Get("from"); s != "" {
		if t, err := time.Parse(time.RFC3339, s); err == nil {
			from = &t
		}
	}
	if s := q.Get("to"); s != "" {
		if t, err := time.Parse(time.RFC3339, s); err == nil {
			to = &t
		}
	}
	page, _ := strconv.Atoi(q.Get("page"))
	size, _ := strconv.Atoi(q.Get("size"))
	if page <= 0 {
		page = 1
	}
	if size <= 0 {
		size = 20
	}
	list, total, err := h.App.Store.ListLogs(ctx, q.Get("sn"), q.Get("event_type"), success, from, to, (page-1)*size, size)
	if err != nil {
		ServerError(w, "查询日志失败", traceFrom(ctx))
		return
	}
	OK(w, map[string]any{"list": list, "total": total, "page": page, "size": size}, traceFrom(ctx))
}

// ExportLogs 导出 CSV。
func (h *AdminHandler) ExportLogs(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	q := r.URL.Query()
	list, err := h.App.Store.ListAllLogs(ctx, q.Get("sn"), q.Get("event_type"), nil, nil)
	if err != nil {
		ServerError(w, "导出失败", traceFrom(ctx))
		return
	}
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", `attachment; filename="business_logs.csv"`)
	cw := csv.NewWriter(w)
	_ = cw.Write([]string{"id", "created_at", "trace_id", "sn", "operator", "event_type", "content", "success"})
	for _, l := range list {
		_ = cw.Write([]string{
			strconv.FormatInt(l.ID, 10),
			l.CreatedAt.Format(time.RFC3339),
			l.TraceID, l.SN, l.Operator, l.EventType, l.Content,
			strconv.FormatBool(l.Success),
		})
	}
	cw.Flush()
}

// ---- 辅助 ----

// AssetDir 返回素材目录。
func (h *AdminHandler) AssetDir() string { return h.App.Cfg.AssetDir }

func pathID(r *http.Request) int64 {
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	return id
}

func (h *AdminHandler) deviceSN(ctx context.Context, id int64) string {
	if h.deviceSNLookup != nil {
		return h.deviceSNLookup(ctx, id)
	}
	d, err := h.App.Store.GetDeviceByID(ctx, id)
	if err != nil || d == nil {
		return ""
	}
	return d.SN
}

// scopeSNs 返回策略生效范围内的设备 SN 列表（SQL 侧过滤，避免全表扫描）。
func (h *AdminHandler) scopeSNs(ctx context.Context, p *model.Plan) []string {
	devs, err := h.App.Store.ListManagedDevicesByScope(ctx, p.ScopeType, p.GroupID, p.DeviceID)
	if err != nil {
		return nil
	}
	sns := make([]string, 0, len(devs))
	for _, d := range devs {
		sns = append(sns, d.SN)
	}
	return sns
}

func parsePlanBody(r *http.Request) (*model.Plan, error) {
	var body struct {
		Name               string          `json:"name"`
		ScopeType          int             `json:"scope_type"`
		GroupID            *int64          `json:"group_id"`
		DeviceID           *int64          `json:"device_id"`
		Enabled            *bool           `json:"enabled"`
		DefaultScaleConfig map[string]any  `json:"default_scale_config"`
		DefaultTransition  map[string]any  `json:"default_transition"`
		Slots              []planSlotInput `json:"slots"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		return nil, fmt.Errorf("参数解析失败")
	}
	if body.Name == "" {
		return nil, fmt.Errorf("缺少 name")
	}
	if len(body.Slots) == 0 {
		return nil, fmt.Errorf("时段不能为空")
	}
	enabled := true
	if body.Enabled != nil {
		enabled = *body.Enabled
	}
	p := &model.Plan{
		Name: body.Name, ScopeType: body.ScopeType, GroupID: body.GroupID, DeviceID: body.DeviceID,
		Enabled: enabled,
	}
	if body.DefaultScaleConfig != nil {
		normalized, err := NormalizeScaleConfig(body.DefaultScaleConfig)
		if err != nil {
			return nil, fmt.Errorf("策略默认显示配置无效: %v", err)
		}
		p.DefaultScaleConfig = &model.ScaleConfig{
			Mode: strValue(normalized["mode"]), Preset: strValue(normalized["preset"]),
			RatioWidth: intValueAny(normalized["ratio_width"]), RatioHeight: intValueAny(normalized["ratio_height"]),
			WidthPx: intValueAny(normalized["width_px"]), HeightPx: intValueAny(normalized["height_px"]),
		}
	}
	if body.DefaultTransition != nil {
		normalized, err := NormalizeTransition(body.DefaultTransition)
		if err != nil {
			return nil, fmt.Errorf("策略默认切换动画无效: %v", err)
		}
		p.DefaultTransition = &model.Transition{
			Mode: strValue(normalized["mode"]), Duration: intValueAny(normalized["duration"]),
		}
	}
	for _, si := range body.Slots {
		sl, err := si.toPlanSlot()
		if err != nil {
			return nil, err
		}
		for i := range sl.Items {
			r := sl.Items[i].Rotation
			if r != 0 && r != 90 && r != 180 && r != 270 {
				return nil, fmt.Errorf("素材播放方向必须为 0/90/180/270")
			}
			// 素材级过渡动画：空串=未配置，其余必须为合法预设（含 none=显式硬切）。
			if t := sl.Items[i].Transition; t != "" && !transitionModes[t] {
				return nil, fmt.Errorf("素材切换动画无效: " + t)
			}
			// 素材级过渡时长：>0 时钳制到 [150,1000]，与设备端 normalizeDuration 一致。
			if d := sl.Items[i].TransitionDuration; d > 0 {
				if d < transitionMinDuration {
					d = transitionMinDuration
				}
				if d > transitionMaxDuration {
					d = transitionMaxDuration
				}
				sl.Items[i].TransitionDuration = d
			}
			if sl.Items[i].ScaleConfig == nil {
				continue
			}
			raw := map[string]any{
				"mode": sl.Items[i].ScaleConfig.Mode, "preset": sl.Items[i].ScaleConfig.Preset,
				"ratio_width": sl.Items[i].ScaleConfig.RatioWidth, "ratio_height": sl.Items[i].ScaleConfig.RatioHeight,
				"width_px": sl.Items[i].ScaleConfig.WidthPx, "height_px": sl.Items[i].ScaleConfig.HeightPx,
			}
			normalized, err := NormalizeScaleConfig(raw)
			if err != nil {
				return nil, fmt.Errorf("素材显示配置无效: %v", err)
			}
			sl.Items[i].ScaleConfig = &model.ScaleConfig{
				Mode: strValue(normalized["mode"]), Preset: strValue(normalized["preset"]),
				RatioWidth: intValueAny(normalized["ratio_width"]), RatioHeight: intValueAny(normalized["ratio_height"]),
				WidthPx: intValueAny(normalized["width_px"]), HeightPx: intValueAny(normalized["height_px"]),
			}
		}
		p.Slots = append(p.Slots, sl)
	}
	return p, nil
}

// planSlotInput 前端提交的 slot 结构。
type planSlotInput struct {
	DateType  int              `json:"date_type"`
	Weekdays  []int            `json:"weekdays"`
	Date      string           `json:"date"`
	StartTime string           `json:"start_time"`
	EndTime   string           `json:"end_time"`
	Items     []model.PlanItem `json:"items"`
	Preload   bool             `json:"preload"`
	Enabled   *bool            `json:"enabled"`
}

func (si planSlotInput) toPlanSlot() (model.PlanSlot, error) {
	if si.StartTime == "" {
		si.StartTime = "00:00"
	}
	if si.EndTime == "" {
		si.EndTime = "23:59"
	}
	if si.StartTime >= si.EndTime {
		return model.PlanSlot{}, fmt.Errorf("时段开始时间必须早于结束时间")
	}
	if si.DateType == 0 {
		if len(si.Weekdays) == 0 {
			return model.PlanSlot{}, fmt.Errorf("每周循环时段需至少选择一个星期")
		}
		for _, w := range si.Weekdays {
			if w < 1 || w > 7 {
				return model.PlanSlot{}, fmt.Errorf("星期值必须在 1-7 之间")
			}
		}
	} else if si.DateType == 1 {
		if _, err := time.Parse("2006-01-02", si.Date); err != nil {
			return model.PlanSlot{}, fmt.Errorf("具体日期格式必须为 YYYY-MM-DD")
		}
	}
	enabled := true
	if si.Enabled != nil {
		enabled = *si.Enabled
	}
	return model.PlanSlot{
		DateType:  si.DateType,
		Weekdays:  si.Weekdays,
		Date:      si.Date,
		StartTime: si.StartTime,
		EndTime:   si.EndTime,
		Items:     si.Items,
		Preload:   si.Preload,
		Enabled:   enabled,
	}, nil
}

func mapKeys(m map[string]any) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	return keys
}

func strValue(v any) string {
	s, _ := v.(string)
	return s
}

func intValueAny(v any) int {
	n, _ := v.(int)
	return n
}
