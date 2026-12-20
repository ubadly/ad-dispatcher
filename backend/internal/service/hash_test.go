package service

import (
	"testing"

	"ad-dispatcher/backend/internal/model"
)

func TestPlanHashWeekdayOrderInsensitive(t *testing.T) {
	a := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1, 5}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	b := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{5, 1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	if PlanHash(&a) != PlanHash(&b) {
		t.Fatal("weekday order must not affect hash")
	}
}

func TestPlanHashChangesWhenPreloadChanges(t *testing.T) {
	a := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	b := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: false, Enabled: true},
	}}
	if PlanHash(&a) == PlanHash(&b) {
		t.Fatal("preload change must change hash")
	}
}

func TestPlanHashChangesWhenEnabledChanges(t *testing.T) {
	a := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	b := model.Plan{Name: "x", ScopeType: 0, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: false},
	}}
	if PlanHash(&a) == PlanHash(&b) {
		t.Fatal("enabled change must change hash")
	}
}

func TestPlanHashStableWithGroupDeviceID(t *testing.T) {
	// 两个独立变量，值相同但指针地址不同——模拟两次独立反序列化。
	g1 := int64(7)
	g2 := int64(7)
	a := model.Plan{Name: "x", ScopeType: 1, GroupID: &g1, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	b := model.Plan{Name: "x", ScopeType: 1, GroupID: &g2, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	if PlanHash(&a) != PlanHash(&b) {
		t.Fatal("group-scoped plan hash must be stable across independent instances (pointer address must not leak into hash)")
	}
	d1 := int64(42)
	d2 := int64(42)
	c := model.Plan{Name: "x", ScopeType: 2, DeviceID: &d1, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	d := model.Plan{Name: "x", ScopeType: 2, DeviceID: &d2, Slots: []model.PlanSlot{
		{DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00", Items: []model.PlanItem{{Type: 1, AssetHash: "h1"}}, Preload: true, Enabled: true},
	}}
	if PlanHash(&c) != PlanHash(&d) {
		t.Fatal("device-scoped plan hash must be stable across independent instances")
	}
}
