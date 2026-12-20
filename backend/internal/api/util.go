package api

import (
	"bytes"
	"context"
	"io"
	"net/http"
)

// contextBackground 返回后台 context（无请求上下文的内部查询）。
func contextBackground() context.Context { return context.Background() }

// readBody 读取请求体并还原（供签名校验后 handler 复用）。
func readBody(r *http.Request) []byte {
	if r.Body == nil {
		return nil
	}
	b, err := io.ReadAll(r.Body)
	if err != nil {
		return nil
	}
	r.Body = io.NopCloser(bytes.NewReader(b))
	return b
}

// readBodyLimited 读取请求体并还原，最多读取 limit+1 字节；多读的 1 字节用于判定超限。
// 未超限时返回的 body 为完整原始字节（可安全用于 HMAC 签名校验），exceeded=false；
// 超限时 exceeded=true，调用方应直接拒绝，body 内容不应用于签名。
func readBodyLimited(r *http.Request, limit int64) (body []byte, exceeded bool) {
	if r.Body == nil {
		return nil, false
	}
	b, err := io.ReadAll(io.LimitReader(r.Body, limit+1))
	if err != nil {
		return nil, false
	}
	r.Body = io.NopCloser(bytes.NewReader(b))
	return b, int64(len(b)) > limit
}
