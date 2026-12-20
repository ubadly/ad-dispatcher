package service

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"sort"
	"strings"

	"ad-dispatcher/backend/internal/model"
)

// SHA256Hex 计算字节的 SHA-256 十六进制。
func SHA256Hex(b []byte) string {
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// HMACSign 计算 HMAC-SHA256 签名。
func HMACSign(secret, payload string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(payload))
	return hex.EncodeToString(mac.Sum(nil))
}

// RandomHex 生成 n 字节随机数的十六进制。
func RandomHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// CanonicalPlanItems 策略队列规范化：key 字典序排序、移除 null/零值噪声，只保留 asset_hash 引用。
func CanonicalPlanItems(items []model.PlanItem) []map[string]any {
	out := make([]map[string]any, 0, len(items))
	for _, it := range items {
		m := map[string]any{}
		if it.Type != 0 {
			m["type"] = it.Type
		}
		if it.AssetHash != "" {
			m["asset_hash"] = it.AssetHash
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
		if it.Rotation != 0 && it.Rotation != 90 && it.Rotation != 180 && it.Rotation != 270 {
			it.Rotation = 0
		}
		if it.Rotation != 0 {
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
		out = append(out, m)
	}
	return out
}

// canonicalJSON 对 map 做递归规范化并序列化为紧凑 JSON（key 排序、去 null）。
// 支持类型：map[string]any、[]map[string]any、[]int、[]string、bool、string、数值、nil。
func canonicalJSON(m map[string]any) string {
	var sb strings.Builder
	var keys []string
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	sb.WriteByte('{')
	first := true
	for _, k := range keys {
		v := m[k]
		if v == nil {
			continue
		}
		if !first {
			sb.WriteByte(',')
		}
		first = false
		sb.WriteString(fmt.Sprintf("%q:", k))
		writeCanonicalValue(&sb, v)
	}
	sb.WriteByte('}')
	return sb.String()
}

func writeCanonicalValue(sb *strings.Builder, v any) {
	switch vv := v.(type) {
	case map[string]any:
		sb.WriteString(canonicalJSON(vv))
	case []map[string]any:
		sb.WriteByte('[')
		for j, e := range vv {
			if j > 0 {
				sb.WriteByte(',')
			}
			sb.WriteString(canonicalJSON(e))
		}
		sb.WriteByte(']')
	case []int:
		sb.WriteByte('[')
		for j, n := range vv {
			if j > 0 {
				sb.WriteByte(',')
			}
			sb.WriteString(fmt.Sprintf("%d", n))
		}
		sb.WriteByte(']')
	case []string:
		sb.WriteByte('[')
		for j, s := range vv {
			if j > 0 {
				sb.WriteByte(',')
			}
			sb.WriteString(fmt.Sprintf("%q", s))
		}
		sb.WriteByte(']')
	case bool:
		if vv {
			sb.WriteString("true")
		} else {
			sb.WriteString("false")
		}
	case string:
		sb.WriteString(fmt.Sprintf("%q", vv))
	case int:
		sb.WriteString(fmt.Sprintf("%d", vv))
	case int64:
		sb.WriteString(fmt.Sprintf("%d", vv))
	case float64:
		sb.WriteString(fmt.Sprintf("%v", vv))
	default:
		sb.WriteString(fmt.Sprintf("%v", vv))
	}
}

// slotCanonical 规范化单个 slot。
func slotCanonical(sl model.PlanSlot) map[string]any {
	weekdays := make([]int, len(sl.Weekdays))
	copy(weekdays, sl.Weekdays)
	sort.Ints(weekdays)
	return map[string]any{
		"date_type":  sl.DateType,
		"weekdays":   weekdays,
		"date":       sl.Date,
		"start_time": sl.StartTime,
		"end_time":   sl.EndTime,
		"items":      CanonicalPlanItems(sl.Items),
		"preload":    sl.Preload,
		"enabled":    sl.Enabled,
	}
}

// PlanHash 计算策略 plan_hash（规范化后 SHA-256，纳入全部 slots）。
// group_id/device_id 为 *int64，需解引用为值，避免指针地址泄漏导致哈希不稳定。
func PlanHash(p *model.Plan) string {
	slots := make([]map[string]any, 0, len(p.Slots))
	for _, sl := range p.Slots {
		slots = append(slots, slotCanonical(sl))
	}
	root := map[string]any{
		"name":                 p.Name,
		"default_scale_config": p.DefaultScaleConfig,
		"default_transition":   p.DefaultTransition,
		"scope_type":           p.ScopeType,
		"slots":                slots,
	}
	if p.GroupID != nil {
		root["group_id"] = *p.GroupID
	}
	if p.DeviceID != nil {
		root["device_id"] = *p.DeviceID
	}
	return SHA256Hex([]byte(canonicalJSON(root)))
}
