package store

import (
	"context"
	"encoding/json"
)

// settingHeartbeatSeconds 读取统一心跳间隔；未配置或过小按 10 秒处理。
func (s *Store) settingHeartbeatSeconds(ctx context.Context) int {
	raw, err := s.GetSetting(ctx, "heartbeat_interval")
	if err != nil {
		return 10
	}
	var hb int
	if len(raw) == 0 || json.Unmarshal(raw, &hb) != nil {
		return 10
	}
	if hb < 10 {
		return 10
	}
	if hb > 3600 {
		return 3600
	}
	return hb
}
