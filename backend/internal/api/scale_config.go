package api

import "fmt"

// NormalizeScaleConfig 规范化显示配置。开发阶段不做老字段兼容，非法配置直接拒绝。
func NormalizeScaleConfig(raw map[string]any) (map[string]any, error) {
	if raw == nil {
		return map[string]any{"mode": "fill"}, nil
	}
	mode, _ := raw["mode"].(string)
	if mode == "" {
		mode = "fill"
	}
	switch mode {
	case "fill", "fit":
		return map[string]any{"mode": mode}, nil
	case "ratio":
		preset, _ := raw["preset"].(string)
		switch preset {
		case "16:9", "4:3", "1:1":
			w, h := ratioPreset(preset)
			if rw, ok := intValue(raw["ratio_width"]); ok && rw != w {
				return nil, fmt.Errorf("ratio_width conflicts with preset")
			}
			if rh, ok := intValue(raw["ratio_height"]); ok && rh != h {
				return nil, fmt.Errorf("ratio_height conflicts with preset")
			}
			return map[string]any{"mode": "ratio", "preset": preset, "ratio_width": w, "ratio_height": h}, nil
		case "custom":
			w, okW := intValue(raw["ratio_width"])
			h, okH := intValue(raw["ratio_height"])
			if !okW || !okH || w <= 0 || h <= 0 {
				return nil, fmt.Errorf("invalid custom ratio")
			}
			return map[string]any{"mode": "ratio", "preset": "custom", "ratio_width": w, "ratio_height": h}, nil
		default:
			return nil, fmt.Errorf("invalid ratio preset")
		}
	case "pixel":
		w, okW := intValue(raw["width_px"])
		h, okH := intValue(raw["height_px"])
		if !okW || !okH || w <= 0 || h <= 0 {
			return nil, fmt.Errorf("invalid pixel size")
		}
		return map[string]any{"mode": "pixel", "width_px": w, "height_px": h}, nil
	default:
		return nil, fmt.Errorf("unknown scale mode")
	}
}

func ratioPreset(preset string) (int, int) {
	switch preset {
	case "16:9":
		return 16, 9
	case "4:3":
		return 4, 3
	default:
		return 1, 1
	}
}

func intValue(v any) (int, bool) {
	switch n := v.(type) {
	case int:
		return n, true
	case int64:
		return int(n), true
	case float64:
		return int(n), float64(int(n)) == n
	default:
		return 0, false
	}
}
