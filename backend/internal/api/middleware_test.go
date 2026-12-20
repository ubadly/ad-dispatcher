package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/service"
)

// signAdminToken 生成合法管理员 JWT（sub=admin）。
func signAdminToken(t *testing.T, secret string) string {
	t.Helper()
	token := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{
		"sub": "admin",
		"iat": time.Now().Unix(),
		"exp": time.Now().Add(time.Hour).Unix(),
	})
	signed, err := token.SignedString([]byte(secret))
	if err != nil {
		t.Fatalf("sign token: %v", err)
	}
	return signed
}

// echoAdmin 记录鉴权结果与 admin 身份，供测试断言。
func echoAdmin(t *testing.T) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Helper()
		w.Header().Set("X-Admin", adminFrom(r.Context()))
		w.WriteHeader(http.StatusOK)
	})
}

// TestRequireAdminWithQueryTokenAcceptsQueryToken 验证预览 WS 专用中间件
// 在无 Authorization 头时接受 ?token= 查询参数。
func TestRequireAdminWithQueryTokenAcceptsQueryToken(t *testing.T) {
	mw := &Middleware{Cfg: &config.Config{JWTSecret: "test-secret", DefaultAdmin: "admin"}}
	handler := mw.RequireAdminWithQueryToken(echoAdmin(t))

	req := httptest.NewRequest("GET", "/api/admin/devices/sn1/preview/ws?token="+signAdminToken(t, "test-secret"), nil)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if rec.Header().Get("X-Admin") != "admin" {
		t.Fatalf("admin context = %q, want admin", rec.Header().Get("X-Admin"))
	}
}

// TestRequireAdminWithQueryTokenKeepsHeaderSupport 验证头部 token 仍然可用且优先。
func TestRequireAdminWithQueryTokenKeepsHeaderSupport(t *testing.T) {
	mw := &Middleware{Cfg: &config.Config{JWTSecret: "test-secret", DefaultAdmin: "admin"}}
	handler := mw.RequireAdminWithQueryToken(echoAdmin(t))

	// 头部有效 + 查询参数无效：头部优先，应放行。
	req := httptest.NewRequest("GET", "/api/admin/devices/sn1/preview/ws?token=bad", nil)
	req.Header.Set("Authorization", "Bearer "+signAdminToken(t, "test-secret"))
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("header-token status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if rec.Header().Get("X-Admin") != "admin" {
		t.Fatalf("admin context = %q, want admin", rec.Header().Get("X-Admin"))
	}
}

// TestRequireAdminWithQueryTokenRejectsMissingOrInvalid 验证缺失与无效 token 被拒绝。
func TestRequireAdminWithQueryTokenRejectsMissingOrInvalid(t *testing.T) {
	mw := &Middleware{Cfg: &config.Config{JWTSecret: "test-secret", DefaultAdmin: "admin"}}
	handler := mw.RequireAdminWithQueryToken(echoAdmin(t))

	tests := []struct {
		name   string
		target string
		header string
		want   int
	}{
		{name: "missing both", target: "/api/admin/devices/sn1/preview/ws", want: http.StatusUnauthorized},
		{name: "invalid query token", target: "/api/admin/devices/sn1/preview/ws?token=bad", want: http.StatusUnauthorized},
		{name: "invalid header token", target: "/api/admin/devices/sn1/preview/ws", header: "Bearer bad", want: http.StatusUnauthorized},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			req := httptest.NewRequest("GET", tc.target, nil)
			if tc.header != "" {
				req.Header.Set("Authorization", tc.header)
			}
			rec := httptest.NewRecorder()
			handler.ServeHTTP(rec, req)
			if rec.Code != tc.want {
				t.Fatalf("status = %d, want %d; body=%s", rec.Code, tc.want, rec.Body.String())
			}
		})
	}
}

// TestRequireAdminDoesNotAcceptQueryToken 验证普通管理接口（非预览 WS）仍只认头部 token，
// 查询参数 token 不会被放行，确保其他路由没有被削弱。
func TestRequireAdminDoesNotAcceptQueryToken(t *testing.T) {
	mw := &Middleware{Cfg: &config.Config{JWTSecret: "test-secret", DefaultAdmin: "admin"}}
	handler := mw.RequireAdmin(echoAdmin(t))

	req := httptest.NewRequest("GET", "/api/admin/devices?token="+signAdminToken(t, "test-secret"), nil)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("status = %d, want 401; body=%s", rec.Code, rec.Body.String())
	}
}

// deviceSignMW 构造带固定密钥与宽松时间戳窗口的签名中间件。
func deviceSignMW(bodyLimit int64) *Middleware {
	return &Middleware{
		Cfg:       &config.Config{},
		App:       &service.App{Cfg: &config.Config{SignTTL: 5 * time.Minute}},
		GetSecret: func(sn string) string { return "test-secret" },
	}
}

// signDeviceRequest 为 body 计算合法设备签名并写入请求头。
func signDeviceRequest(r *http.Request, body []byte) {
	ts := strconv.FormatInt(time.Now().Unix(), 10)
	payload := service.SignPayload(r.Method, r.URL.Path, ts, body)
	r.Header.Set("X-Device-Sn", "sn1")
	r.Header.Set("X-Device-Timestamp", ts)
	r.Header.Set("X-Device-Sign", service.HMACSign("test-secret", payload))
}

// contextWithSN 返回携带设备 SN 上下文的请求副本。
func contextWithSN(r *http.Request, sn string) *http.Request {
	return r.WithContext(context.WithValue(r.Context(), deviceSNKey{}, sn))
}

// assertCode 解析统一返回格式，断言 body 内的业务 code 字段。
func assertCode(t *testing.T, rec *httptest.ResponseRecorder, want int) {
	t.Helper()
	var resp struct {
		Code int `json:"code"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("decode response: %v; body=%s", err, rec.Body.String())
	}
	if resp.Code != want {
		t.Fatalf("code = %d, want %d; body=%s", resp.Code, want, rec.Body.String())
	}
}

// TestRequireDeviceSignWithBodyLimitRejectsOversizeBeforeSign 验证有界 body 读取在签名校验前
// 拒绝超限请求体：即便签名无效，超限 body 也返回 413 而非 401，
// 证明 body 不会在签名阶段被无界读入内存。
func TestRequireDeviceSignWithBodyLimitRejectsOversizeBeforeSign(t *testing.T) {
	mw := deviceSignMW(60 * 1024)
	handler := mw.RequireDeviceSignWithBodyLimit(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}), 60*1024)

	body := make([]byte, 60*1024+128)
	req := httptest.NewRequest("POST", "/api/device/preview/frame", strings.NewReader(string(body)))
	req.Header.Set("X-Device-Sn", "sn1")
	// 不提供有效签名：若 body 被无界读取，将走到签名校验并返回 401。
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status = %d, want 413; body=%s", rec.Code, rec.Body.String())
	}
}

// TestRequireDeviceSignWithBodyLimitVerifiesExactBytes 验证限长签名中间件仍按精确原始字节校验签名，
// 且 handler 能拿到完整还原的 body 与 SN 上下文。
func TestRequireDeviceSignWithBodyLimitVerifiesExactBytes(t *testing.T) {
	mw := deviceSignMW(60 * 1024)
	var gotSN string
	var gotBody []byte
	handler := mw.RequireDeviceSignWithBodyLimit(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotSN = deviceSNFrom(r.Context())
		gotBody = readBody(r)
		w.WriteHeader(http.StatusOK)
	}), 60*1024)

	frame := []byte{0xff, 0xd8, 0x00, 0x01, 0xff, 0xd9}
	req := httptest.NewRequest("POST", "/api/device/preview/frame", strings.NewReader(string(frame)))
	signDeviceRequest(req, frame)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
	if gotSN != "sn1" {
		t.Fatalf("sn = %q, want sn1", gotSN)
	}
	if string(gotBody) != string(frame) {
		t.Fatalf("body = %v, want %v", gotBody, frame)
	}
}

// TestRequireManagedDeviceRejectsNonManaged 验证 requireManagedDevice 拒绝未管理设备
// （返回统一格式 code=403），并支持 SN 取自签名上下文与路径参数两种来源。
func TestRequireManagedDeviceRejectsNonManaged(t *testing.T) {
	mw := &Middleware{GetManagedStatus: func(sn string) (bool, error) { return false, nil }}
	pass := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	})

	t.Run("sn from device-sign context", func(t *testing.T) {
		req := httptest.NewRequest("POST", "/api/device/preview/frame", nil)
		req = contextWithSN(req, "sn1")
		rec := httptest.NewRecorder()
		mw.RequireManagedDevice(pass).ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("status = %d, want 200 (统一格式 code 在 body 内)", rec.Code)
		}
		assertCode(t, rec, 403)
	})

	t.Run("sn from path value (preview ws)", func(t *testing.T) {
		req := httptest.NewRequest("GET", "/api/admin/devices/sn1/preview/ws", nil)
		req.SetPathValue("sn", "sn1")
		rec := httptest.NewRecorder()
		mw.RequireManagedDevice(pass).ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("status = %d, want 200 (统一格式 code 在 body 内)", rec.Code)
		}
		assertCode(t, rec, 403)
	})
}

// TestRequireManagedDeviceAllowsManaged 验证已管理设备（status==1）被放行。
func TestRequireManagedDeviceAllowsManaged(t *testing.T) {
	mw := &Middleware{GetManagedStatus: func(sn string) (bool, error) { return true, nil }}
	pass := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	})

	req := httptest.NewRequest("POST", "/api/device/preview/frame", nil)
	req = contextWithSN(req, "sn1")
	rec := httptest.NewRecorder()
	mw.RequireManagedDevice(pass).ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body=%s", rec.Code, rec.Body.String())
	}
}
