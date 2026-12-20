package api

import (
	"bufio"
	"context"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/model"
	"ad-dispatcher/backend/internal/service"
)

// Middleware 集合。
type Middleware struct {
	Cfg       *config.Config
	App       *service.App
	Log       *slog.Logger
	GetSecret func(sn string) string // 按 SN 取设备密钥
	// GetManagedStatus 按 SN 判断设备是否已管理（status==1）；预览接口用，未注入时回落到 Store。
	GetManagedStatus func(sn string) (bool, error)
}

// WithTrace 生成 trace_id 并注入 context 与响应头。
func (m *Middleware) WithTrace(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		traceID := service.RandomHex(8)
		ctx := context.WithValue(r.Context(), traceKey{}, traceID)
		w.Header().Set("X-Trace-Id", traceID)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

// WithLogging 记录请求耗时 + 分级日志。
func (m *Middleware) WithLogging(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		sw := &statusWriter{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(sw, r)
		m.Log.Info("http request",
			"module", "http",
			"trace_id", traceFrom(r.Context()),
			"method", r.Method,
			"path", r.URL.Path,
			"remote_ip", r.RemoteAddr,
			"status", sw.status,
			"dur_ms", time.Since(start).Milliseconds(),
		)
	})
}

type statusWriter struct {
	http.ResponseWriter
	status int
}

// Hijack 透传底层连接，满足 gorilla/websocket Upgrade 的 http.Hijacker 要求。
func (s *statusWriter) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	h, ok := s.ResponseWriter.(http.Hijacker)
	if !ok {
		return nil, nil, http.ErrNotSupported
	}
	return h.Hijack()
}

// Flush 透传底层实现，避免流式响应被包装层吞掉。
func (s *statusWriter) Flush() {
	if f, ok := s.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

func (s *statusWriter) WriteHeader(code int) {
	s.status = code
	s.ResponseWriter.WriteHeader(code)
}

// RequireAdmin 管理后台 JWT 鉴权。
func (m *Middleware) RequireAdmin(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tokenStr, ok := bearerToken(r)
		if !ok {
			Unauthorized(w, "未登录或令牌缺失", traceFrom(r.Context()))
			return
		}
		sub, ok := m.authenticateAdmin(tokenStr)
		if !ok {
			Unauthorized(w, "令牌无效或已过期", traceFrom(r.Context()))
			return
		}
		ctx := context.WithValue(r.Context(), adminKey{}, sub)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

// RequireAdminWithQueryToken 预览 WebSocket 专用 JWT 鉴权。
// 浏览器原生 WebSocket 无法设置 Authorization 头，故无头时回落到 ?token= 查询参数；
// 头部 token 优先，且该中间件仅用于预览 WS 路由，不削弱其他管理后台接口。
func (m *Middleware) RequireAdminWithQueryToken(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tokenStr, ok := bearerToken(r)
		if !ok {
			tokenStr = r.URL.Query().Get("token")
		}
		if tokenStr == "" {
			Unauthorized(w, "未登录或令牌缺失", traceFrom(r.Context()))
			return
		}
		sub, ok := m.authenticateAdmin(tokenStr)
		if !ok {
			Unauthorized(w, "令牌无效或已过期", traceFrom(r.Context()))
			return
		}
		ctx := context.WithValue(r.Context(), adminKey{}, sub)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

// bearerToken 提取 Authorization: Bearer <token>；缺失或格式不符返回 false。
func bearerToken(r *http.Request) (string, bool) {
	auth := r.Header.Get("Authorization")
	if len(auth) < 8 || auth[:7] != "Bearer " {
		return "", false
	}
	return auth[7:], true
}

// authenticateAdmin 解析并校验 JWT，成功返回 sub；失败返回 false。
func (m *Middleware) authenticateAdmin(tokenStr string) (string, bool) {
	token, err := jwt.Parse(tokenStr, func(t *jwt.Token) (any, error) {
		if t.Method != jwt.SigningMethodHS256 {
			return nil, jwt.ErrSignatureInvalid
		}
		return []byte(m.Cfg.JWTSecret), nil
	}, jwt.WithValidMethods([]string{jwt.SigningMethodHS256.Alg()}))
	if err != nil || !token.Valid {
		return "", false
	}
	claims, ok := token.Claims.(jwt.MapClaims)
	if !ok {
		return "", false
	}
	sub, _ := claims["sub"].(string)
	if sub == "" || sub != m.Cfg.DefaultAdmin {
		return "", false
	}
	return sub, true
}

type adminKey struct{}

func adminFrom(ctx context.Context) string {
	if v, ok := ctx.Value(adminKey{}).(string); ok {
		return v
	}
	return ""
}

// RequireDeviceSign 设备端 HMAC 签名校验。
func (m *Middleware) RequireDeviceSign(next http.Handler) http.Handler {
	return m.requireDeviceSign(next, 0)
}

// RequireDeviceSignWithBodyLimit 设备端 HMAC 签名校验，但限制请求体读取上限。
// 专用于体量受限的上传接口（如预览帧上传），在签名前即拒绝超限请求体，
// 避免恶意大 body 在签名校验阶段被无界读入内存。签名仍基于原始字节计算。
// limit<=0 时不设上限，等价于 RequireDeviceSign。
func (m *Middleware) RequireDeviceSignWithBodyLimit(next http.Handler, limit int64) http.Handler {
	return m.requireDeviceSign(next, limit)
}

// requireDeviceSign 是签名校验的公共实现；bodyLimit<=0 表示不设上限。
func (m *Middleware) requireDeviceSign(next http.Handler, bodyLimit int64) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sn := r.Header.Get("X-Device-Sn")
		if sn == "" {
			Unauthorized(w, "缺少 X-Device-Sn", traceFrom(r.Context()))
			return
		}
		secret := m.GetSecret(sn)
		if secret == "" {
			Unauthorized(w, "设备未注册", traceFrom(r.Context()))
			return
		}
		// 读取 body（handler 需要复用，故包一层读取并还原）。
		// 有上限时多读 1 字节用于判定超限，超限直接拒绝，避免无界读入内存。
		var body []byte
		if bodyLimit > 0 {
			var exceeded bool
			body, exceeded = readBodyLimited(r, bodyLimit)
			if exceeded {
				JSON(w, http.StatusRequestEntityTooLarge, 413, "请求体过大", nil, traceFrom(r.Context()))
				return
			}
		} else {
			body = readBody(r)
		}
		if !m.App.CheckDeviceSign(r, body, secret) {
			m.Log.Warn("device sign failed", "module", "http", "sn", sn, "path", r.URL.Path)
			Unauthorized(w, "签名校验失败", traceFrom(r.Context()))
			return
		}
		ctx := context.WithValue(r.Context(), deviceSNKey{}, sn)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

// RequireManagedDevice 供路由注入的管理设备校验中间件（导出包装）。
func (m *Middleware) RequireManagedDevice(next http.Handler) http.Handler {
	return m.requireManagedDevice(next)
}

// requireManagedDevice 校验请求中的设备 SN 是否处于已管理（status==1）状态；
// 非已管理设备返回 403。SN 优先取设备签名上下文（设备端接口），否则取路径参数 {sn}
// （管理后台预览 WebSocket）。依赖注入 GetManagedStatus 便于测试，不直接依赖 store。
func (m *Middleware) requireManagedDevice(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sn := deviceSNFrom(r.Context())
		if sn == "" {
			sn = strings.TrimSpace(r.PathValue("sn"))
		}
		if sn == "" {
			Unauthorized(w, "缺少设备 SN", traceFrom(r.Context()))
			return
		}
		managed, err := m.deviceManaged(sn)
		if err != nil {
			ServerError(w, "查询设备状态失败", traceFrom(r.Context()))
			return
		}
		if !managed {
			Fail(w, 403, "设备未审核或已禁用", traceFrom(r.Context()))
			return
		}
		next.ServeHTTP(w, r)
	})
}

// deviceManaged 判断设备是否已管理（status==1）。优先使用注入的 GetManagedStatus，
// 未注入时回落到 Store.GetDeviceBySN。
func (m *Middleware) deviceManaged(sn string) (bool, error) {
	if m.GetManagedStatus != nil {
		return m.GetManagedStatus(sn)
	}
	d, err := m.App.Store.GetDeviceBySN(context.Background(), sn)
	if err != nil {
		return false, err
	}
	if d == nil {
		return false, nil
	}
	return d.Status == model.DeviceManaged, nil
}

type deviceSNKey struct{}

func deviceSNFrom(ctx context.Context) string {
	if v, ok := ctx.Value(deviceSNKey{}).(string); ok {
		return v
	}
	return ""
}
