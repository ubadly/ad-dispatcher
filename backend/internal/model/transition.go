package model

// Transition 素材切换过渡动画。mode: none/fade/slide_left/slide_right/slide_up/slide_down/zoom。
type Transition struct {
	Mode     string `json:"mode,omitempty"`
	Duration int    `json:"duration,omitempty"` // 毫秒，终端钳制 [150,1000]
}
