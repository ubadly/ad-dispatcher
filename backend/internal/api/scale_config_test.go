package api

import (
	"reflect"
	"testing"
)

func TestNormalizeScaleConfig(t *testing.T) {
	tests := []struct {
		name string
		in   map[string]any
		want map[string]any
	}{
		{name: "fill", in: map[string]any{"mode": "fill"}, want: map[string]any{"mode": "fill"}},
		{name: "fit", in: map[string]any{"mode": "fit"}, want: map[string]any{"mode": "fit"}},
		{name: "preset ratio", in: map[string]any{"mode": "ratio", "preset": "16:9"}, want: map[string]any{"mode": "ratio", "preset": "16:9", "ratio_width": 16, "ratio_height": 9}},
		{name: "custom ratio", in: map[string]any{"mode": "ratio", "preset": "custom", "ratio_width": 3, "ratio_height": 4}, want: map[string]any{"mode": "ratio", "preset": "custom", "ratio_width": 3, "ratio_height": 4}},
		{name: "pixel", in: map[string]any{"mode": "pixel", "width_px": 1920, "height_px": 1080}, want: map[string]any{"mode": "pixel", "width_px": 1920, "height_px": 1080}},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			got, err := NormalizeScaleConfig(tc.in)
			if err != nil {
				t.Fatalf("NormalizeScaleConfig() error = %v", err)
			}
			if !reflect.DeepEqual(got, tc.want) {
				t.Fatalf("NormalizeScaleConfig() = %#v, want %#v", got, tc.want)
			}
		})
	}
}

func TestNormalizeScaleConfigRejectsInvalid(t *testing.T) {
	bad := []map[string]any{
		{"mode": "zoom"},
		{"mode": "ratio", "preset": "16:9", "ratio_width": 4, "ratio_height": 3},
		{"mode": "pixel", "width_px": 0, "height_px": 1080},
	}
	for _, in := range bad {
		if _, err := NormalizeScaleConfig(in); err == nil {
			t.Fatalf("NormalizeScaleConfig(%#v) should fail", in)
		}
	}
}
