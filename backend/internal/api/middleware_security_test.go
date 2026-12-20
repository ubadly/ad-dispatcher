package api

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"ad-dispatcher/backend/internal/config"
)

func TestRequireAdminRejectsNonHS256AndWrongSubject(t *testing.T) {
	mw := &Middleware{Cfg: &config.Config{JWTSecret: "test-secret", DefaultAdmin: "admin"}}
	handler := mw.RequireAdmin(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))

	tests := []struct {
		name   string
		method jwt.SigningMethod
		sub    string
	}{
		{name: "hs384", method: jwt.SigningMethodHS384, sub: "admin"},
		{name: "wrong subject", method: jwt.SigningMethodHS256, sub: "attacker"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			token := jwt.NewWithClaims(tc.method, jwt.MapClaims{
				"sub": tc.sub,
				"iat": time.Now().Unix(),
				"exp": time.Now().Add(time.Hour).Unix(),
			})
			signed, err := token.SignedString([]byte("test-secret"))
			if err != nil {
				t.Fatal(err)
			}
			req := httptest.NewRequest(http.MethodGet, "/api/admin/devices", nil)
			req.Header.Set("Authorization", "Bearer "+signed)
			rec := httptest.NewRecorder()
			handler.ServeHTTP(rec, req)
			if rec.Code != http.StatusUnauthorized {
				t.Fatalf("status = %d, want 401", rec.Code)
			}
		})
	}
}
