package service

import (
	"sync"
	"time"
)

// CommandAck 一次指令回执的完成态。
type CommandAck struct {
	MsgID string
	Done  bool
	OK    bool
	Error string
	At    time.Time
}

// CommandAckRegistry 保存短生命周期的指令回执状态。
// 当前项目是单机 compose 部署，服务重启后等待项丢失不影响设备状态本身。
type CommandAckRegistry struct {
	mu      sync.Mutex
	entries map[string]commandAckEntry
}

type commandAckEntry struct {
	ack       CommandAck
	expiresAt time.Time
}

func NewCommandAckRegistry() *CommandAckRegistry {
	return &CommandAckRegistry{entries: make(map[string]commandAckEntry)}
}

// Register 开始等待一个 msg_id；到期后自动失效。
func (r *CommandAckRegistry) Register(msgID string, expiresAt time.Time) {
	if msgID == "" || r == nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	// 惰性清理：避免长时间运行且无人查询时条目无限累积。
	for id, entry := range r.entries {
		if time.Now().After(entry.expiresAt) {
			delete(r.entries, id)
		}
	}
	r.entries[msgID] = commandAckEntry{
		ack:       CommandAck{MsgID: msgID, At: time.Now()},
		expiresAt: expiresAt,
	}
}

// Complete 写入设备回执结果。
func (r *CommandAckRegistry) Complete(msgID string, ok bool, errMsg string) {
	if msgID == "" || r == nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	entry, found := r.entries[msgID]
	if !found || time.Now().After(entry.expiresAt) {
		delete(r.entries, msgID)
		return
	}
	entry.ack.Done = true
	entry.ack.OK = ok
	entry.ack.Error = errMsg
	entry.ack.At = time.Now()
	r.entries[msgID] = entry
}

// Get 返回当前等待状态；未注册或已过期返回 false。
func (r *CommandAckRegistry) Get(msgID string) (CommandAck, bool) {
	if msgID == "" || r == nil {
		return CommandAck{}, false
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	entry, found := r.entries[msgID]
	if !found {
		return CommandAck{}, false
	}
	if time.Now().After(entry.expiresAt) {
		delete(r.entries, msgID)
		return CommandAck{}, false
	}
	return entry.ack, true
}
