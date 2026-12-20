package service

import (
	"testing"
)

func TestBoundaryTouchingNotConflict(t *testing.T) {
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "B", DateType: 0, Weekdays: []int{1}, StartTime: "12:00", EndTime: "14:00"},
	}
	if len(FindConflicts(slots)) != 0 {
		t.Fatal("touching boundary must not conflict")
	}
}

func TestOverlappingWeeklyConflict(t *testing.T) {
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "B", DateType: 0, Weekdays: []int{1}, StartTime: "11:00", EndTime: "14:00"},
	}
	if len(FindConflicts(slots)) != 1 {
		t.Fatal("overlapping weekly slots must conflict")
	}
}

func TestSpecificDateVsWeeklyIntersection(t *testing.T) {
	// 2026-12-25 是周五(5)。
	conflict := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{5}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "B", DateType: 1, Date: "2026-12-25", StartTime: "10:00", EndTime: "11:00"},
	}
	if len(FindConflicts(conflict)) != 1 {
		t.Fatal("specific date (Friday) vs weekly [5] must conflict")
	}

	noConflict := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "B", DateType: 1, Date: "2026-12-25", StartTime: "10:00", EndTime: "11:00"},
	}
	if len(FindConflicts(noConflict)) != 0 {
		t.Fatal("specific date (Friday) vs weekly [1] must not conflict")
	}
}

func TestSamePlanSlotsConflict(t *testing.T) {
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "11:00", EndTime: "13:00"},
	}
	if len(FindConflicts(slots)) != 1 {
		t.Fatal("slots within same plan must conflict")
	}
}

func TestSpecificDateVsSpecificDateConflict(t *testing.T) {
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "A", DateType: 1, Date: "2026-12-25", StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "B", DateType: 1, Date: "2026-12-25", StartTime: "10:00", EndTime: "11:00"},
	}
	if len(FindConflicts(slots)) != 1 {
		t.Fatal("same specific date overlapping must conflict")
	}
}

func TestCrossScopeNotConflict(t *testing.T) {
	// 单设备策略与全局策略时间重叠，不视为冲突（单设备覆盖全局）。
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "全局", ScopeType: 0, DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "单设备", ScopeType: 2, DateType: 0, Weekdays: []int{1}, StartTime: "10:00", EndTime: "11:00"},
	}
	if len(FindConflicts(slots)) != 0 {
		t.Fatal("cross-scope (device vs global) must not conflict")
	}
}

func TestSameScopeConflict(t *testing.T) {
	// 两个单设备策略（都指向同一设备）时间重叠 → 冲突。
	slots := []SlotRef{
		{PlanID: "p1", PlanName: "设备A", ScopeType: 2, DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
		{PlanID: "p2", PlanName: "设备B", ScopeType: 2, DateType: 0, Weekdays: []int{1}, StartTime: "10:00", EndTime: "11:00"},
	}
	if len(FindConflicts(slots)) != 1 {
		t.Fatal("same scope overlapping must conflict")
	}
}

func TestDedupConflicts(t *testing.T) {
	c := []Conflict{
		{A: SlotRef{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
			B: SlotRef{PlanID: "p2", PlanName: "B", DateType: 0, Weekdays: []int{1}, StartTime: "11:00", EndTime: "13:00"}},
		// 完全相同的冲突（不同设备产生的重复）
		{A: SlotRef{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"},
			B: SlotRef{PlanID: "p2", PlanName: "B", DateType: 0, Weekdays: []int{1}, StartTime: "11:00", EndTime: "13:00"}},
		// A/B 顺序颠倒的等价冲突
		{A: SlotRef{PlanID: "p2", PlanName: "B", DateType: 0, Weekdays: []int{1}, StartTime: "11:00", EndTime: "13:00"},
			B: SlotRef{PlanID: "p1", PlanName: "A", DateType: 0, Weekdays: []int{1}, StartTime: "09:00", EndTime: "12:00"}},
	}
	if got := dedupConflicts(c); len(got) != 1 {
		t.Fatalf("expected 1 deduped conflict, got %d", len(got))
	}
}
