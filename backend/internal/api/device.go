package api

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"

	"ad-dispatcher/backend/internal/bizlog"
	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/service"
)

const minHeartbeatSeconds = 10

func normalizeHeartbeatSeconds(hb int) int {
	if hb < minHeartbeatSeconds {
		return minHeartbeatSeconds
	}
	return hb
}

// DeviceHandler 设备端接口处理器。
type DeviceHandler struct {
	App               *service.App
	updateHeartbeatFn func(ctx context.Context, sn, ip string, cacheSize, available int64, planHash, assetHash string, online bool, status []byte) error
	setMQTTOnlineFn   func(ctx context.Context, sn string, online bool) error
	latestVersionFn   func(ctx context.Context) (*model.Version, error)
	getDeviceFn       func(ctx context.Context, sn string) (*model.Device, error)
}

// bootstrapRequest 设备 bootstrap 入参。
type bootstrapRequest struct {
	SN             string  `json:"sn"`
	PlanHash       string  `json:"plan_hash"`
	Name           string  `json:"name"`
	Model          string  `json:"model"`
	Manufacturer   string  `json:"manufacturer"`
	Brand          string  `json:"brand"`
	AndroidVersion string  `json:"android_version"`
	AppVersion     string  `json:"app_version"`
	AppVersionCode int     `json:"app_version_code"`
	TotalStorage   int64   `json:"total_storage"`
	AvailableStore int64   `json:"available_storage"`
	WifiInfo       string  `json:"wifi_info"`
	IP             string  `json:"ip"`
	PublicIP       string  `json:"public_ip"`
	NetworkType    string  `json:"network_type"`
	CpuModel       string  `json:"cpu_model"`
	CpuCores       int     `json:"cpu_cores"`
	TotalRAM       int64   `json:"total_ram"`
	ScreenWidth    int     `json:"screen_width"`
	ScreenHeight   int     `json:"screen_height"`
	ScreenDensity  float32 `json:"screen_density"`
}

// Bootstrap 首次/每次启动：上报 SN，返回 MQTT/缓存配置，对比 plan_hash。
func withSNSuffix(name, sn string) string {
	base := strings.TrimSpace(name)
	prefix := strings.TrimSpace(sn)
	if len(prefix) > 6 {
		prefix = prefix[:6]
	}
	if prefix == "" {
		return base
	}
	suffix := "-" + prefix
	if strings.HasSuffix(base, suffix) {
		return base
	}
	if base == "" {
		return suffix
	}
	return base + suffix
}

func (h *DeviceHandler) Bootstrap(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)

	body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20+1))
	if err != nil || len(body) > 1<<20 {
		BadRequest(w, "请求体过大或读取失败", traceID)
		return
	}
	var req bootstrapRequest
	if err := json.Unmarshal(body, &req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if strings.TrimSpace(req.SN) == "" {
		BadRequest(w, "缺少 sn", traceID)
		return
	}

	// 首次注册没有既有凭据；之后的 bootstrap 必须证明调用方持有设备密钥。
	// 这样 SN 只能作为标识符，不能被用来读取配置或刷新设备状态。
	existing, err := h.App.Store.GetDeviceBySN(ctx, req.SN)
	if err != nil {
		ServerError(w, "查询设备失败", traceID)
		return
	}
	if existing != nil {
		if r.Header.Get("X-Device-Sn") != req.SN || !h.App.CheckDeviceSign(r, body, existing.Secret) {
			Unauthorized(w, "设备注册需要有效签名", traceID)
			return
		}
	}

	// 首次上报：生成密钥，状态待审核；已存在设备沿用数据库中的密钥。
	secret := service.NewDeviceSecret(req.SN, h.App.Cfg.DeviceSecret)
	// 出口 IP：从请求来源提取（经 nginx/frp 反代后为公网出口 IP）。
	publicIP := extractPublicIP(r)

	dev := &model.Device{
		SN:               req.SN,
		Name:             req.Name,
		Secret:           secret,
		IP:               req.IP,
		PublicIP:         publicIP,
		WifiInfo:         req.WifiInfo,
		TotalStorage:     req.TotalStorage,
		AvailableStorage: req.AvailableStore,
		AndroidVersion:   req.AndroidVersion,
		AppVersion:       req.AppVersion,
		AppVersionCode:   req.AppVersionCode,
		Manufacturer:     req.Manufacturer,
		Brand:            req.Brand,
		NetworkType:      req.NetworkType,
		CpuModel:         req.CpuModel,
		CpuCores:         req.CpuCores,
		TotalRAM:         req.TotalRAM,
		ScreenWidth:      req.ScreenWidth,
		ScreenHeight:     req.ScreenHeight,
		ScreenDensity:    req.ScreenDensity,
	}
	isNew, err := h.App.Store.UpsertDeviceRegister(ctx, dev)
	if err != nil {
		ServerError(w, "设备注册失败", traceID)
		return
	}
	if isNew {
		h.App.Events.Write(ctx, traceID, req.SN, "", bizlog.DeviceRegister, "设备首次上报，进入待审核", true, nil)
	} else {
		h.App.Events.Write(ctx, traceID, req.SN, "", bizlog.DeviceOnline, "设备上线", true, nil)
	}

	// 从 DB 取设备真实 secret（首次上报刚写入，已存在则是历史 secret），下发给设备用于后续签名。
	devFull, err := h.App.Store.GetDeviceBySN(ctx, req.SN)
	if err != nil || devFull == nil {
		ServerError(w, "查询设备失败", traceID)
		return
	}

	// 拉取配置。
	mqttCfg, cacheCfg, heartbeat, versionURL, scaleCfg, defaultRotation, idleReturnSeconds, transitionCfg := h.configPayload()

	// 审核状态：待审核/禁用/移出不返回策略，也不返回 MQTT 连接参数。
	status := devFull.Status
	mqttCfg = mqttPayloadForStatus(mqttCfg, status)

	deviceName := devFull.Name
	if !devFull.NameEdited {
		deviceName = withSNSuffix(devFull.Name, devFull.SN)
	}

	resp := map[string]any{
		"device_name":                  deviceName,
		"mqtt":                         mqttCfg,
		"cache":                        cacheCfg,
		"heartbeat_interval":           heartbeat,
		"settings_idle_return_seconds": idleReturnSeconds,
		"version_url":                  versionURL,
		"default_scale_mode":           scaleCfg,
		"default_rotation":             defaultRotation,
		"default_transition":           transitionCfg,
		"device_authorized":            status == model.DeviceManaged,
		"device_status":                status,
		"time":                         timeNowUnix(),
	}

	// 设备密钥只在首次注册响应中发放。后续 bootstrap 必须使用已有密钥签名，
	// 绝不再次回显持久凭据。
	if isNew {
		resp["device_secret"] = devFull.Secret
	}

	// 审核状态：待审核/禁用/移出不返回策略。
	if status == model.DeviceDisabled || status == model.DeviceRemoved {
		// 明确告知设备已被禁用：终端应立即停止播放并清除本地策略。
		resp["plan_status"] = "disabled"
		resp["plan"] = nil
		OK(w, resp, traceID)
		return
	}
	if status != model.DeviceManaged {
		// 未审核（待审核 / 已移出）：终端显示「设备尚未通过审核」。
		resp["plan_status"] = "pending"
		resp["plan"] = nil
		OK(w, resp, traceID)
		return
	}

	// 已管理：按 plan_hash 判断是否返回新策略。
	plan, err := h.resolveActivePlan(ctx, devFull)
	if err != nil {
		ServerError(w, "查询播放策略失败", traceID)
		return
	}
	if plan == nil {
		// 已审核但后台没有配置生效策略：终端应停止播放并显示「暂无广告策略」，
		// 不能回退到旧缓存（否则后台清了策略设备还在播）。
		resp["plan_status"] = "no_plan"
		resp["plan"] = nil
		OK(w, resp, traceID)
		return
	}
	if req.PlanHash != "" && req.PlanHash == plan.PlanHash {
		resp["plan_status"] = "unchanged"
		resp["plan"] = nil
	} else {
		resp["plan_status"] = "changed"
		resp["plan"] = h.planPayload(plan)
	}
	OK(w, resp, traceID)
}

// Plan 拉取当前生效策略。
func (h *DeviceHandler) Plan(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	dev, err := h.App.Store.GetDeviceBySN(ctx, sn)
	if err != nil || dev == nil {
		ServerError(w, "设备不存在", traceID)
		return
	}
	if dev.Status != model.DeviceManaged {
		Fail(w, 403, "设备未审核或已禁用", traceID)
		return
	}
	plan, err := h.resolveActivePlan(ctx, dev)
	if err != nil {
		ServerError(w, "查询播放策略失败", traceID)
		return
	}
	if plan == nil {
		OK(w, map[string]any{"plan": nil}, traceID)
		return
	}
	OK(w, map[string]any{"plan": h.planPayload(plan)}, traceID)
}

// resolveActivePlan 按优先级（单设备 > 分组 > 全局）取设备生效策略。
func (h *DeviceHandler) resolveActivePlan(ctx context.Context, dev *model.Device) (*model.Plan, error) {
	plans, err := h.App.Store.ResolvePlansForDevice(ctx, dev.ID, dev.GroupID)
	if err != nil {
		return nil, err
	}
	// plans 已按 单设备→分组→全局 顺序返回，取第一个。
	if len(plans) == 0 {
		return nil, nil
	}
	return &plans[0], nil
}

// Heartbeat 心跳上报。
func (h *DeviceHandler) Heartbeat(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	var req struct {
		Online bool `json:"online"`
		// MQTT 真实连接状态：由 Android 端根据 MqttService 状态上报，避免用 API 在线冒充 MQTT 在线。
		MQTTOnline        bool    `json:"mqtt_online"`
		PlanHash          string  `json:"current_plan_hash"`
		AssetHash         string  `json:"current_asset_hash"`
		Progress          float64 `json:"progress"`
		PlayProgress      int     `json:"play_progress"`
		PlayProgressTotal int     `json:"play_progress_total"`
		CacheSize         int64   `json:"cache_size"`
		Available         int64   `json:"available_storage"`
		Total             int64   `json:"total_storage"`
		Network           string  `json:"network"`
		AppVersion        string  `json:"app_version"`
		AppVersionCode    int     `json:"app_version_code"`
		AndroidVersion    string  `json:"android_version"`
		IP                string  `json:"ip"`
		Error             string  `json:"error"`
		// 屏幕信息。
		ScreenWidth   int     `json:"screen_width"`
		ScreenHeight  int     `json:"screen_height"`
		ScreenDensity float32 `json:"screen_density"`
		// 当前显示比例（设备级设置）：fill / fit / 空。
		ScaleMode string `json:"scale_mode"`
		// 设备能力（编解码器/图片格式等 JSON 对象）。
		Capability map[string]any `json:"capability"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	status, _ := json.Marshal(req)
	ip := req.IP
	if ip == "" {
		// fallback：取对端地址并去掉端口号。
		ip = r.RemoteAddr
		if idx := strings.LastIndex(ip, ":"); idx > 0 {
			ip = ip[:idx]
		}
	}
	if err := h.App.Store.UpdateDeviceHeartbeat(ctx, sn, ip, req.CacheSize, req.Available, req.PlanHash, req.AssetHash, req.Online, status); err != nil {
		ServerError(w, "心跳上报失败", traceID)
		return
	}
	if err := h.App.Store.SetDeviceMQTTOnline(ctx, sn, req.MQTTOnline); err != nil {
		_ = err // MQTT 在线状态更新失败不影响心跳主流程，broker 在线声明仍可维护该状态
	}
	if req.AndroidVersion != "" {
		_ = h.App.Store.UpdateDeviceVersions(ctx, sn, req.AndroidVersion, req.Total, req.AppVersion, req.AppVersionCode)
	}
	if req.ScreenWidth > 0 || req.ScreenHeight > 0 {
		_ = h.App.Store.UpdateDeviceScreenInfo(ctx, sn, req.ScreenWidth, req.ScreenHeight, req.ScreenDensity)
	}
	resp := map[string]any{"heartbeat_interval": h.heartbeatInterval()}
	// 回传设备状态：终端凭此判断是否已被禁用（MQTT 通知丢失时的兜底）。
	if st, err := h.statusOf(sn); err == nil {
		resp["status"] = st
	}
	OK(w, resp, traceID)
}

// ReportStatus 完整状态上报。
func (h *DeviceHandler) ReportStatus(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	var raw map[string]any
	if err := json.NewDecoder(r.Body).Decode(&raw); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	mqttOnline, _ := raw["mqtt_online"].(bool)
	// 完整状态上报可能只带当前命令相关字段；合并进已有 last_status，
	// 避免 report_now 把心跳里的屏幕/能力/网络等字段冲掉。
	getDevice := h.getDeviceFn
	if getDevice == nil && h.App != nil && h.App.Store != nil {
		getDevice = h.App.Store.GetDeviceBySN
	}
	if getDevice != nil {
		if dev, err := getDevice(ctx, sn); err == nil && dev != nil && len(dev.LastStatus) > 0 {
			var old map[string]any
			if json.Unmarshal(dev.LastStatus, &old) == nil && old != nil {
				merged := make(map[string]any, len(old)+len(raw))
				for k, v := range old {
					merged[k] = v
				}
				for k, v := range raw {
					merged[k] = v
				}
				raw = merged
			}
		}
	}
	status, _ := json.Marshal(raw)
	cacheSize, _ := raw["cache_size"].(float64)
	available, _ := raw["storage"].(map[string]any)
	var avail int64
	if v, ok := available["available"].(float64); ok {
		avail = int64(v)
	}
	if err := h.updateDeviceHeartbeat(ctx, sn, r.RemoteAddr, int64(cacheSize), avail, "", "", true, status); err != nil {
		ServerError(w, "状态上报失败", traceID)
		return
	}
	if err := h.setDeviceMQTTOnline(ctx, sn, mqttOnline); err != nil {
		_ = err // 状态主流程已成功，MQTT 状态更新失败仅记录运行日志。
	}
	appVersion, _ := raw["app_version"].(string)
	appVersionCode := 0
	if v, ok := raw["app_version_code"].(float64); ok {
		appVersionCode = int(v)
	}
	if appVersion != "" || appVersionCode > 0 {
		_ = h.App.Store.UpdateDeviceVersions(ctx, sn, "", 0, appVersion, appVersionCode)
	}
	OK(w, nil, traceID)
}

func (h *DeviceHandler) updateDeviceHeartbeat(ctx context.Context, sn, ip string, cacheSize, available int64, planHash, assetHash string, online bool, status []byte) error {
	if h.updateHeartbeatFn != nil {
		return h.updateHeartbeatFn(ctx, sn, ip, cacheSize, available, planHash, assetHash, online, status)
	}
	return h.App.Store.UpdateDeviceHeartbeat(ctx, sn, ip, cacheSize, available, planHash, assetHash, online, status)
}

func (h *DeviceHandler) setDeviceMQTTOnline(ctx context.Context, sn string, online bool) error {
	if h.setMQTTOnlineFn != nil {
		return h.setMQTTOnlineFn(ctx, sn, online)
	}
	return h.App.Store.SetDeviceMQTTOnline(ctx, sn, online)
}

// ReportEvent 事件上报（缓存清理、播放异常等）。
func (h *DeviceHandler) ReportEvent(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	var req struct {
		EventType string         `json:"event_type"`
		Content   string         `json:"content"`
		Extra     map[string]any `json:"extra"`
		Success   bool           `json:"success"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	if req.EventType == "" {
		BadRequest(w, "缺少 event_type", traceID)
		return
	}
	if req.Extra == nil {
		req.Extra = map[string]any{}
	}
	h.App.Events.Write(ctx, traceID, sn, "", req.EventType, req.Content, req.Success, req.Extra)
	OK(w, nil, traceID)
}

// AcquireDownloadSlot 申请下载名额：全局队列，同一时刻只有 limit 台设备下载（默认 1）。
// 返回 allowed=false 时客户端应按 wait_seconds 退避后重试（严格串行，先到先得）。
func (h *DeviceHandler) AcquireDownloadSlot(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	// 请求体保留 plan_hash 字段用于兼容旧客户端，但队列已改为全局，不再按策略隔离。
	var req struct {
		PlanHash string `json:"plan_hash"`
	}
	_ = json.NewDecoder(r.Body).Decode(&req)

	// 设备状态校验：禁用/移出设备不参与下载。
	dev, err := h.App.Store.GetDeviceBySN(ctx, sn)
	if err != nil || dev == nil {
		ServerError(w, "设备不存在", traceID)
		return
	}
	if dev.Status != model.DeviceManaged {
		Fail(w, 403, "设备未审核或已禁用", traceID)
		return
	}
	if h.App.Downloads == nil {
		// 未启用排队：直接放行。
		OK(w, map[string]any{"allowed": true, "position": 0, "wait_seconds": 0}, traceID)
		return
	}
	allowed, pos, wait := h.App.Downloads.Acquire(sn)
	OK(w, map[string]any{
		"allowed":      allowed,
		"position":     pos,
		"wait_seconds": wait,
	}, traceID)
}

// ReleaseDownloadSlot 释放下载名额，放行下一台排队设备。
func (h *DeviceHandler) ReleaseDownloadSlot(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	sn := deviceSNFrom(ctx)
	if h.App.Downloads != nil {
		h.App.Downloads.Release(sn)
	}
	OK(w, nil, traceFrom(ctx))
}

// Config 仅返回配置项（MQTT / 缓存 / 素材域名 / 心跳 / 版本地址），不含策略。
// 终端按固定周期轮询它：后台改了 MQTT 配置后，设备无需重启即可自动重连。
func (h *DeviceHandler) Config(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)
	dev, err := h.App.Store.GetDeviceBySN(ctx, sn)
	if err != nil || dev == nil {
		ServerError(w, "查询设备状态失败", traceID)
		return
	}
	status := dev.Status
	mqttCfg, cacheCfg, heartbeat, versionURL, scaleCfg, defaultRotation, idleReturnSeconds, transitionCfg := h.configPayload()
	mqttCfg = mqttPayloadForStatus(mqttCfg, status)
	OK(w, map[string]any{
		"mqtt":                         mqttCfg,
		"cache":                        cacheCfg,
		"heartbeat_interval":           heartbeat,
		"settings_idle_return_seconds": idleReturnSeconds,
		"version_url":                  versionURL,
		"default_scale_mode":           scaleCfg,
		"default_rotation":             defaultRotation,
		"default_transition":           transitionCfg,
		"device_authorized":            status == model.DeviceManaged,
		"device_status":                status,
		"time":                         timeNowUnix(),
	}, traceID)
}

// ReportCache 上报本地缓存清单（已缓存 / 下载中 / 已清理）。
// 终端在下载完成、缓存清理后调用；下载过程中可高频上报进度（轻量 JSON）。
func (h *DeviceHandler) ReportCache(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	sn := deviceSNFrom(ctx)

	var req struct {
		// 已缓存的 asset_hash 列表（全量覆盖）。
		Cached []string `json:"cached"`
		// 本次被清理的 asset_hash 列表。
		Cleared []string `json:"cleared"`
		// 正在下载的素材进度：asset_hash -> 0-100。
		Downloading map[string]int `json:"downloading"`
		// 素材文件大小：asset_hash -> 字节数（终端直接上报，避免后端反查）。
		Sizes map[string]int64 `json:"sizes"`
		// 设备缓存占用（可选，随上报一起更新）。
		CacheSize int64 `json:"cache_size"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		BadRequest(w, "参数解析失败", traceID)
		return
	}
	dev, err := h.App.Store.GetDeviceBySN(ctx, sn)
	if err != nil || dev == nil {
		ServerError(w, "设备不存在", traceID)
		return
	}
	if req.Downloading == nil {
		req.Downloading = map[string]int{}
	}
	if req.Sizes == nil {
		req.Sizes = map[string]int64{}
	}
	if err := h.App.Store.ReportDeviceCaches(ctx, dev.ID, req.Cached, req.Cleared, req.Downloading, req.Sizes); err != nil {
		// 记录具体原因，便于排查（如素材已删除导致的约束问题）。
		h.App.Events.Write(ctx, traceID, sn, "", bizlog.CacheReportError, "缓存清单上报失败: "+err.Error(), false,
			map[string]any{"err": err.Error()})
		ServerError(w, "缓存清单上报失败: "+err.Error(), traceID)
		return
	}
	// 有清理事件时写入业务日志，便于后台追溯。
	if len(req.Cleared) > 0 {
		h.App.Events.Write(ctx, traceID, sn, "", bizlog.CacheClean,
			fmt.Sprintf("设备清理缓存 %d 个素材", len(req.Cleared)), true,
			map[string]any{"count": len(req.Cleared), "hashes": req.Cleared})
	}
	OK(w, map[string]any{"cached": len(req.Cached), "cleared": len(req.Cleared)}, traceID)
}

// AppLatest 最新版本信息。
func (h *DeviceHandler) AppLatest(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	traceID := traceFrom(ctx)
	v, err := h.latestVersion(ctx)
	if err != nil {
		ServerError(w, "查询版本失败", traceID)
		return
	}
	if v == nil {
		OK(w, map[string]any{"version": nil}, traceID)
		return
	}
	h.App.Events.Write(ctx, traceID, deviceSNFrom(ctx), "", bizlog.VersionCheck, "版本检测", true, map[string]any{"version_name": v.VersionName})
	OK(w, map[string]any{
		"version": map[string]any{
			"version_code": v.VersionCode,
			"version_name": v.VersionName,
			"changelog":    v.Changelog,
			"file_hash":    v.FileHash,
			"file_url":     "/api/asset/" + v.FileHash + ".apk",
		},
	}, traceID)
}

func (h *DeviceHandler) latestVersion(ctx context.Context) (*model.Version, error) {
	if h.latestVersionFn != nil {
		return h.latestVersionFn(ctx)
	}
	return h.App.Store.LatestPublishedVersion(ctx)
}

// ---- 辅助 ----

// mqttPayloadForStatus 只给已管理设备返回可用 MQTT 连接参数。
// 待审核/禁用/移出设备即使调用 bootstrap/config，也不应拿到 broker 地址。
func mqttPayloadForStatus(raw any, status int) any {
	if status != model.DeviceManaged {
		return map[string]any{}
	}
	return raw
}

func (h *DeviceHandler) statusOf(sn string) (int, error) {
	d, err := h.App.Store.GetDeviceBySN(contextBackground(), sn)
	if err != nil || d == nil {
		return model.DevicePending, err
	}
	return d.Status, nil
}

// configPayload 读取下发给终端的配置。
// 注意：素材与后台同域（同一端口/域名），不再单独下发 asset_domain，
// 终端一律用自己配置的 baseUrl 拼接 /api/asset/{hash}。
func (h *DeviceHandler) configPayload() (any, any, int, string, map[string]any, int, int, map[string]any) {
	mqttRaw, _ := h.App.Store.GetSetting(contextBackground(), "mqtt")
	cacheRaw, _ := h.App.Store.GetSetting(contextBackground(), "cache")
	hbRaw, _ := h.App.Store.GetSetting(contextBackground(), "heartbeat_interval")
	idleRaw, _ := h.App.Store.GetSetting(contextBackground(), "settings_idle_return_seconds")
	verRaw, _ := h.App.Store.GetSetting(contextBackground(), "version_url")
	scaleRaw, _ := h.App.Store.GetSetting(contextBackground(), "default_scale_mode")
	rotationRaw, _ := h.App.Store.GetSetting(contextBackground(), "default_rotation")
	transitionRaw, _ := h.App.Store.GetSetting(contextBackground(), "default_transition")

	var mqttCfg, cacheCfg any
	json.Unmarshal(mqttRaw, &mqttCfg)
	json.Unmarshal(cacheRaw, &cacheCfg)

	var hb int
	json.Unmarshal(hbRaw, &hb)
	// 设置页无操作自动返回播放页的等待秒数；缺失（旧库未迁移）默认 180，0 表示禁用。
	idleReturn := decodeIdleReturnSeconds(idleRaw)
	var ver string
	json.Unmarshal(verRaw, &ver)

	if mqttCfg == nil {
		mqttCfg = map[string]any{}
	}
	// broker 为空表示沿用后端自身环境变量（compose 内是服务名 mqtt）。
	// 不能把空的 broker 下发给终端，否则终端连不上；这里回填后端实际使用的地址。
	if m, ok := mqttCfg.(map[string]any); ok {
		if s, _ := m["broker"].(string); s == "" {
			m["broker"] = h.App.Cfg.MQTTBroker
			if p, _ := m["port"].(float64); p == 0 {
				m["port"] = h.App.Cfg.MQTTPort
			}
		}
	}
	if cacheCfg == nil {
		cacheCfg = map[string]any{}
	}
	if hb <= 0 {
		hb = minHeartbeatSeconds
	}
	var scaleCfg map[string]any
	if len(scaleRaw) > 0 {
		_ = json.Unmarshal(scaleRaw, &scaleCfg)
	}
	if normalized, err := NormalizeScaleConfig(scaleCfg); err == nil {
		scaleCfg = normalized
	} else {
		scaleCfg = map[string]any{"mode": "fill"}
	}
	var rotation int
	if len(rotationRaw) > 0 {
		_ = json.Unmarshal(rotationRaw, &rotation)
	}
	if rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270 {
		rotation = 0
	}
	var transitionCfg map[string]any
	if len(transitionRaw) > 0 {
		_ = json.Unmarshal(transitionRaw, &transitionCfg)
	}
	if normalized, err := NormalizeTransition(transitionCfg); err == nil {
		transitionCfg = normalized
	} else {
		transitionCfg = map[string]any{"mode": "none", "duration": transitionDefaultDuration}
	}
	return mqttCfg, cacheCfg, normalizeHeartbeatSeconds(hb), ver, scaleCfg, rotation, idleReturn, transitionCfg
}

// decodeIdleReturnSeconds 兼容旧库：配置缺失时默认 180 秒；无法解析时也回落到 180。
func decodeIdleReturnSeconds(raw json.RawMessage) int {
	if len(raw) == 0 || string(raw) == "null" {
		return 180
	}
	var v int
	if err := json.Unmarshal(raw, &v); err != nil {
		return 180
	}
	return normalizeIdleReturnSeconds(v)
}

// normalizeIdleReturnSeconds 校验设置页无操作返回秒数：负数按 0（禁用），上限 24 小时。
// 0 由终端解释成「不自动返回」；后台缺省由 migration 默认 180 提供。
func normalizeIdleReturnSeconds(v int) int {
	if v < 0 {
		return 0
	}
	const maxSeconds = 24 * 60 * 60
	if v > maxSeconds {
		return maxSeconds
	}
	return v
}

func (h *DeviceHandler) heartbeatInterval() int {
	_, _, hb, _, _, _, _, _ := h.configPayload()
	return hb
}

// planPayload 构造返回给终端的策略（slots 结构，asset_hash -> 下载路径）。
func (h *DeviceHandler) planPayload(plan *model.Plan) map[string]any {
	slots := make([]map[string]any, 0, len(plan.Slots))
	for _, sl := range plan.Slots {
		items := make([]map[string]any, 0, len(sl.Items))
		for _, it := range sl.Items {
			m := map[string]any{"type": it.Type}
			if it.AssetHash != "" {
				m["asset_hash"] = it.AssetHash
				m["url"] = "/api/asset/" + it.AssetHash
			}
			if it.URL != "" {
				m["url"] = it.URL
			}
			if it.Duration != 0 {
				m["duration"] = it.Duration
			}
			if it.Volume != 0 {
				m["volume"] = it.Volume
			}
			if it.Muted {
				m["muted"] = true
			}
			if it.Loop {
				m["loop"] = true
			}
			if it.AutoRefresh {
				m["auto_refresh"] = true
			}
			if it.RefreshInterval != 0 {
				m["refresh_interval"] = it.RefreshInterval
			}
			if it.Rotation == 90 || it.Rotation == 180 || it.Rotation == 270 {
				m["rotation"] = it.Rotation
			}
			if it.ScaleConfig != nil {
				m["scale_config"] = it.ScaleConfig
			}
			if it.Transition != "" {
				m["transition"] = it.Transition
				if it.TransitionDuration > 0 {
					m["transition_duration"] = it.TransitionDuration
				}
			}
			items = append(items, m)
		}
		slots = append(slots, map[string]any{
			"default_scale_config": plan.DefaultScaleConfig,
			"default_transition":   plan.DefaultTransition,
			"date_type":            sl.DateType,
			"weekdays":             sl.Weekdays,
			"date":                 sl.Date,
			"start_time":           sl.StartTime,
			"end_time":             sl.EndTime,
			"preload":              sl.Preload,
			"enabled":              sl.Enabled,
			"items":                items,
		})
	}
	return map[string]any{
		"plan_hash": plan.PlanHash,
		"name":      plan.Name,
		"slots":     slots,
	}
}

func timeNowUnix() int64 { return time.Now().Unix() }

// extractPublicIP 从请求中提取出口 IP（优先 X-Forwarded-For，其次 RemoteAddr），去掉端口。
func extractPublicIP(r *http.Request) string {
	ip := r.Header.Get("X-Forwarded-For")
	if idx := strings.Index(ip, ","); idx > 0 {
		ip = ip[:idx]
	}
	ip = strings.TrimSpace(ip)
	if ip == "" {
		ip = r.Header.Get("X-Real-IP")
	}
	if ip == "" {
		ip = r.RemoteAddr
	}
	if idx := strings.LastIndex(ip, ":"); idx > 0 {
		ip = ip[:idx]
	}
	return strings.Trim(ip, "[]")
}

func parseIntDefault(s string, def int) int {
	if n, err := strconv.Atoi(s); err == nil {
		return n
	}
	return def
}
