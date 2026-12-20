package service

import (
	"time"
)

// SlotRef 冲突校验用的时段引用（已过滤 enabled=false）。
type SlotRef struct {
	PlanID    string `json:"plan_id"`
	PlanName  string `json:"plan_name"`
	ScopeType int    `json:"scope_type"` // 0=全局 1=分组 2=单设备
	DateType  int    `json:"date_type"`  // 0=每周循环 1=具体日期
	Weekdays  []int  `json:"weekdays"`
	Date      string `json:"date"` // "2006-01-02"
	StartTime string `json:"start_time"`
	EndTime   string `json:"end_time"`
}

// Conflict 两个冲突的时段。
type Conflict struct {
	A SlotRef `json:"a"`
	B SlotRef `json:"b"`
}

// FindConflicts 对时段列表做 O(n²) 重叠扫描，返回所有冲突对。
// 跨优先级层级（单设备 vs 分组/全局）不视为冲突——单设备策略本来就覆盖低优先级策略。
func FindConflicts(slots []SlotRef) []Conflict {
	var out []Conflict
	for i := 0; i < len(slots); i++ {
		for j := i + 1; j < len(slots); j++ {
			// 跨层级不校验：高优先级覆盖低优先级，不报冲突。
			if slots[i].ScopeType != slots[j].ScopeType {
				continue
			}
			if overlap(slots[i], slots[j]) {
				out = append(out, Conflict{A: slots[i], B: slots[j]})
			}
		}
	}
	return out
}

// overlap 判断两个 slot 是否日期相交且时间重叠。
func overlap(a, b SlotRef) bool {
	if !dateIntersect(a, b) {
		return false
	}
	// 半开区间：边界相接（a.end == b.start）不算冲突。
	return a.StartTime < b.EndTime && b.StartTime < a.EndTime
}

// dateIntersect 判断日期规则是否有交集。
func dateIntersect(a, b SlotRef) bool {
	switch {
	case a.DateType == 0 && b.DateType == 0:
		return weekdaysIntersect(a.Weekdays, b.Weekdays)
	case a.DateType == 0 && b.DateType == 1:
		return weekdayContains(a.Weekdays, weekdayOf(b.Date))
	case a.DateType == 1 && b.DateType == 0:
		return weekdayContains(b.Weekdays, weekdayOf(a.Date))
	default: // 1 vs 1
		return a.Date == b.Date
	}
}

func weekdaysIntersect(x, y []int) bool {
	set := make(map[int]bool, len(x))
	for _, w := range x {
		set[w] = true
	}
	for _, w := range y {
		if set[w] {
			return true
		}
	}
	return false
}

func weekdayContains(weekdays []int, weekday int) bool {
	for _, w := range weekdays {
		if w == weekday {
			return true
		}
	}
	return false
}

// weekdayOf 返回日期的星期（1=周一 … 7=周日）；解析失败返回 0（不与任何 weekday 匹配）。
func weekdayOf(date string) int {
	t, err := time.Parse("2006-01-02", date)
	if err != nil {
		return 0
	}
	wd := int(t.Weekday()) // 0=周日
	if wd == 0 {
		return 7
	}
	return wd
}
