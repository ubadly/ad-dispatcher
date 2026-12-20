package api

import (
	"bytes"
	"context"
	"net/http"
	"net/http/httptest"
	"testing"

	"ad-dispatcher/backend/internal/preview"
)

// TestPreviewFrameRejectsOversize 验证超过 60KB 的帧上传返回 413，且不写入管理器。
func TestPreviewFrameRejectsOversize(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})
	body := bytes.Repeat([]byte("x"), 60*1024+1)

	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader(body))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", s.ID)
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()

	h := PreviewFrameHandlerForTest(m)
	h.ServeHTTP(rec, req)

	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("expected 413, got %d", rec.Code)
	}
	if _, ok := m.GetFrame("sn1"); ok {
		t.Fatalf("oversize frame must not be stored")
	}
}

// TestPreviewFrameRejectsUnknownSession 验证携带未知会话 ID 的帧上传返回 409。
func TestPreviewFrameRejectsUnknownSession(t *testing.T) {
	m := preview.NewManager()
	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte("jpeg")))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", "bad")
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()

	PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)

	if rec.Code != http.StatusConflict {
		t.Fatalf("expected 409, got %d", rec.Code)
	}
}

// TestPreviewFrameStoresAndBroadcasts 验证成功上传写入内存并仅在 SetFrame 成功后触发广播回调。
func TestPreviewFrameStoresAndBroadcasts(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})
	frame := []byte{0xff, 0xd8, 0xff, 0xd9}

	var gotSn string
	var gotFrame []byte
	h := NewPreviewHandler(m)
	h.Broadcast = func(sn string, f []byte) {
		gotSn = sn
		gotFrame = append([]byte(nil), f...)
	}

	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader(frame))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", s.ID)
	req = req.WithContext(context.WithValue(req.Context(), deviceSNKey{}, "sn1"))
	rec := httptest.NewRecorder()

	h.UploadFrame(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d; body=%s", rec.Code, rec.Body.String())
	}
	if gotSn != "sn1" {
		t.Fatalf("broadcast sn = %q, want sn1", gotSn)
	}
	if !bytes.Equal(gotFrame, frame) {
		t.Fatalf("broadcast frame = %v, want %v", gotFrame, frame)
	}
	stored, ok := m.GetFrame("sn1")
	if !ok || !bytes.Equal(stored, frame) {
		t.Fatalf("frame not stored in manager: ok=%v stored=%v", ok, stored)
	}
}

// TestPreviewFrameNilBroadcastSafe 验证未注入广播回调时成功上传不 panic。
func TestPreviewFrameNilBroadcastSafe(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})
	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte("jpeg")))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", s.ID)
	req = req.WithContext(context.WithValue(req.Context(), deviceSNKey{}, "sn1"))
	rec := httptest.NewRecorder()

	NewPreviewHandler(m).UploadFrame(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d; body=%s", rec.Code, rec.Body.String())
	}
}

// TestPreviewFrameRejectsWrongContentType 验证非 image/jpeg 的帧上传被拒绝。
func TestPreviewFrameRejectsWrongContentType(t *testing.T) {
	m := preview.NewManager()
	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte("png")))
	req.Header.Set("Content-Type", "image/png")
	req.Header.Set("X-Preview-Session", "s")
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()

	PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)

	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400, got %d", rec.Code)
	}
}

// TestPreviewFrameContentTypeStrictParse 验证 Content-Type 严格按媒体类型解析：
// image/jpegfoo、image/jpegx 等前缀相似但非 image/jpeg 的值被拒绝，
// 带合法参数的 image/jpeg; charset=binary 被接受。
func TestPreviewFrameContentTypeStrictParse(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})

	reject := []string{"image/jpegfoo", "image/jpegx", "image/jpe", "image/jpeg2", ""}
	for _, ct := range reject {
		req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte("jpeg")))
		req.Header.Set("Content-Type", ct)
		req.Header.Set("X-Preview-Session", s.ID)
		req.Header.Set("X-Device-Sn", "sn1")
		rec := httptest.NewRecorder()
		PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("content-type %q: expected 400, got %d", ct, rec.Code)
		}
	}

	// 带参数应放行。
	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte{0xff, 0xd8, 0xff, 0xd9}))
	req.Header.Set("Content-Type", "image/jpeg; charset=binary")
	req.Header.Set("X-Preview-Session", s.ID)
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()
	PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("content-type with params: expected 200, got %d; body=%s", rec.Code, rec.Body.String())
	}
}

// TestPreviewFrameRejectsEmptyBody 验证空（0 字节）JPEG body 被拒绝且不写入会话。
func TestPreviewFrameRejectsEmptyBody(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})
	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader(nil))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", s.ID)
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()

	PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)

	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400, got %d; body=%s", rec.Code, rec.Body.String())
	}
	if _, ok := m.GetFrame("sn1"); ok {
		t.Fatalf("empty frame must not be stored")
	}
}

// TestPreviewFrameRejectsUnmanagedDevice 验证设备状态校验注入时，未管理设备（status!=1）被拒绝。
func TestPreviewFrameRejectsUnmanagedDevice(t *testing.T) {
	m := preview.NewManager()
	s := m.StartSession("sn1", preview.StartOptions{})
	handler := PreviewFrameHandlerForTestWithManaged(m, func(sn string) bool { return false })

	req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte{0xff, 0xd8, 0xff, 0xd9}))
	req.Header.Set("Content-Type", "image/jpeg")
	req.Header.Set("X-Preview-Session", s.ID)
	req.Header.Set("X-Device-Sn", "sn1")
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("expected HTTP 200 with business code, got %d; body=%s", rec.Code, rec.Body.String())
	}
	assertCode(t, rec, 403)
	if _, ok := m.GetFrame("sn1"); ok {
		t.Fatalf("unmanaged device frame must not be stored")
	}
}
