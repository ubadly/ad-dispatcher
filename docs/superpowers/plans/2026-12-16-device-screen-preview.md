# Device Screen Preview Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an opt-in live app-screen preview to the Web remote-control dialog using MQTT start/stop signaling, compressed JPEG upload, in-memory latest-frame storage, and WebSocket push, without persisting image data.

**Architecture:** The backend manages preview sessions by device SN. The first WebSocket subscriber opens a session and sends `preview_start` over MQTT; the Android app captures the current app view tree as a small JPEG and uploads it via signed HTTP; the backend stores only the newest frame in memory and broadcasts it to WebSocket subscribers; closing the last subscriber sends `preview_stop` and clears memory. Video frames require switching Android video rendering from `SurfaceView` to `TextureView`.

**Tech Stack:** Go 1.22 + net/http + `gorilla/websocket` (already present), Android Java minSdk 19 + OkHttp 3.12 + MediaPlayer/TextureView, Vue3 + Element Plus + native WebSocket.

**Spec:** `docs/superpowers/specs/2026-12-16-device-screen-preview-design.md`

## Global Constraints

- Branch: `feature/device-screen-preview`; baseline commit `2f60818`.
- Android minSdkVersion = 19, Java, targetSdk 24.
- MQTT carries signaling only; image data must not go through MQTT.
- Image data must never be written to disk or database.
- Default frame interval: 1000ms.
- Default max width: 480.
- Default JPEG quality: 45.
- Frame upload hard limit: 60KB.
- `preview_stop` must stop Android capture and upload immediately.
- If the feature misbehaves, the entire branch can be discarded without affecting `mqtt-front-remote-cmd`.

## Review Focus

- **Dialog close while preview active:** last WebSocket disconnect must trigger `preview_stop` and clear in-memory frame; test in Task 3.
- **Oversized or non-JPEG upload:** backend must reject >60KB or invalid content type; test in Task 2.
- **Unmanaged/unknown device upload:** signed device endpoint must reject unknown or non-managed SN; test in Task 2.
- **Video not visible:** TextureView capture must include current video frame; manual verification in Task 5 and review checklist.
- **Preview left running after app background/destroy:** Android service/controller must stop capture on lifecycle teardown; unit test in Task 4.

---

### Task 1: Backend preview session registry and WebSocket hub

**Files:**
- Create: `backend/internal/preview/session.go`
- Create: `backend/internal/preview/hub.go`
- Test: `backend/internal/preview/session_test.go`
- Test: `backend/internal/preview/hub_test.go`

**Interfaces:**
- Consumes: no prior interfaces.
- Produces:
  - `type Session struct { SN string; ID string; IntervalMS int; MaxWidth int; Quality int; UpdatedAt time.Time; Frame []byte }`
  - `type Manager struct` with:
    - `StartSession(sn string, opts StartOptions) Session`
    - `StopSession(sn string) bool`
    - `GetFrame(sn string) ([]byte, bool)`
    - `SetFrame(sn, sessionID string, frame []byte) error`
    - `SessionCount() int`
  - `type StartOptions struct { IntervalMS int; MaxWidth int; Quality int }`
  - `type Hub struct` with:
    - `Subscribe(sn string, conn *websocket.Conn) *Subscriber`
    - `Unsubscribe(sn string, sub *Subscriber) bool`
    - `Broadcast(sn string, frame []byte)`
    - `SubscriberCount(sn string) int`

- [ ] **Step 1: Write failing manager tests**

```go
func TestManagerStartStopAndFrameReplacement(t *testing.T) {
    m := NewManager()
    s := m.StartSession("sn1", StartOptions{IntervalMS: 1000, MaxWidth: 480, Quality: 45})
    if s.ID == "" { t.Fatal("session id missing") }
    if err := m.SetFrame("sn1", s.ID, []byte("a")); err != nil { t.Fatal(err) }
    if err := m.SetFrame("sn1", s.ID, []byte("b")); err != nil { t.Fatal(err) }
    frame, ok := m.GetFrame("sn1")
    if !ok || string(frame) != "b" { t.Fatalf("expected latest frame b, got %q ok=%v", frame, ok) }
    if !m.StopSession("sn1") { t.Fatal("expected session stopped") }
    if _, ok := m.GetFrame("sn1"); ok { t.Fatal("frame should be cleared after stop") }
}

func TestManagerRejectsUnknownSessionFrame(t *testing.T) {
    m := NewManager()
    if err := m.SetFrame("sn1", "bad", []byte("x")); err == nil { t.Fatal("expected error") }
}
```

- [ ] **Step 2: Run manager tests and verify they fail**

Run: `cd backend && go test ./internal/preview -run TestManager -v`  
Expected: FAIL because package/types are missing.

- [ ] **Step 3: Implement `backend/internal/preview/session.go`**

Implement `Manager` with a `sync.Mutex` and maps keyed by SN. `StartSession` replaces any existing session and clears its frame. `StopSession` deletes session and frame. `SetFrame` requires matching non-empty session ID and enforces `maxFrameBytes = 60 * 1024`. Clamp `IntervalMS` to 250..5000, `MaxWidth` to 160..1280, `Quality` to 20..80 with defaults from the spec.

- [ ] **Step 4: Run manager tests and verify they pass**

Run: `cd backend && go test ./internal/preview -run TestManager -v`  
Expected: PASS.

- [ ] **Step 5: Write failing hub tests**

```go
func TestHubSubscribeUnsubscribeAndBroadcast(t *testing.T) {
    h := NewHub()
    c1, c2 := &websocket.Conn{}, &websocket.Conn{}
    s1 := h.Subscribe("sn1", c1)
    s2 := h.Subscribe("sn1", c2)
    if h.SubscriberCount("sn1") != 2 { t.Fatal("expected two subscribers") }
    h.Broadcast("sn1", []byte("frame"))
    if len(s1.send) != 1 || len(s2.send) != 1 { t.Fatal("expected frame queued for both subscribers") }
    h.Unsubscribe("sn1", s1)
    h.Unsubscribe("sn1", s2)
    if h.SubscriberCount("sn1") != 0 { t.Fatal("expected no subscribers") }
}
```

- [ ] **Step 6: Run hub tests and verify they fail**

Run: `cd backend && go test ./internal/preview -run TestHub -v`  
Expected: FAIL because hub is missing.

- [ ] **Step 7: Implement `backend/internal/preview/hub.go`**

Use `websocket.Conn` only as an identity key; `Subscriber` holds `send chan []byte` with buffer 1. `Broadcast` must be non-blocking: if a subscriber buffer is full, drop the old frame and enqueue the newest. `Unsubscribe` returns true when the SN has no subscribers left.

- [ ] **Step 8: Run preview package tests and verify they pass**

Run: `cd backend && go test ./internal/preview -v`  
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/internal/preview
git commit -m "feat: add in-memory preview session registry"
```

---

### Task 2: Device frame upload endpoint

**Files:**
- Create: `backend/internal/api/preview.go`
- Modify: `backend/internal/api/router.go:31-44`
- Test: `backend/internal/api/preview_test.go`

**Interfaces:**
- Consumes: `preview.Manager.SetFrame(sn, sessionID, frame)` from Task 1.
- Produces:
  - `POST /api/device/preview/frame` handler behind `RequireDeviceSign`.
  - Request headers:
    - `X-Preview-Session`
    - `Content-Type: image/jpeg`
  - Request body: raw JPEG bytes, max 60KB.
  - Response: standard `OK(...)`.

- [ ] **Step 1: Write failing oversized-frame test**

```go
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

    if rec.Code != http.StatusRequestEntityTooLarge { t.Fatalf("expected 413, got %d", rec.Code) }
}
```

- [ ] **Step 2: Run test and verify it fails**

Run: `cd backend && go test ./internal/api -run TestPreviewFrame -v`  
Expected: FAIL because handler/test helper missing.

- [ ] **Step 3: Implement preview upload handler**

Implement `NewPreviewHandler(manager *preview.Manager) *PreviewHandler` and test helper `PreviewFrameHandlerForTest(m *preview.Manager) http.Handler`. Handler reads at most `60*1024+1` bytes, rejects non-`image/jpeg`, empty session header, oversize body, and manager errors. It must not write any file. Device SN comes from `deviceSNFrom(ctx)`.

- [ ] **Step 4: Write failing wrong-session test**

```go
func TestPreviewFrameRejectsUnknownSession(t *testing.T) {
    m := preview.NewManager()
    req := httptest.NewRequest("POST", "/api/device/preview/frame", bytes.NewReader([]byte("jpeg")))
    req.Header.Set("Content-Type", "image/jpeg")
    req.Header.Set("X-Preview-Session", "bad")
    req.Header.Set("X-Device-Sn", "sn1")
    rec := httptest.NewRecorder()

    PreviewFrameHandlerForTest(m).ServeHTTP(rec, req)

    if rec.Code != http.StatusConflict { t.Fatalf("expected 409, got %d", rec.Code) }
}
```

- [ ] **Step 5: Run preview API tests and verify they pass**

Run: `cd backend && go test ./internal/api -run TestPreviewFrame -v`  
Expected: PASS.

- [ ] **Step 6: Register route in `router.go`**

Add `server.Preview` to `Server`, initialize it with the shared manager, and register:

```go
mux.Handle("POST /api/device/preview/frame", s.Mw.RequireDeviceSign(http.HandlerFunc(s.Preview.UploadFrame)))
```

- [ ] **Step 7: Run backend tests and verify they pass**

Run: `cd backend && go test ./...`  
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/internal/api backend/internal/preview
git commit -m "feat: add signed preview frame upload"
```

---

### Task 3: Admin WebSocket preview stream

**Files:**
- Create: `backend/internal/api/preview_ws.go`
- Modify: `backend/internal/api/router.go:45-90`
- Test: `backend/internal/api/preview_ws_test.go`

**Interfaces:**
- Consumes:
  - `preview.Manager.StartSession`
  - `preview.Manager.StopSession`
  - `preview.Hub.Subscribe`
  - `preview.Hub.Unsubscribe`
  - `App.SendCommand(ctx, sn, "preview_start"|"preview_stop", payload, admin, trace)`
- Produces:
  - `GET /api/admin/devices/{sn}/preview/ws` behind JWT admin middleware.
  - First subscriber starts session; last subscriber stops session.
  - Sends raw JPEG bytes as WebSocket binary messages.

- [ ] **Step 1: Write failing first/last subscriber test**

```go
func TestPreviewWSStartsOnFirstSubscriberAndStopsOnLast(t *testing.T) {
    m := preview.NewManager()
    h := preview.NewHub()
    started, stopped := 0, 0
    handler := PreviewWSHandlerForTest(m, h, func(action string) {
        if action == "start" { started++ } else { stopped++ }
    })

    server := httptest.NewServer(handler)
    defer server.Close()

    c1, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/sn1", nil)
    if err != nil { t.Fatal(err) }
    if started != 1 { t.Fatalf("expected one start, got %d", started) }

    c2, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/sn1", nil)
    if err != nil { t.Fatal(err) }
    if started != 1 { t.Fatal("second subscriber must not restart preview") }

    c1.Close(); c2.Close()
    waitUntil(t, func() bool { return stopped == 1 })
}
```

- [ ] **Step 2: Run test and verify it fails**

Run: `cd backend && go test ./internal/api -run TestPreviewWS -v`  
Expected: FAIL because handler is missing.

- [ ] **Step 3: Implement WebSocket handler**

Use `gorilla/websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }}` for dev; admin JWT is enforced by route middleware. Extract SN from path. On connect: subscribe, if first subscriber call `StartSession` and send `preview_start`. Start a writer goroutine reading from `Subscriber.send`. On disconnect: unsubscribe, if last call `StopSession`, clear frame, send `preview_stop`.

- [ ] **Step 4: Run WebSocket test and verify it passes**

Run: `cd backend && go test ./internal/api -run TestPreviewWS -v`  
Expected: PASS.

- [ ] **Step 5: Register route and server dependencies**

Add `server.PreviewHub` and `server.PreviewWS`, then register:

```go
mux.Handle("GET /api/admin/devices/{sn}/preview/ws", admin(http.HandlerFunc(s.PreviewWS.Serve)))
```

- [ ] **Step 6: Run full backend tests and verify they pass**

Run: `cd backend && go test ./...`  
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/internal/api
git commit -m "feat: stream preview frames over websocket"
```

---

### Task 4: Android preview controller and MQTT signaling

**Files:**
- Create: `android/app/src/main/java/com/addispatcher/tv/preview/PreviewController.java`
- Create: `android/app/src/main/java/com/addispatcher/tv/preview/PreviewCapture.java`
- Create: `android/app/src/main/java/com/addispatcher/tv/core/PreviewCommand.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/mqtt/MqttService.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/preview/PreviewControllerTest.java`
- Test: `android/app/src/test/java/com/addispatcher/tv/core/PreviewCommandTest.java`

**Interfaces:**
- Consumes:
  - `HttpClient` signing helpers from `com.addispatcher.tv.core.HttpClient`.
  - MQTT command payloads from `MqttService`.
- Produces:
  - `PreviewCommand.TYPE_START = "preview_start"`, `TYPE_STOP = "preview_stop"`, `TYPE_NOW = "capture_now"`.
  - `PreviewController.start(Config, sessionID, intervalMs, maxWidth, quality)`.
  - `PreviewController.stop()`.
  - `PreviewController.captureNow()`.
  - `PreviewCapture.capture(View root, int maxWidth, int quality)` returns `byte[]` JPEG.

- [ ] **Step 1: Write failing command parsing test**

```java
@Test public void parsesStartOptionsWithDefaults() {
    PreviewCommand.StartOptions o = PreviewCommand.parseStart(
        "{\"session_id\":\"s1\",\"interval_ms\":1000,\"max_width\":480,\"quality\":45}");
    assertEquals("s1", o.sessionId);
    assertEquals(1000, o.intervalMs);
    assertEquals(480, o.maxWidth);
    assertEquals(45, o.quality);
}
```

- [ ] **Step 2: Run test and verify it fails**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests com.addispatcher.tv.core.PreviewCommandTest`  
Expected: FAIL because class missing.

- [ ] **Step 3: Implement `PreviewCommand.java`**

Use Gson `JsonParser`, clamp values to backend defaults, and return defaults for missing/invalid fields. `parseStop` and `parseNow` return session ID string.

- [ ] **Step 4: Write failing controller lifecycle test**

```java
@Test public void stopCancelsPendingCaptures() {
    PreviewController c = new PreviewController();
    c.start("s1", 1000, 480, 45);
    c.stop();
    assertFalse(c.isRunning());
}
```

- [ ] **Step 5: Run test and verify it fails**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests com.addispatcher.tv.preview.PreviewControllerTest`  
Expected: FAIL because controller missing.

- [ ] **Step 6: Implement `PreviewController.java`**

Use a single-threaded `ScheduledExecutorService`. `start` stops any previous session, then schedules capture at `intervalMs`. `stop` shuts down immediately, clears session ID, and must be idempotent. `captureNow` is ignored when stopped. Actual upload is injected as an interface so unit tests do not perform network calls.

- [ ] **Step 7: Write `PreviewCapture.java`**

Create a Bitmap of the root view width/height, scale to `maxWidth`, draw root view into canvas, compress to JPEG with `quality`, enforce 60KB by lowering quality down to 20 and finally scaling width down to 320. Never write files.

- [ ] **Step 8: Wire MQTT commands**

In `MqttService.handleMessage`, add branches for `preview_start`, `preview_stop`, `capture_now`. On UI thread, call `PreviewController` singleton. Do not ACK preview commands.

- [ ] **Step 9: Run Android tests and verify they pass**

Run: `cd android && ./gradlew :app:testDebugUnitTest`  
Expected: PASS.

- [ ] **Step 10: Commit**

```bash
git add android/app/src/main/java android/app/src/test/java
git commit -m "feat: add android preview capture controller"
```

---

### Task 5: Android upload and TextureView video rendering

**Files:**
- Modify: `android/app/src/main/java/com/addispatcher/tv/core/HttpClient.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/player/Player.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/MainActivity.java`
- Modify: `android/app/src/main/java/com/addispatcher/tv/SettingsActivity.java`
- Test: manual checklist in `docs/superpowers/specs/2026-12-16-device-screen-preview-design.md`

**Interfaces:**
- Consumes: `PreviewCapture.capture(root, maxWidth, quality)` and `PreviewController`.
- Produces:
  - `HttpClient.uploadJpeg(url, sn, sessionID, byte[] jpeg)` using HMAC device signing.
  - Current Activity root view passed into `PreviewController` for capture.

- [ ] **Step 1: Add signed JPEG upload helper**

Add `public static String uploadJpeg(String url, String sn, String sessionID, byte[] jpeg) throws IOException`. Sign using path `/api/device/preview/frame`, method `POST`, and `sha256Hex` of the raw JPEG bytes. Set headers `X-Device-Sn`, `X-Device-Timestamp`, `X-Device-Sign`, `X-Preview-Session`, `Content-Type: image/jpeg`.

- [ ] **Step 2: Wire capture upload**

Implement the `PreviewController` upload callback using `HttpClient.uploadJpeg(Config.baseUrl + "/api/device/preview/frame", SnGenerator.get(ctx), sessionID, jpeg)`. Ignore upload failures except logging.

- [ ] **Step 3: Hook Activity lifecycle**

In `MainActivity` and `SettingsActivity`:
- `onResume`: register root view with `PreviewController` if running.
- `onPause`: unregister root view and call `PreviewController.stop()` if the app has no resumed activities.

- [ ] **Step 4: Switch video to TextureView**

In `Player.playVideo`, replace `SurfaceView` with `TextureView`. Replace `SurfaceHolder.Callback` with `TextureView.SurfaceTextureListener`. Replace `mp.setDisplay(holder)` with `mp.setSurface(new Surface(surfaceTexture))`. Keep the existing generation guard, prepared/bound guards, scale config logic, error handling, and looping behavior.

- [ ] **Step 5: Build and run Android verification**

Run: `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease`  
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Manual regression checklist**

Verify:
1. Image asset displays.
2. Web asset displays.
3. Video plays and advances.
4. Video ratio modes still work.
5. Strategy switch during video works.
6. Screen off/on restores video.
7. Preview captures actual video frame.

- [ ] **Step 7: Commit**

```bash
git add android
git commit -m "feat: capture app frames and upload preview jpeg"
```

---

### Task 6: Web remote dialog preview UI

**Files:**
- Modify: `web-admin/src/views/Devices.vue`
- Create: `web-admin/src/utils/useDevicePreview.js`
- Test: manual browser verification

**Interfaces:**
- Consumes: `GET /api/admin/devices/{sn}/preview/ws` from Task 3.
- Produces:
  - `useDevicePreview(sn)` composable with `start()`, `stop()`, `frameUrl`, `status`.
  - Preview area inside remote dialog.

- [ ] **Step 1: Implement composable**

Create a native `WebSocket` connection. On `message`, create Blob from `event.data`, revoke previous object URL, update `frameUrl`. On `close`, set status to `disconnected`. `stop()` closes socket and revokes object URL.

- [ ] **Step 2: Add preview UI to remote dialog**

Render above the remote pad:

```text
设备：名称（SN）
[实时预览图片 / 连接状态]
```

Open preview when `openRemote(row)` runs. Stop preview when dialog closes or component unmounts.

- [ ] **Step 3: Trigger capture after remote key**

After successful `sendRemoteKey(key)`, optionally call a lightweight endpoint or rely on app `capture_now` sent with the MQTT command from backend. If added, use existing `POST /api/admin/devices/{id}/cmd` payload extension; do not add a second UI action.

- [ ] **Step 4: Build Web and verify**

Run: `cd web-admin && npm run build`  
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add web-admin
git commit -m "feat: show live device preview in remote dialog"
```

---

### Task 7: End-to-end deployment verification on branch

**Files:** none

- [ ] **Step 1: Build all artifacts**

```bash
cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease
cd ../backend && go test ./...
cd ../web-admin && npm run build
```

Expected: all commands succeed.

- [ ] **Step 2: Deploy branch manually**

Use WSL + Docker:

```bash
cd /mnt/d/work/abell-ab-dispatcher/compose
docker compose up -d --build
docker compose ps
```

- [ ] **Step 3: Verify preview flow**

1. Login Web.
2. Open device remote dialog.
3. Confirm App starts capturing.
4. Confirm Web shows live JPEG.
5. Press remote buttons; image updates immediately.
6. Close dialog.
7. Confirm capture stops on device.
8. Confirm no image files were written on backend.

- [ ] **Step 4: Decide merge or discard**

If all checks pass, merge `feature/device-screen-preview` into `mqtt-front-remote-cmd` or open PR. If not, discard:

```bash
git checkout mqtt-front-remote-cmd
git branch -D feature/device-screen-preview
```
