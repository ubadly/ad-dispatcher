package model

// ScaleConfig 统一显示配置。mode: fill/fit/ratio/pixel。
type ScaleConfig struct {
	Mode        string `json:"mode,omitempty"`
	Preset      string `json:"preset,omitempty"`
	RatioWidth  int    `json:"ratio_width,omitempty"`
	RatioHeight int    `json:"ratio_height,omitempty"`
	WidthPx     int    `json:"width_px,omitempty"`
	HeightPx    int    `json:"height_px,omitempty"`
}
