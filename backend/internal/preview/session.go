// Package preview 提供设备屏幕预览的内存会话注册表与会话管理器。
//
// 会话与帧数据仅存于内存，绝不落盘或入库；图片数据生命周期由 Manager 管理，
// 广播与网络推送由后续任务在 Manager 之上注入实现。
package preview

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"sync"
	"time"
)

// 默认帧间隔（毫秒）。
const defaultIntervalMS = 1000

// 默认最大宽度（像素）。
const defaultMaxWidth = 480

// 默认 JPEG 质量（0-100）。
const defaultQuality = 45

// maxFrameBytes 是单帧上传的硬性上限：60KB。
const maxFrameBytes = 60 * 1024

// ErrUnknownSession 表示按 SN 找不到对应会话。
var ErrUnknownSession = errors.New("preview: unknown session")

// ErrSessionIDMismatch 表示帧上传携带的 sessionID 与当前会话不一致。
var ErrSessionIDMismatch = errors.New("preview: session id mismatch")

// ErrFrameTooLarge 表示帧数据超过 maxFrameBytes 上限。
var ErrFrameTooLarge = errors.New("preview: frame exceeds max size")

// Session 表示一次设备屏幕预览会话。
type Session struct {
	SN         string
	ID         string
	IntervalMS int
	MaxWidth   int
	Quality    int
	UpdatedAt  time.Time
	Frame      []byte
}

// StartOptions 是启动预览会话的配置项，零值字段将被替换为默认值并钳制到合法区间。
type StartOptions struct {
	IntervalMS int
	MaxWidth   int
	Quality    int
}

// Manager 是内存中的预览会话注册表，key 为设备 SN。
type Manager struct {
	mu       sync.Mutex
	sessions map[string]*Session
}

// NewManager 创建一个空的会话管理器。
func NewManager() *Manager {
	return &Manager{sessions: make(map[string]*Session)}
}

// StartSession 为指定 SN 启动（或替换）预览会话，并返回会话。
// 替换已有会话会清除其帧数据。
func (m *Manager) StartSession(sn string, opts StartOptions) Session {
	s := &Session{
		SN:         sn,
		ID:         newSessionID(),
		IntervalMS: clampInterval(opts.IntervalMS),
		MaxWidth:   clampWidth(opts.MaxWidth),
		Quality:    clampQuality(opts.Quality),
		UpdatedAt:  time.Now(),
	}
	m.mu.Lock()
	m.sessions[sn] = s
	m.mu.Unlock()
	return *s
}

// StopSession 删除指定 SN 的会话及其帧数据，返回是否存在该会话。
func (m *Manager) StopSession(sn string) bool {
	m.mu.Lock()
	_, ok := m.sessions[sn]
	delete(m.sessions, sn)
	m.mu.Unlock()
	return ok
}

// StopSessionIfID 仅当当前会话仍是 sessionID 时停止它。
// WebSocket 重连期间，旧连接的 cleanup 不能误删新连接复用/创建的会话。
func (m *Manager) StopSessionIfID(sn, sessionID string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[sn]
	if !ok || s.ID != sessionID {
		return false
	}
	delete(m.sessions, sn)
	return true
}

// GetSessionID 返回指定 SN 的会话 ID；无会话时返回空字符串。
func (m *Manager) GetSessionID(sn string) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[sn]
	if !ok {
		return ""
	}
	return s.ID
}

// GetFrame 返回指定 SN 的最新帧；无会话或无帧时返回 false。
func (m *Manager) GetFrame(sn string) ([]byte, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[sn]
	if !ok || s.Frame == nil {
		return nil, false
	}
	return s.Frame, true
}

// SetFrame 更新指定 SN 的最新帧。
// 会话存在且未过期时接受当前活跃 SN 的帧；不强校验 sessionID，
// 这样 Web 重连或 App 仍持有旧 session 时也能立即恢复画面。
func (m *Manager) SetFrame(sn, sessionID string, frame []byte) error {
	if sessionID == "" {
		return ErrSessionIDMismatch
	}
	if len(frame) > maxFrameBytes {
		return ErrFrameTooLarge
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[sn]
	if !ok {
		return ErrUnknownSession
	}
	s.Frame = frame
	s.UpdatedAt = time.Now()
	return nil
}

// SessionCount 返回当前会话数量。
func (m *Manager) SessionCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.sessions)
}

// newSessionID 生成随机十六进制会话 ID。
func newSessionID() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func clampInterval(v int) int {
	return clampInt(v, defaultIntervalMS, 250, 5000)
}

func clampWidth(v int) int {
	return clampInt(v, defaultMaxWidth, 160, 1280)
}

func clampQuality(v int) int {
	return clampInt(v, defaultQuality, 20, 80)
}

// clampInt 将 v 替换默认值（v 为 0 时）并钳制到 [min, max]。
func clampInt(v, def, min, max int) int {
	if v == 0 {
		v = def
	}
	if v < min {
		return min
	}
	if v > max {
		return max
	}
	return v
}
