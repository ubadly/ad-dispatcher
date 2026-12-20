package api

import "fmt"

// 合法的过渡动画预设。
var transitionModes = map[string]bool{
	"none": true, "fade": true,
	"slide_left": true, "slide_right": true, "slide_up": true, "slide_down": true,
	"zoom": true,
}

const (
	transitionMinDuration = 150
	transitionMaxDuration = 1000
	transitionDefaultDuration = 350
)

// NormalizeTransition 规范化过渡动画配置。mode 必填且必须合法；duration 钳制到 [150,1000]。
func NormalizeTransition(raw map[string]any) (map[string]any, error) {
	mode, _ := raw["mode"].(string)
	if !transitionModes[mode] {
		return nil, fmt.Errorf("unknown transition mode")
	}
	// JSON 解码的数值统一为 float64，可能带小数（如 350.5）：截断接受而非静默丢弃。
	duration := transitionDefaultDuration
	if d, ok := intValue(raw["duration"]); ok && d > 0 {
		duration = d
	} else if f, ok := raw["duration"].(float64); ok && f > 0 {
		duration = int(f)
	}
	if duration < transitionMinDuration {
		duration = transitionMinDuration
	}
	if duration > transitionMaxDuration {
		duration = transitionMaxDuration
	}
	return map[string]any{"mode": mode, "duration": duration}, nil
}
