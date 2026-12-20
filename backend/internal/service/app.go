package service

import (
	"context"
	"crypto/hmac"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"time"

	"golang.org/x/crypto/bcrypt"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/store"
)

// App 业务服务层。
type App struct {
	Store  *store.Store
	Cfg    *config.Config
	Mqtt   MQTTPublisher
	Events EventWriter
	// CommandAcks 保存后台指令的短生命周期回执状态（单机内存态）。
	CommandAcks *CommandAckRegistry
	// Downloads 素材下载排队（控制设备同时下载数量，默认严格串行）。
	Downloads *DownloadQueue
	// OnMQTTConfigChanged 后台修改 mqtt 配置后触发：重建 MQTT 连接（无需重启服务）。
	// 由 main 注入，避免 service 包依赖 mqtt 包。
	OnMQTTConfigChanged func(raw []byte)
	// MQTTStatusFn 返回 MQTT 连接状态（由 main 注入，App 不直接依赖 mqtt 包）。
	MQTTStatusFn func() MQTTStatus
}

// MQTTPublisher MQTT 发布接口（便于测试与解耦）。
type MQTTPublisher interface {
	Publish(topic string, payload []byte) error
	IsConnected() bool
}

// MQTTStatus MQTT 连接状态快照（供后台展示，避免配置了无效 broker 却无感知）。
type MQTTStatus struct {
	Configured bool      `json:"configured"`
	Connected  bool      `json:"connected"`
	Broker     string    `json:"broker"`
	Port       int       `json:"port"`
	Error      string    `json:"error"`
	UpdatedAt  time.Time `json:"updated_at"`
}

// MQTTStatusProvider 能提供连接状态（由 mqtt.Client 实现，main 里做类型断言）。
type MQTTStatusProvider interface {
	StatusInfo() MQTTStatus
}

// EventWriter 业务日志写入接口。
type EventWriter interface {
	Write(ctx context.Context, traceID, sn, operator, eventType, content string, success bool, extra map[string]any)
}

// ---- 认证 ----

// VerifyAdminPassword 校验管理员密码（bcrypt）。
func (a *App) VerifyAdminPassword(password string) bool {
	raw, err := a.Store.GetSetting(context.Background(), "admin")
	if err != nil || raw == nil {
		return false
	}
	var m struct {
		Username     string `json:"username"`
		PasswordHash string `json:"password_hash"`
	}
	if json.Unmarshal(raw, &m) != nil || m.PasswordHash == "" {
		return false
	}
	return bcrypt.CompareHashAndPassword([]byte(m.PasswordHash), []byte(password)) == nil
}

// EnsureAdminAccount initializes the single administrator exactly once on a fresh database.
// Existing accounts are never silently replaced or downgraded to an environment fallback.
func (a *App) EnsureAdminAccount(ctx context.Context) error {
	raw, err := a.Store.GetSetting(ctx, "admin")
	if err != nil {
		return err
	}
	if raw != nil {
		var m struct {
			Username     string `json:"username"`
			PasswordHash string `json:"password_hash"`
		}
		if json.Unmarshal(raw, &m) != nil || strings.TrimSpace(m.Username) == "" || m.PasswordHash == "" {
			return fmt.Errorf("admin setting is invalid; refusing fallback credentials")
		}
		return nil
	}
	if strings.TrimSpace(a.Cfg.DefaultPass) == "" {
		return fmt.Errorf("admin setting is missing; set DEFAULT_PASSWORD for first-time initialization")
	}
	return a.SetAdminPassword(ctx, a.Cfg.DefaultAdmin, a.Cfg.DefaultPass)
}

// SetAdminPassword 修改管理员密码。
func (a *App) SetAdminPassword(ctx context.Context, username, password string) error {
	if strings.TrimSpace(password) == "" {
		return fmt.Errorf("administrator password must not be empty")
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), bcrypt.DefaultCost)
	if err != nil {
		return err
	}
	m := map[string]any{"username": username, "password_hash": string(hash)}
	return a.Store.SetSetting(ctx, "admin", m)
}

// ---- 设备签名 ----

// CheckDeviceSign 校验 X-Device-Sign。
func (a *App) CheckDeviceSign(r *http.Request, body []byte, secret string) bool {
	sn := r.Header.Get("X-Device-Sn")
	ts := r.Header.Get("X-Device-Timestamp")
	sign := r.Header.Get("X-Device-Sign")
	if sn == "" || ts == "" || sign == "" {
		return false
	}
	// 时间戳窗口校验，防重放。
	var t int64
	if _, err := fmt.Sscanf(ts, "%d", &t); err != nil {
		return false
	}
	if d := time.Since(time.Unix(t, 0)); d > a.Cfg.SignTTL || d < -a.Cfg.SignTTL {
		return false
	}
	payload := r.Method + "\n" + r.URL.Path + "\n" + ts + "\n" + SHA256Hex(body)
	expected := HMACSign(secret, payload)
	return hmac.Equal([]byte(expected), []byte(sign))
}

// ---- 签名生成辅助（供终端参考文档）----

// SignPayload 生成签名串，供接口文档说明。
func SignPayload(method, path, ts string, body []byte) string {
	return method + "\n" + path + "\n" + ts + "\n" + SHA256Hex(body)
}

// NewDeviceSecret 生成设备密钥（SN + 共享 secret 派生）。
func NewDeviceSecret(sn, sharedSecret string) string {
	return HMACSign(sharedSecret, "device:"+sn)
}

// ---- MQTT 主题 ----

// TopicNotify / TopicCmd 返回设备下行主题。
func TopicNotify(sn string) string { return "device/" + sn + "/notify" }
func TopicCmd(sn string) string    { return "device/" + sn + "/cmd" }

// NotifyPlanChange 下发 plan_notify（只带新 plan_hash）。
func (a *App) NotifyPlanChange(ctx context.Context, sn, planHash, traceID string) error {
	if a.Mqtt == nil || !a.Mqtt.IsConnected() {
		return fmt.Errorf("mqtt not connected")
	}
	payload, _ := json.Marshal(map[string]any{
		"msg_id":     RandomHex(8),
		"expires_at": time.Now().Add(5 * time.Minute).Unix(),
		"type":       "plan_notify",
		"payload":    map[string]any{"plan_hash": planHash},
	})
	return a.Mqtt.Publish(TopicNotify(sn), payload)
}

// SendCommand 下发指令，返回本次指令的 msg_id 供后台等待回执。
func (a *App) SendCommand(ctx context.Context, sn, cmdType string, payload map[string]any, operator, traceID string) (string, error) {
	msgID := RandomHex(8)
	msg, _ := json.Marshal(map[string]any{
		"msg_id":     msgID,
		"expires_at": time.Now().Add(5 * time.Minute).Unix(),
		"type":       cmdType,
		"payload":    payload,
	})
	if err := a.Mqtt.Publish(TopicCmd(sn), msg); err != nil {
		a.Events.Write(ctx, traceID, sn, operator, "cmd_send", "指令下发失败: "+cmdType, false, map[string]any{"cmd": cmdType, "err": err.Error()})
		return "", err
	}
	if a.CommandAcks != nil {
		a.CommandAcks.Register(msgID, time.Now().Add(5*time.Minute))
	}
	a.Events.Write(ctx, traceID, sn, operator, "cmd_send", "下发指令: "+cmdType, true, map[string]any{"cmd": cmdType, "msg_id": msgID, "payload": payload})
	return msgID, nil
}

// ---- 工具 ----

// BoolPtr 返回 bool 指针。
func BoolPtr(b bool) *bool { return &b }

// StringsJoin 逗号拼接（日志用）。
func StringsJoin(ss []string) string { return strings.Join(ss, ",") }
