package api

import (
	"context"
	"encoding/json"
	"net/http"
)

// JSON 写统一返回格式。
func JSON(w http.ResponseWriter, status int, code int, msg string, data any, traceID string) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"code":     code,
		"msg":      msg,
		"data":     data,
		"trace_id": traceID,
	})
}

// OK 成功响应（HTTP 200）。
func OK(w http.ResponseWriter, data any, traceID string) {
	JSON(w, http.StatusOK, 200, "ok", data, traceID)
}

// Fail 业务失败（HTTP 200 但 code 非 200，遵循统一返回格式约定）。
func Fail(w http.ResponseWriter, code int, msg string, traceID string) {
	JSON(w, http.StatusOK, code, msg, nil, traceID)
}

// FailData 业务失败且携带数据（HTTP 200 + code 非 200 + data）。
func FailData(w http.ResponseWriter, code int, msg string, data any, traceID string) {
	JSON(w, http.StatusOK, code, msg, data, traceID)
}

// BadRequest 参数错误（HTTP 400）。
func BadRequest(w http.ResponseWriter, msg string, traceID string) {
	JSON(w, http.StatusBadRequest, 400, msg, nil, traceID)
}

// Unauthorized 未鉴权（HTTP 401）。
func Unauthorized(w http.ResponseWriter, msg string, traceID string) {
	JSON(w, http.StatusUnauthorized, 401, msg, nil, traceID)
}

// ServerError 服务错误（HTTP 500）。
func ServerError(w http.ResponseWriter, msg string, traceID string) {
	JSON(w, http.StatusInternalServerError, 500, msg, nil, traceID)
}

// traceFrom 从 context 取 trace_id。
func traceFrom(ctx context.Context) string {
	if v, ok := ctx.Value(traceKey{}).(string); ok {
		return v
	}
	return ""
}

type traceKey struct{}
