package store

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"

	"ad-dispatcher/backend/internal/db"
	"ad-dispatcher/backend/internal/model"
)

// Store 数据访问层。
type Store struct{ DB *db.DB }

func New(d *db.DB) *Store { return &Store{DB: d} }

// 在线判定 SQL 片段（放在 SELECT 里现算，避免依赖后台定时任务）。
//
//   - API 在线：最近一次 HTTP 请求（心跳 / bootstrap）在窗口内。心跳默认 60s，
//     这里留 150s 容忍一次丢包，超过即判定 API 离线。
//   - MQTT 在线：直接读库。终端连上后发 retained 在线声明，断线由 broker 发遗嘱
//     （同样 retained），因此库里的值就是 broker 认知的最终状态，重启也不会丢。
//
// 查询结果列顺序：..., online, api_online, mqtt_online, last_online_at, ...
func apiOnlineWindowSeconds(heartbeatInterval int) int {
	window := heartbeatInterval * 3
	if window < 30 {
		return 30
	}
	return window
}

func onlineSelectCols(heartbeatSeconds int) string {
	cutoff := fmt.Sprintf("now() - interval '%d seconds'", apiOnlineWindowSeconds(heartbeatSeconds))
	return `(COALESCE(api_online AND last_online_at > ` + cutoff + `, false) OR mqtt_online) AS online,
	COALESCE(api_online AND last_online_at > ` + cutoff + `, false) AS api_online,
	mqtt_online`
}

// ---- devices ----

func (s *Store) GetDeviceBySN(ctx context.Context, sn string) (*model.Device, error) {
	var d model.Device
	var groupID *int64
	var lastStatus []byte
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,sn,name,original_name,remark,name_edited,group_id,status,secret,`+onlineSelectCols(s.settingHeartbeatSeconds(ctx))+`,last_online_at,
		ip,public_ip,wifi_info,total_storage,available_storage,cache_size,android_version,app_version,app_version_code,
		screen_width,screen_height,screen_density,manufacturer,brand,network_type,cpu_model,cpu_cores,total_ram,
		last_status,created_at,updated_at FROM devices WHERE sn=$1`, sn).
		Scan(&d.ID, &d.SN, &d.Name, &d.OriginalName, &d.Remark, &d.NameEdited, &groupID, &d.Status, &d.Secret, &d.Online, &d.APIOnline, &d.MQTTOnline, &d.LastOnlineAt,
			&d.IP, &d.PublicIP, &d.WifiInfo, &d.TotalStorage, &d.AvailableStorage, &d.CacheSize, &d.AndroidVersion,
			&d.AppVersion, &d.AppVersionCode, &d.ScreenWidth, &d.ScreenHeight, &d.ScreenDensity, &d.Manufacturer, &d.Brand,
			&d.NetworkType, &d.CpuModel, &d.CpuCores, &d.TotalRAM, &lastStatus, &d.CreatedAt, &d.UpdatedAt)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	d.GroupID = groupID
	d.LastStatus = lastStatus
	return &d, nil
}

// GetDeviceByID 按 id 查设备（含 last_status 原始 JSON）。
func (s *Store) GetDeviceByID(ctx context.Context, id int64) (*model.Device, error) {
	var d model.Device
	var groupID *int64
	var lastStatus []byte
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,sn,name,original_name,remark,name_edited,group_id,status,secret,`+onlineSelectCols(s.settingHeartbeatSeconds(ctx))+`,last_online_at,
		ip,public_ip,wifi_info,total_storage,available_storage,cache_size,android_version,app_version,app_version_code,
		screen_width,screen_height,screen_density,manufacturer,brand,network_type,cpu_model,cpu_cores,total_ram,
		last_status,created_at,updated_at FROM devices WHERE id=$1`, id).
		Scan(&d.ID, &d.SN, &d.Name, &d.OriginalName, &d.Remark, &d.NameEdited, &groupID, &d.Status, &d.Secret, &d.Online, &d.APIOnline, &d.MQTTOnline, &d.LastOnlineAt,
			&d.IP, &d.PublicIP, &d.WifiInfo, &d.TotalStorage, &d.AvailableStorage, &d.CacheSize, &d.AndroidVersion,
			&d.AppVersion, &d.AppVersionCode, &d.ScreenWidth, &d.ScreenHeight, &d.ScreenDensity, &d.Manufacturer, &d.Brand,
			&d.NetworkType, &d.CpuModel, &d.CpuCores, &d.TotalRAM, &lastStatus, &d.CreatedAt, &d.UpdatedAt)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	d.GroupID = groupID
	d.LastStatus = lastStatus
	return &d, nil
}

// UpsertDeviceRegister 首次上报：SN 不存在则创建（待审核），存在则更新基础信息。
func (s *Store) UpsertDeviceRegister(ctx context.Context, d *model.Device) (bool, error) {
	existing, err := s.GetDeviceBySN(ctx, d.SN)
	if err != nil {
		return false, err
	}
	if existing != nil {
		// 已存在：仅更新基础信息与在线状态，不改变审核状态。
		_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET ip=$1, public_ip=$2, wifi_info=$3, total_storage=$4,
			available_storage=$5, android_version=$6, app_version=$7, app_version_code=$8, manufacturer=$9, brand=$10,
			network_type=$11, cpu_model=$12, cpu_cores=$13, total_ram=$14,
			screen_width=$15, screen_height=$16, screen_density=$17,
			original_name=CASE WHEN name_edited THEN original_name ELSE $19 END,
			online=true, api_online=true, last_online_at=now(), updated_at=now() WHERE sn=$18`,
			d.IP, d.PublicIP, d.WifiInfo, d.TotalStorage, d.AvailableStorage, d.AndroidVersion, d.AppVersion, d.AppVersionCode,
			d.Manufacturer, d.Brand, d.NetworkType, d.CpuModel, d.CpuCores, d.TotalRAM,
			d.ScreenWidth, d.ScreenHeight, d.ScreenDensity, d.SN, d.Name)
		return false, err
	}
	_, err = s.DB.Pool.Exec(ctx, `INSERT INTO devices
		(sn,name,original_name,remark,status,secret,online,api_online,last_online_at,ip,public_ip,wifi_info,total_storage,available_storage,
		 android_version,app_version,app_version_code,screen_width,screen_height,screen_density,
		 manufacturer,brand,network_type,cpu_model,cpu_cores,total_ram,created_at,updated_at)
		VALUES ($1,$2,$2,$3,0,$4,true,true,now(),$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20,$21,now(),now())`,
		d.SN, d.Name, d.Remark, d.Secret, d.IP, d.PublicIP, d.WifiInfo, d.TotalStorage, d.AvailableStorage,
		d.AndroidVersion, d.AppVersion, d.AppVersionCode, d.ScreenWidth, d.ScreenHeight, d.ScreenDensity,
		d.Manufacturer, d.Brand, d.NetworkType, d.CpuModel, d.CpuCores, d.TotalRAM)
	return true, err
}

func (s *Store) UpdateDeviceHeartbeat(ctx context.Context, sn, ip string, cacheSize, available int64, planHash, assetHash string, online bool, lastStatus []byte) error {
	// 心跳成功到达即证明 HTTP 链路可用：api_online 置 true。
	// online 是聚合字段（API 或 MQTT 任一在线），供旧前端 / 判定逻辑继续使用。
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET online=$1 OR mqtt_online, api_online=$1, last_online_at=now(), ip=$2, cache_size=$3,
		available_storage=$4, last_status=$5, updated_at=now() WHERE sn=$6`,
		online, ip, cacheSize, available, lastStatus, sn)
	return err
}

// SetDeviceMQTTOnline 更新设备 MQTT 在线状态（终端连接/断开声明，或遗嘱消息）。
func (s *Store) SetDeviceMQTTOnline(ctx context.Context, sn string, online bool) error {
	if !online {
		_, err := s.DB.Pool.Exec(ctx, `UPDATE devices
			SET mqtt_online=false, online=(COALESCE(api_online, false) AND last_online_at > now() - interval '30 seconds'), updated_at=now() WHERE sn=$1`, sn)
		return err
	}
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices
		SET mqtt_online=true, mqtt_seen_at=now(), online=true, updated_at=now() WHERE sn=$1`, sn)
	return err
}

// ListDevicesByMQTTOnline 查询 MQTT 在线/离线设备 SN（离线判定兜底用）。
func (s *Store) ListDevicesByMQTTOnline(ctx context.Context, online bool) ([]string, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT sn FROM devices WHERE mqtt_online=$1`, online)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]string, 0)
	for rows.Next() {
		var sn string
		if err := rows.Scan(&sn); err != nil {
			return nil, err
		}
		out = append(out, sn)
	}
	return out, rows.Err()
}

// UpdateDeviceScreenInfo 更新设备屏幕信息（覆盖更新）。
func (s *Store) UpdateDeviceScreenInfo(ctx context.Context, sn string, width, height int, density float32) error {
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET screen_width=$1, screen_height=$2, screen_density=$3, updated_at=now() WHERE sn=$4`,
		width, height, density, sn)
	return err
}

// UpdateDeviceVersions 更新设备 Android 版本、App 版本与总存储。
func (s *Store) UpdateDeviceVersions(ctx context.Context, sn, androidVersion string, totalStorage int64, appVersion string, appVersionCode int) error {
	set := []string{"updated_at=now()"}
	args := []any{}
	if androidVersion != "" {
		set = append(set, fmt.Sprintf("android_version=$%d", len(args)+1))
		args = append(args, androidVersion)
	}
	if totalStorage > 0 {
		set = append(set, fmt.Sprintf("total_storage=$%d", len(args)+1))
		args = append(args, totalStorage)
	}
	if appVersion != "" {
		set = append(set, fmt.Sprintf("app_version=$%d", len(args)+1))
		args = append(args, appVersion)
	}
	if appVersionCode > 0 {
		set = append(set, fmt.Sprintf("app_version_code=$%d", len(args)+1))
		args = append(args, appVersionCode)
	}
	args = append(args, sn)
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET `+strings.Join(set, ",")+` WHERE sn=$`+fmt.Sprint(len(args)), args...)
	return err
}

func deviceListWhere(status *int, keyword string) (string, []any) {
	conditions := make([]string, 0, 3)
	args := make([]any, 0, 4)
	if status != nil {
		conditions = append(conditions, fmt.Sprintf("status = $%d", len(args)+1))
		args = append(args, *status)
	}
	// 待审核设备超过 1 分钟未上报，不再出现在列表里；历史记录保留。
	conditions = append(conditions, fmt.Sprintf("(status <> %d OR last_online_at >= now() - interval '1 minute')", model.DevicePending))
	if keyword != "" {
		like := fmt.Sprintf("$%d", len(args)+1)
		conditions = append(conditions, fmt.Sprintf(`(
			sn ILIKE %[1]s OR name ILIKE %[1]s OR remark ILIKE %[1]s OR ip ILIKE %[1]s OR public_ip ILIKE %[1]s
			OR EXISTS (SELECT 1 FROM groups g WHERE g.id = devices.group_id AND g.name ILIKE %[1]s)
		)`, like))
		args = append(args, "%"+keyword+"%")
	}
	return " WHERE " + strings.Join(conditions, " AND "), args
}

func planSearchWhere(keyword string) (string, []any) {
	if keyword == "" {
		return "", nil
	}
	return ` WHERE (
		name ILIKE $1 OR plan_hash ILIKE $1
		OR EXISTS (SELECT 1 FROM groups g WHERE g.id = plans.group_id AND g.name ILIKE $1)
		OR EXISTS (SELECT 1 FROM devices d WHERE d.id = plans.device_id AND (d.sn ILIKE $1 OR d.name ILIKE $1))
	)`, []any{"%" + keyword + "%"}
}

func assetSearchPredicate(keyword string) (string, []any) {
	if keyword == "" {
		return "", nil
	}
	return " AND (name ILIKE $1 OR remark ILIKE $1 OR asset_hash ILIKE $1)", []any{"%" + keyword + "%"}
}

func (s *Store) ListDevices(ctx context.Context, status *int, keyword string, offset, limit int) ([]model.Device, int, error) {
	where, args := deviceListWhere(status, keyword)
	var total int
	if err := s.DB.Pool.QueryRow(ctx, `SELECT count(*) FROM devices`+where, args...).Scan(&total); err != nil {
		return nil, 0, err
	}
	args = append(args, limit, offset)
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,sn,name,original_name,remark,name_edited,group_id,status,`+onlineSelectCols(s.settingHeartbeatSeconds(ctx))+`,last_online_at,
		ip,public_ip,wifi_info,total_storage,available_storage,cache_size,android_version,app_version,app_version_code,
		screen_width,screen_height,screen_density,manufacturer,brand,network_type,cpu_model,cpu_cores,total_ram,
		created_at,updated_at
		FROM devices`+where+` ORDER BY created_at DESC LIMIT $`+fmt.Sprint(len(args)-1)+` OFFSET $`+fmt.Sprint(len(args)), args...)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()

	list := make([]model.Device, 0)
	for rows.Next() {
		var d model.Device
		if err := rows.Scan(&d.ID, &d.SN, &d.Name, &d.OriginalName, &d.Remark, &d.NameEdited, &d.GroupID, &d.Status, &d.Online, &d.APIOnline, &d.MQTTOnline, &d.LastOnlineAt,
			&d.IP, &d.PublicIP, &d.WifiInfo, &d.TotalStorage, &d.AvailableStorage, &d.CacheSize, &d.AndroidVersion,
			&d.AppVersion, &d.AppVersionCode, &d.ScreenWidth, &d.ScreenHeight, &d.ScreenDensity, &d.Manufacturer, &d.Brand,
			&d.NetworkType, &d.CpuModel, &d.CpuCores, &d.TotalRAM, &d.CreatedAt, &d.UpdatedAt); err != nil {
			return nil, 0, err
		}
		list = append(list, d)
	}
	return list, total, rows.Err()
}

func (s *Store) UpdateDeviceStatus(ctx context.Context, id int64, status int) error {
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET status=$1, updated_at=now() WHERE id=$2`, status, id)
	return err
}

func (s *Store) UpdateDevice(ctx context.Context, id int64, name, remark string, groupID *int64) error {
	_, err := s.DB.Pool.Exec(ctx, `UPDATE devices SET name=$1, remark=$2, group_id=$3, name_edited=true, updated_at=now() WHERE id=$4`,
		name, remark, groupID, id)
	return err
}

func (s *Store) DeleteDevice(ctx context.Context, id int64) error {
	_, err := s.DB.Pool.Exec(ctx, `DELETE FROM devices WHERE id=$1`, id)
	return err
}

// ---- groups ----

func (s *Store) ListGroups(ctx context.Context) ([]model.Group, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,name,created_at,updated_at FROM groups ORDER BY id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := make([]model.Group, 0)
	for rows.Next() {
		var g model.Group
		if err := rows.Scan(&g.ID, &g.Name, &g.CreatedAt, &g.UpdatedAt); err != nil {
			return nil, err
		}
		list = append(list, g)
	}
	return list, rows.Err()
}

func (s *Store) CreateGroup(ctx context.Context, name string) (int64, error) {
	var id int64
	err := s.DB.Pool.QueryRow(ctx, `INSERT INTO groups(name) VALUES ($1) RETURNING id`, name).Scan(&id)
	return id, err
}

func (s *Store) DeleteGroup(ctx context.Context, id int64) error {
	_, err := s.DB.Pool.Exec(ctx, `DELETE FROM groups WHERE id=$1`, id)
	return err
}

// ---- assets ----

func (s *Store) InsertAsset(ctx context.Context, a *model.Asset) (int64, error) {
	var id int64
	err := s.DB.Pool.QueryRow(ctx, `INSERT INTO assets
		(name,remark,type,asset_hash,file_ext,file_size,duration_ms,url,mime,created_at,updated_at)
		VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,now(),now()) RETURNING id`,
		a.Name, a.Remark, a.Type, a.AssetHash, a.FileExt, a.FileSize, a.DurationMs, a.URL, a.Mime).Scan(&id)
	return id, err
}

func (s *Store) GetAssetByHash(ctx context.Context, hash string) (*model.Asset, error) {
	var a model.Asset
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,name,remark,type,asset_hash,file_ext,file_size,duration_ms,url,mime,created_at,updated_at
		FROM assets WHERE asset_hash=$1 LIMIT 1`, hash).Scan(&a.ID, &a.Name, &a.Remark, &a.Type, &a.AssetHash, &a.FileExt,
		&a.FileSize, &a.DurationMs, &a.URL, &a.Mime, &a.CreatedAt, &a.UpdatedAt)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	return &a, err
}

func (s *Store) GetAsset(ctx context.Context, id int64) (*model.Asset, error) {
	var a model.Asset
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,name,remark,type,asset_hash,file_ext,file_size,duration_ms,url,mime,created_at,updated_at
		FROM assets WHERE id=$1`, id).Scan(&a.ID, &a.Name, &a.Remark, &a.Type, &a.AssetHash, &a.FileExt, &a.FileSize,
		&a.DurationMs, &a.URL, &a.Mime, &a.CreatedAt, &a.UpdatedAt)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	return &a, err
}

func (s *Store) ListAssets(ctx context.Context, offset, limit int) ([]model.Asset, int, error) {
	return s.ListAssetsFiltered(ctx, "", 0, offset, limit)
}

// ListAssetsFiltered 按名称关键词 + 类型筛选素材。
func (s *Store) ListAssetsFiltered(ctx context.Context, keyword string, assetType int, offset, limit int) ([]model.Asset, int, error) {
	where := " WHERE 1=1"
	args := []any{}
	if keyword != "" {
		predicate, searchArgs := assetSearchPredicate(keyword)
		where += predicate
		args = append(args, searchArgs...)
	}
	i := len(args) + 1
	if assetType > 0 {
		where += fmt.Sprintf(" AND type=$%d", i)
		args = append(args, assetType)
		i++
	}
	var total int
	if err := s.DB.Pool.QueryRow(ctx, `SELECT count(*) FROM assets`+where, args...).Scan(&total); err != nil {
		return nil, 0, err
	}
	args = append(args, limit, offset)
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,name,remark,type,asset_hash,file_ext,file_size,duration_ms,url,mime,created_at,updated_at
		FROM assets`+where+fmt.Sprintf(" ORDER BY created_at DESC LIMIT $%d OFFSET $%d", i, i+1), args...)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	list := make([]model.Asset, 0)
	for rows.Next() {
		var a model.Asset
		if err := rows.Scan(&a.ID, &a.Name, &a.Remark, &a.Type, &a.AssetHash, &a.FileExt, &a.FileSize, &a.DurationMs,
			&a.URL, &a.Mime, &a.CreatedAt, &a.UpdatedAt); err != nil {
			return nil, 0, err
		}
		list = append(list, a)
	}
	return list, total, rows.Err()
}

func (s *Store) DeleteAsset(ctx context.Context, id int64) error {
	_, err := s.DB.Pool.Exec(ctx, `DELETE FROM assets WHERE id=$1`, id)
	return err
}

// UpdateAsset 更新素材名称、备注与 URL（网页素材 url 变了重算 hash；路径仍用 asset_hash）。
func (s *Store) UpdateAsset(ctx context.Context, id int64, name, remark, url string) error {
	if url != "" {
		// 网页素材：URL 变更时重算 asset_hash。
		sum := sha256.Sum256([]byte(url))
		newHash := hex.EncodeToString(sum[:])
		_, err := s.DB.Pool.Exec(ctx, `UPDATE assets SET name=$1, remark=$2, url=$3, asset_hash=$4, updated_at=now() WHERE id=$5`,
			name, remark, url, newHash, id)
		return err
	}
	_, err := s.DB.Pool.Exec(ctx, `UPDATE assets SET name=$1, remark=$2, updated_at=now() WHERE id=$3`, name, remark, id)
	return err
}

// DeleteAssets 批量删除素材。
func (s *Store) DeleteAssets(ctx context.Context, ids []int64) (int64, error) {
	if len(ids) == 0 {
		return 0, nil
	}
	// 构造 IN 子句。
	args := make([]any, 0, len(ids))
	placeholders := make([]string, 0, len(ids))
	for i, id := range ids {
		args = append(args, id)
		placeholders = append(placeholders, fmt.Sprintf("$%d", i+1))
	}
	tag, err := s.DB.Pool.Exec(ctx, `DELETE FROM assets WHERE id IN (`+strings.Join(placeholders, ",")+`)`, args...)
	if err != nil {
		return 0, err
	}
	return tag.RowsAffected(), nil
}

// CountAssetRefs 统计某 asset_hash 被启用策略引用的次数（用于删除风险提示）。
func (s *Store) CountAssetRefs(ctx context.Context, hash string) (int, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT ps.items_json FROM plan_slots ps
		JOIN plans p ON p.id = ps.plan_id WHERE p.enabled=true`)
	if err != nil {
		return 0, err
	}
	defer rows.Close()
	count := 0
	for rows.Next() {
		var raw []byte
		if err := rows.Scan(&raw); err != nil {
			return 0, err
		}
		var items []model.PlanItem
		if json.Unmarshal(raw, &items) == nil {
			for _, it := range items {
				if it.AssetHash == hash {
					count++
				}
			}
		}
	}
	return count, rows.Err()
}

// RemoveAssetFromAllSlots 从所有 plan_slots 移除指定 asset_hash 的 item，返回受影响的 plan id 列表。
func (s *Store) RemoveAssetFromAllSlots(ctx context.Context, hash string) ([]int64, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT id, plan_id, items_json FROM plan_slots`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	type slotRow struct {
		id        int64
		planID    int64
		itemsJSON []byte
	}
	var affected []slotRow
	for rows.Next() {
		var r slotRow
		if err := rows.Scan(&r.id, &r.planID, &r.itemsJSON); err != nil {
			return nil, err
		}
		affected = append(affected, r)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}

	var planIDs []int64
	seen := make(map[int64]bool)
	for _, r := range affected {
		var items []model.PlanItem
		if json.Unmarshal(r.itemsJSON, &items) != nil {
			continue
		}
		var newItems []model.PlanItem
		removed := false
		for _, it := range items {
			if it.AssetHash == hash {
				removed = true
				continue
			}
			newItems = append(newItems, it)
		}
		if !removed {
			continue
		}
		newJSON, _ := json.Marshal(newItems)
		if _, err := s.DB.Pool.Exec(ctx, `UPDATE plan_slots SET items_json=$1, updated_at=now() WHERE id=$2`, newJSON, r.id); err != nil {
			return nil, err
		}
		if !seen[r.planID] {
			seen[r.planID] = true
			planIDs = append(planIDs, r.planID)
		}
	}
	return planIDs, nil
}

// RecalcPlanHash 重算某 plan 的 plan_hash（级联删除后调用）。
func (s *Store) RecalcPlanHash(ctx context.Context, planID int64, newHash string) error {
	_, err := s.DB.Pool.Exec(ctx, `UPDATE plans SET plan_hash=$1, updated_at=now() WHERE id=$2`, newHash, planID)
	return err
}

// GetAssetRefPlans 返回引用某 asset_hash 的策略名称列表（用于删除前提示）。
func (s *Store) GetAssetRefPlans(ctx context.Context, hash string) ([]string, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT DISTINCT p.name FROM plan_slots ps
		JOIN plans p ON p.id = ps.plan_id
		WHERE ps.items_json::text LIKE '%' || $1 || '%'`, hash)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var names []string
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			return nil, err
		}
		names = append(names, name)
	}
	return names, rows.Err()
}

// ---- plans ----

func (s *Store) ListPlans(ctx context.Context, keyword string) ([]model.Plan, error) {
	where, args := planSearchWhere(keyword)
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,name,scope_type,group_id,device_id,plan_hash,default_scale_config,default_transition,enabled,created_at,updated_at
		FROM plans`+where+` ORDER BY id DESC`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return s.scanPlans(ctx, rows)
}

func (s *Store) GetPlan(ctx context.Context, id int64) (*model.Plan, error) {
	row := s.DB.Pool.QueryRow(ctx, `SELECT id,name,scope_type,group_id,device_id,plan_hash,default_scale_config,default_transition,enabled,created_at,updated_at
		FROM plans WHERE id=$1`, id)
	return s.scanPlan(ctx, row)
}

// GetPlanNameByHash 按 plan_hash 查策略名称。
func (s *Store) GetPlanNameByHash(ctx context.Context, hash string) (string, error) {
	var name string
	err := s.DB.Pool.QueryRow(ctx, `SELECT name FROM plans WHERE plan_hash=$1 LIMIT 1`, hash).Scan(&name)
	if err == pgx.ErrNoRows {
		return "", nil
	}
	return name, err
}

func (s *Store) CreatePlan(ctx context.Context, p *model.Plan) (int64, error) {
	tx, err := s.DB.Pool.Begin(ctx)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback(ctx)

	var id int64
	err = tx.QueryRow(ctx, `INSERT INTO plans
		(name,scope_type,group_id,device_id,plan_hash,default_scale_config,default_transition,enabled,created_at,updated_at)
		VALUES ($1,$2,$3,$4,$5,$6,$7,$8,now(),now()) RETURNING id`,
		p.Name, p.ScopeType, p.GroupID, p.DeviceID, p.PlanHash, p.DefaultScaleConfig, p.DefaultTransition, p.Enabled).Scan(&id)
	if err != nil {
		return 0, err
	}
	if err := s.insertSlots(ctx, tx, id, p.Slots); err != nil {
		return 0, err
	}
	if err := tx.Commit(ctx); err != nil {
		return 0, err
	}
	return id, nil
}

func (s *Store) UpdatePlan(ctx context.Context, p *model.Plan) error {
	tx, err := s.DB.Pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)

	_, err = tx.Exec(ctx, `UPDATE plans SET name=$1,scope_type=$2,group_id=$3,device_id=$4,
		plan_hash=$5,default_scale_config=$6,default_transition=$7,enabled=$8,updated_at=now() WHERE id=$9`,
		p.Name, p.ScopeType, p.GroupID, p.DeviceID, p.PlanHash, p.DefaultScaleConfig, p.DefaultTransition, p.Enabled, p.ID)
	if err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM plan_slots WHERE plan_id=$1`, p.ID); err != nil {
		return err
	}
	if err := s.insertSlots(ctx, tx, p.ID, p.Slots); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (s *Store) DeletePlan(ctx context.Context, id int64) error {
	_, err := s.DB.Pool.Exec(ctx, `DELETE FROM plans WHERE id=$1`, id)
	return err
}

// insertSlots 在事务内插入 slot 列表。
func (s *Store) insertSlots(ctx context.Context, tx pgx.Tx, planID int64, slots []model.PlanSlot) error {
	for _, sl := range slots {
		weekdays, _ := json.Marshal(sl.Weekdays)
		items, _ := json.Marshal(sl.Items)
		if _, err := tx.Exec(ctx, `INSERT INTO plan_slots
			(plan_id,date_type,weekdays,date,start_time,end_time,items_json,preload,enabled,created_at,updated_at)
			VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,now(),now())`,
			planID, sl.DateType, weekdays, sl.Date, sl.StartTime, sl.EndTime, items, sl.Preload, sl.Enabled); err != nil {
			return err
		}
	}
	return nil
}

// ResolvePlansForDevice 返回设备生效的三层全部策略（单设备 + 分组 + 全局），各含 Slots。
func (s *Store) ResolvePlansForDevice(ctx context.Context, deviceID int64, groupID *int64) ([]model.Plan, error) {
	var plans []model.Plan
	// 单设备
	if p, err := s.resolvePlan(ctx, `WHERE enabled=true AND scope_type=2 AND device_id=$1`, deviceID); err != nil {
		return nil, err
	} else if p != nil {
		plans = append(plans, *p)
	}
	// 分组
	if groupID != nil {
		if p, err := s.resolvePlan(ctx, `WHERE enabled=true AND scope_type=1 AND group_id=$1`, *groupID); err != nil {
			return nil, err
		} else if p != nil {
			plans = append(plans, *p)
		}
	}
	// 全局
	if p, err := s.resolvePlan(ctx, `WHERE enabled=true AND scope_type=0`); err != nil {
		return nil, err
	} else if p != nil {
		plans = append(plans, *p)
	}
	return plans, nil
}

func (s *Store) resolvePlan(ctx context.Context, where string, args ...any) (*model.Plan, error) {
	row := s.DB.Pool.QueryRow(ctx, `SELECT id,name,scope_type,group_id,device_id,plan_hash,default_scale_config,default_transition,enabled,created_at,updated_at
		FROM plans `+where+` ORDER BY updated_at DESC LIMIT 1`, args...)
	p, err := s.scanPlan(ctx, row)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	return p, err
}

// scanPlan 扫描单个 plan 并加载其 slots。
func (s *Store) scanPlan(ctx context.Context, row pgx.Row) (*model.Plan, error) {
	var p model.Plan
	err := row.Scan(&p.ID, &p.Name, &p.ScopeType, &p.GroupID, &p.DeviceID, &p.PlanHash,
		&p.DefaultScaleConfig, &p.DefaultTransition, &p.Enabled, &p.CreatedAt, &p.UpdatedAt)
	if err != nil {
		return nil, err
	}
	slots, err := s.slotsForPlan(ctx, p.ID)
	if err != nil {
		return nil, err
	}
	p.Slots = slots
	return &p, nil
}

// scanPlans 扫描 plan 列表并加载每个的 slots。
func (s *Store) scanPlans(ctx context.Context, rows pgx.Rows) ([]model.Plan, error) {
	list := make([]model.Plan, 0)
	for rows.Next() {
		var p model.Plan
		if err := rows.Scan(&p.ID, &p.Name, &p.ScopeType, &p.GroupID, &p.DeviceID, &p.PlanHash,
			&p.DefaultScaleConfig, &p.DefaultTransition, &p.Enabled, &p.CreatedAt, &p.UpdatedAt); err != nil {
			return nil, err
		}
		slots, err := s.slotsForPlan(ctx, p.ID)
		if err != nil {
			return nil, err
		}
		p.Slots = slots
		list = append(list, p)
	}
	return list, rows.Err()
}

// slotsForPlan 加载某 plan 的全部 slots。
func (s *Store) slotsForPlan(ctx context.Context, planID int64) ([]model.PlanSlot, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,plan_id,date_type,weekdays,date,start_time,end_time,items_json,preload,enabled,created_at,updated_at
		FROM plan_slots WHERE plan_id=$1 ORDER BY id`, planID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var slots []model.PlanSlot
	for rows.Next() {
		var sl model.PlanSlot
		var weekdaysJSON, itemsJSON []byte
		if err := rows.Scan(&sl.ID, &sl.PlanID, &sl.DateType, &weekdaysJSON, &sl.Date, &sl.StartTime, &sl.EndTime,
			&itemsJSON, &sl.Preload, &sl.Enabled, &sl.CreatedAt, &sl.UpdatedAt); err != nil {
			return nil, err
		}
		if err := json.Unmarshal(weekdaysJSON, &sl.Weekdays); err != nil {
			return nil, err
		}
		if err := json.Unmarshal(itemsJSON, &sl.Items); err != nil {
			return nil, err
		}
		slots = append(slots, sl)
	}
	return slots, rows.Err()
}

// ---- versions ----

func (s *Store) InsertVersion(ctx context.Context, v *model.Version) (int64, error) {
	var id int64
	err := s.DB.Pool.QueryRow(ctx, `INSERT INTO versions
		(version_code,version_name,file_path,file_size,file_hash,changelog,published,created_at)
		VALUES ($1,$2,$3,$4,$5,$6,$7,now()) RETURNING id`,
		v.VersionCode, v.VersionName, v.FilePath, v.FileSize, v.FileHash, v.Changelog, v.Published).Scan(&id)
	return id, err
}

func (s *Store) ListVersions(ctx context.Context) ([]model.Version, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,version_code,version_name,file_path,file_size,file_hash,changelog,published,created_at
		FROM versions WHERE deleted=false ORDER BY version_code DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := make([]model.Version, 0)
	for rows.Next() {
		var v model.Version
		if err := rows.Scan(&v.ID, &v.VersionCode, &v.VersionName, &v.FilePath, &v.FileSize, &v.FileHash,
			&v.Changelog, &v.Published, &v.CreatedAt); err != nil {
			return nil, err
		}
		list = append(list, v)
	}
	return list, rows.Err()
}

func (s *Store) LatestPublishedVersion(ctx context.Context) (*model.Version, error) {
	var v model.Version
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,version_code,version_name,file_path,file_size,file_hash,changelog,published,created_at
		FROM versions WHERE published=true AND deleted=false ORDER BY version_code DESC LIMIT 1`).
		Scan(&v.ID, &v.VersionCode, &v.VersionName, &v.FilePath, &v.FileSize, &v.FileHash, &v.Changelog, &v.Published, &v.CreatedAt)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	return &v, err
}

// SetVersionPublished 发布/取消发布版本。
// 发布时使用事务先取消其他版本的发布状态，确保同时只有一个已发布版本。
// DeleteVersion 软删除版本：记录删除时间与操作，立即取消发布。
func (s *Store) DeleteVersion(ctx context.Context, id int64) error {
	_, err := s.DB.Pool.Exec(ctx, `UPDATE versions SET deleted=true, deleted_at=now(), published=false WHERE id=$1 AND deleted=false`, id)
	return err
}

func (s *Store) SetVersionPublished(ctx context.Context, id int64, published bool) error {
	if !published {
		_, err := s.DB.Pool.Exec(ctx, `UPDATE versions SET published=false WHERE id=$1`, id)
		return err
	}
	tx, err := s.DB.Pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	if _, err := tx.Exec(ctx, `UPDATE versions SET published=false WHERE published=true`); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `UPDATE versions SET published=true WHERE id=$1`, id); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// ---- settings ----

func (s *Store) GetSetting(ctx context.Context, key string) (json.RawMessage, error) {
	var raw json.RawMessage
	err := s.DB.Pool.QueryRow(ctx, `SELECT value FROM settings WHERE key=$1`, key).Scan(&raw)
	if err == pgx.ErrNoRows {
		return nil, nil
	}
	return raw, err
}

func (s *Store) SetSetting(ctx context.Context, key string, value any) error {
	raw, err := json.Marshal(value)
	if err != nil {
		return err
	}
	_, err = s.DB.Pool.Exec(ctx, `INSERT INTO settings(key,value,updated_at) VALUES ($1,$2,now())
		ON CONFLICT (key) DO UPDATE SET value=EXCLUDED.value, updated_at=now()`, key, raw)
	return err
}

// ---- business_logs ----

func (s *Store) ListLogs(ctx context.Context, sn, eventType string, success *bool, from, to *time.Time, offset, limit int) ([]model.BusinessLog, int, error) {
	where := " WHERE 1=1"
	args := []any{}
	i := 1
	if sn != "" {
		where += fmt.Sprintf(" AND sn=$%d", i)
		args = append(args, sn)
		i++
	}
	if eventType != "" {
		where += fmt.Sprintf(" AND event_type=$%d", i)
		args = append(args, eventType)
		i++
	}
	if success != nil {
		where += fmt.Sprintf(" AND success=$%d", i)
		args = append(args, *success)
		i++
	}
	if from != nil {
		where += fmt.Sprintf(" AND created_at >= $%d", i)
		args = append(args, *from)
		i++
	}
	if to != nil {
		where += fmt.Sprintf(" AND created_at <= $%d", i)
		args = append(args, *to)
		i++
	}
	var total int
	if err := s.DB.Pool.QueryRow(ctx, `SELECT count(*) FROM business_logs`+where, args...).Scan(&total); err != nil {
		return nil, 0, err
	}
	args = append(args, limit, offset)
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,created_at,trace_id,sn,operator,event_type,content,extra,success
		FROM business_logs`+where+fmt.Sprintf(" ORDER BY created_at DESC LIMIT $%d OFFSET $%d", i, i+1), args...)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	list := make([]model.BusinessLog, 0)
	for rows.Next() {
		var l model.BusinessLog
		var extra []byte
		if err := rows.Scan(&l.ID, &l.CreatedAt, &l.TraceID, &l.SN, &l.Operator, &l.EventType, &l.Content, &extra, &l.Success); err != nil {
			return nil, 0, err
		}
		if json.Unmarshal(extra, &l.Extra) != nil || l.Extra == nil {
			l.Extra = map[string]any{}
		}
		list = append(list, l)
	}
	return list, total, rows.Err()
}

// ListAllLogs 导出用：按条件全量返回（不带分页）。
func (s *Store) ListAllLogs(ctx context.Context, sn, eventType string, from, to *time.Time) ([]model.BusinessLog, error) {
	list, _, err := s.ListLogs(ctx, sn, eventType, nil, from, to, 0, 100000)
	return list, err
}

// ---- device caches（设备本地缓存清单） ----

// ReportDeviceCaches 覆盖式上报设备缓存清单：
// present 为当前已缓存的 asset_hash；cleared 为本次被清理的 asset_hash。
// 已缓存状态写入/更新，未出现在 present 里的旧记录标记为已清理。
func (s *Store) ReportDeviceCaches(ctx context.Context, deviceID int64, present []string, cleared []string, downloading map[string]int, sizes map[string]int64) error {
	tx, err := s.DB.Pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)

	// 1. 本次上报的已缓存素材：upsert 为 state=0，文件大小由终端直接上报。
	// file_size 用 COALESCE 保护：清理缓存等场景终端只报清单不报大小，不能把已有大小清零。
	for _, h := range present {
		if h == "" {
			continue
		}
		if _, err := tx.Exec(ctx, `INSERT INTO device_caches
			(device_id, asset_hash, file_size, state, progress, last_seen_at, created_at, updated_at)
			VALUES ($1, $2, $3, 0, 100, now(), now(), now())
			ON CONFLICT (device_id, asset_hash) DO UPDATE
			SET state=0, progress=100, file_size=COALESCE(NULLIF($3,0), device_caches.file_size), last_seen_at=now(), updated_at=now()`,
			deviceID, h, sizes[h]); err != nil {
			return err
		}
	}
	// 1.1 正在下载中的素材：state=1 + 进度百分比。
	for h, pct := range downloading {
		if h == "" {
			continue
		}
		if pct < 0 {
			pct = 0
		}
		if pct > 99 {
			pct = 99
		}
		if _, err := tx.Exec(ctx, `INSERT INTO device_caches
			(device_id, asset_hash, file_size, state, progress, last_seen_at, created_at, updated_at)
			VALUES ($1, $2, $3, 1, $4, now(), now(), now())
			ON CONFLICT (device_id, asset_hash) DO UPDATE
			SET state=1, progress=$4, file_size=COALESCE(NULLIF($3,0), device_caches.file_size), last_seen_at=now(), updated_at=now()`,
			deviceID, h, sizes[h], pct); err != nil {
			return err
		}
	}
	// 2. 本次被清理的素材：标记 state=2。
	for _, h := range cleared {
		if h == "" {
			continue
		}
		if _, err := tx.Exec(ctx, `UPDATE device_caches SET state=2, updated_at=now()
			WHERE device_id=$1 AND asset_hash=$2`, deviceID, h); err != nil {
			return err
		}
	}
	// 3. present 之外的记录：标记为已清理（设备不再持有该素材）。
	// 即使 present 为空也要执行：重装 / 清空缓存后首次上报 cached=[]，必须把旧记录全部置为已清理。
	// 用 text[] 显式转换，避免参数类型推断失败；nil 切片传 NULL，用 COALESCE 化成空数组。
	if present == nil {
		present = []string{}
	}
	if _, err := tx.Exec(ctx, `UPDATE device_caches SET state=2, updated_at=now()
		WHERE device_id=$1 AND state=0 AND asset_hash <> ALL($2::text[])`,
		deviceID, present); err != nil {
		return err
	}
	// 3.1 下载中断的残留：state=1 但本次既不在 downloading 也不在 present 里。
	// 终端失败时会 clearProgress 但不会单独上报，需要在这里兜底复位，否则后台永远显示「缓存中 45%」。
	downHashes := make([]string, 0, len(downloading))
	for h := range downloading {
		if h != "" {
			downHashes = append(downHashes, h)
		}
	}
	if _, err := tx.Exec(ctx, `UPDATE device_caches SET state=2, progress=0, updated_at=now()
		WHERE device_id=$1 AND state=1 AND asset_hash <> ALL($2::text[])`,
		deviceID, downHashes); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// ListDeviceCaches 查询某设备的缓存清单（含素材名称），state=0 为已缓存。
func (s *Store) ListDeviceCaches(ctx context.Context, deviceID int64) ([]model.DeviceCache, error) {
	rows, err := s.DB.Pool.Query(ctx, `SELECT dc.asset_hash, dc.file_size, dc.state, dc.last_seen_at, dc.progress,
		COALESCE(a.name,''), COALESCE(a.remark,''), COALESCE(a.type,0)
		FROM device_caches dc
		LEFT JOIN assets a ON a.asset_hash = dc.asset_hash
		WHERE dc.device_id=$1 ORDER BY dc.state, dc.last_seen_at DESC`, deviceID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := make([]model.DeviceCache, 0)
	for rows.Next() {
		var c model.DeviceCache
		if err := rows.Scan(&c.AssetHash, &c.FileSize, &c.State, &c.LastSeenAt, &c.Progress,
			&c.AssetName, &c.AssetRemark, &c.AssetType); err != nil {
			return nil, err
		}
		list = append(list, c)
	}
	return list, rows.Err()
}

// CacheStatsByDevice 统计某设备的缓存数量与占用（仅 state=0）。
func (s *Store) CacheStatsByDevice(ctx context.Context, deviceID int64) (count int, size int64, err error) {
	err = s.DB.Pool.QueryRow(ctx, `SELECT count(*), COALESCE(sum(file_size),0) FROM device_caches
		WHERE device_id=$1 AND state=0`, deviceID).Scan(&count, &size)
	return
}

// ListManagedDevicesByScope 按策略生效范围直接查已管理设备（SQL 过滤，避免全表扫描）。
func (s *Store) ListManagedDevicesByScope(ctx context.Context, scopeType int, groupID, deviceID *int64) ([]model.Device, error) {
	where := ` WHERE status=$1`
	args := []any{model.DeviceManaged}
	switch scopeType {
	case model.ScopeGroup:
		if groupID == nil {
			return []model.Device{}, nil
		}
		where += ` AND group_id=$2`
		args = append(args, *groupID)
	case model.ScopeDevice:
		if deviceID == nil {
			return []model.Device{}, nil
		}
		where += ` AND id=$2`
		args = append(args, *deviceID)
	}
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,sn,name,original_name,remark,name_edited,group_id,status,`+onlineSelectCols(s.settingHeartbeatSeconds(ctx))+`,last_online_at,
		ip,public_ip,wifi_info,total_storage,available_storage,cache_size,android_version,app_version,app_version_code,
		screen_width,screen_height,screen_density,manufacturer,brand,network_type,cpu_model,cpu_cores,total_ram,
		created_at,updated_at FROM devices`+where+` ORDER BY id`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := make([]model.Device, 0)
	for rows.Next() {
		var d model.Device
		if err := rows.Scan(&d.ID, &d.SN, &d.Name, &d.OriginalName, &d.Remark, &d.NameEdited, &d.GroupID, &d.Status, &d.Online, &d.APIOnline, &d.MQTTOnline, &d.LastOnlineAt,
			&d.IP, &d.PublicIP, &d.WifiInfo, &d.TotalStorage, &d.AvailableStorage, &d.CacheSize, &d.AndroidVersion,
			&d.AppVersion, &d.AppVersionCode, &d.ScreenWidth, &d.ScreenHeight, &d.ScreenDensity, &d.Manufacturer, &d.Brand,
			&d.NetworkType, &d.CpuModel, &d.CpuCores, &d.TotalRAM, &d.CreatedAt, &d.UpdatedAt); err != nil {
			return nil, err
		}
		list = append(list, d)
	}
	return list, rows.Err()
}

// InsertDeviceLogUpload 记录一次设备运行日志上传。
func (s *Store) InsertDeviceLogUpload(ctx context.Context, u *model.DeviceLogUpload) error {
	return s.DB.Pool.QueryRow(ctx, `INSERT INTO device_log_uploads
		(device_id,sn,file_path,file_name,file_size,sha256,app_version,mime)
		VALUES ($1,$2,$3,$4,$5,$6,$7,$8) RETURNING id,created_at`,
		u.DeviceID, u.SN, u.FilePath, u.FileName, u.FileSize, u.SHA256, u.AppVersion, u.Mime).
		Scan(&u.ID, &u.CreatedAt)
}

// GetDeviceLogUpload 查询单条日志上传记录。
func (s *Store) GetDeviceLogUpload(ctx context.Context, id int64) (*model.DeviceLogUpload, error) {
	var u model.DeviceLogUpload
	err := s.DB.Pool.QueryRow(ctx, `SELECT id,device_id,sn,created_at,file_path,file_name,file_size,sha256,app_version,mime
		FROM device_log_uploads WHERE id=$1`, id).
		Scan(&u.ID, &u.DeviceID, &u.SN, &u.CreatedAt, &u.FilePath, &u.FileName, &u.FileSize, &u.SHA256, &u.AppVersion, &u.Mime)
	if err != nil {
		return nil, err
	}
	return &u, nil
}

// ListDeviceLogUploads 分页查询某设备的日志上传历史。
func (s *Store) ListDeviceLogUploads(ctx context.Context, deviceID int64, offset, limit int) ([]model.DeviceLogUpload, int, error) {
	var total int
	if err := s.DB.Pool.QueryRow(ctx, `SELECT count(*) FROM device_log_uploads WHERE device_id=$1`, deviceID).Scan(&total); err != nil {
		return nil, 0, err
	}
	rows, err := s.DB.Pool.Query(ctx, `SELECT id,device_id,sn,created_at,file_path,file_name,file_size,sha256,app_version,mime
		FROM device_log_uploads WHERE device_id=$1 ORDER BY created_at DESC,id DESC LIMIT $2 OFFSET $3`,
		deviceID, limit, offset)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	list := make([]model.DeviceLogUpload, 0)
	for rows.Next() {
		var u model.DeviceLogUpload
		if err := rows.Scan(&u.ID, &u.DeviceID, &u.SN, &u.CreatedAt, &u.FilePath, &u.FileName, &u.FileSize, &u.SHA256, &u.AppVersion, &u.Mime); err != nil {
			return nil, 0, err
		}
		list = append(list, u)
	}
	return list, total, rows.Err()
}
