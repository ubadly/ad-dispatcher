package service

import (
	"context"
	"fmt"
	"strconv"

	"ad-dispatcher/backend/internal/model"
)

// ValidatePlanNoConflict 校验待保存的 plan 与设备现有三层策略之间无时间冲突。
// 返回去重后的冲突列表（为空表示通过）。plan 传入时已含 Slots。
func (a *App) ValidatePlanNoConflict(ctx context.Context, plan *model.Plan) ([]Conflict, error) {
	// 收集受该 plan 影响的设备。
	devices, err := a.affectedDevices(ctx, plan)
	if err != nil {
		return nil, err
	}

	var all []Conflict
	for _, dev := range devices {
		conflicts, err := a.conflictsForDevice(ctx, plan, dev)
		if err != nil {
			return nil, err
		}
		all = append(all, conflicts...)
	}
	return dedupConflicts(all), nil
}

// dedupConflicts 按冲突对（两个 slot 的标识）去重，避免多个受影响设备产生相同冲突。
func dedupConflicts(conflicts []Conflict) []Conflict {
	seen := make(map[string]bool)
	var out []Conflict
	for _, c := range conflicts {
		k1 := conflictKey(c.A, c.B)
		k2 := conflictKey(c.B, c.A)
		if seen[k1] || seen[k2] {
			continue
		}
		seen[k1] = true
		seen[k2] = true
		out = append(out, c)
	}
	return out
}

func conflictKey(a, b SlotRef) string {
	return a.PlanID + "|" + strconv.Itoa(a.DateType) + "|" + a.Date + "|" + intsKey(a.Weekdays) + "|" + a.StartTime + "|" + a.EndTime +
		"||" + b.PlanID + "|" + strconv.Itoa(b.DateType) + "|" + b.Date + "|" + intsKey(b.Weekdays) + "|" + b.StartTime + "|" + b.EndTime
}

func intsKey(xs []int) string {
	s := ""
	for _, x := range xs {
		s += strconv.Itoa(x) + ","
	}
	return s
}

// affectedDevices 返回 plan scope 覆盖的设备。
func (a *App) affectedDevices(ctx context.Context, plan *model.Plan) ([]model.Device, error) {
	devs, _, err := a.Store.ListDevices(ctx, nil, "", 0, 100000)
	if err != nil {
		return nil, err
	}
	var out []model.Device
	for _, d := range devs {
		if d.Status != model.DeviceManaged {
			continue
		}
		switch plan.ScopeType {
		case model.ScopeGlobal:
			out = append(out, d)
		case model.ScopeGroup:
			if plan.GroupID != nil && d.GroupID != nil && *d.GroupID == *plan.GroupID {
				out = append(out, d)
			}
		case model.ScopeDevice:
			if plan.DeviceID != nil && d.ID == *plan.DeviceID {
				out = append(out, d)
			}
		}
	}
	return out, nil
}

// conflictsForDevice 对单个设备做三层叠加冲突校验。
func (a *App) conflictsForDevice(ctx context.Context, plan *model.Plan, dev model.Device) ([]Conflict, error) {
	// 收集该设备所有生效 slot（三层全部）。
	var refs []SlotRef

	// 待保存的 plan 的 slots。
	refs = append(refs, planSlotRefs(plan)...)

	// 现有三层策略的 slots（排除当前编辑中的 plan，避免自己与自己冲突）。
	existing, err := a.Store.ResolvePlansForDevice(ctx, dev.ID, dev.GroupID)
	if err != nil {
		return nil, err
	}
	for _, p := range existing {
		if p.ID == plan.ID {
			continue // 更新时排除自身
		}
		refs = append(refs, planSlotRefs(&p)...)
	}

	return FindConflicts(refs), nil
}

// planSlotRefs 将 plan 的 enabled slots 转为 SlotRef 列表。
func planSlotRefs(plan *model.Plan) []SlotRef {
	var refs []SlotRef
	for _, sl := range plan.Slots {
		if !sl.Enabled {
			continue
		}
		refs = append(refs, SlotRef{
			PlanID:    strconv.FormatInt(plan.ID, 10),
			PlanName:  plan.Name,
			ScopeType: plan.ScopeType,
			DateType:  sl.DateType,
			Weekdays:  sl.Weekdays,
			Date:      sl.Date,
			StartTime: sl.StartTime,
			EndTime:   sl.EndTime,
		})
	}
	return refs
}

// ConflictsSummary 冲突详情的人类可读摘要（用于日志/提示）。
func ConflictsSummary(conflicts []Conflict) string {
	if len(conflicts) == 0 {
		return ""
	}
	s := ""
	for i, c := range conflicts {
		if i > 0 {
			s += "; "
		}
		s += fmt.Sprintf("%s(%s %s-%s) 与 %s(%s %s-%s) 冲突",
			c.A.PlanName, dateDesc(c.A), c.A.StartTime, c.A.EndTime,
			c.B.PlanName, dateDesc(c.B), c.B.StartTime, c.B.EndTime)
	}
	return s
}

func dateDesc(r SlotRef) string {
	if r.DateType == 1 {
		return r.Date
	}
	return fmt.Sprintf("每周%v", r.Weekdays)
}

// DeleteAssetCascade 删除素材并级联清理策略引用，重算受影响 plan 的 hash。
// 返回被引用的次数和受影响的 plan 数。
func (a *App) DeleteAssetCascade(ctx context.Context, assetID int64) (refs int, affectedPlans int, err error) {
	asset, err := a.Store.GetAsset(ctx, assetID)
	if err != nil || asset == nil {
		return 0, 0, fmt.Errorf("素材不存在")
	}
	refs, _ = a.Store.CountAssetRefs(ctx, asset.AssetHash)
	// 级联移除引用并拿到受影响 plan。
	planIDs, err := a.Store.RemoveAssetFromAllSlots(ctx, asset.AssetHash)
	if err != nil {
		return 0, 0, err
	}
	// 重算受影响 plan 的 hash。
	for _, pid := range planIDs {
		p, err := a.Store.GetPlan(ctx, pid)
		if err != nil || p == nil {
			continue
		}
		newHash := PlanHash(p)
		if err := a.Store.RecalcPlanHash(ctx, pid, newHash); err != nil {
			return refs, len(planIDs), err
		}
	}
	// 删除素材记录（文件保留或删除由上层决定，这里只删 DB 记录）。
	if err := a.Store.DeleteAsset(ctx, assetID); err != nil {
		return refs, len(planIDs), err
	}
	return refs, len(planIDs), nil
}
