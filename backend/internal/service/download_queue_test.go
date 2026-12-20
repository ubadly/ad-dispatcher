package service

import (
	"testing"
	"time"
)

// TestDownloadQueueSerial 验证严格串行：limit=1 时同一时刻只有一台设备获准。
func TestDownloadQueueSerial(t *testing.T) {
	q := NewDownloadQueue(1, time.Minute)

	ok1, _, _ := q.Acquire("sn1")
	if !ok1 {
		t.Fatalf("first device should be allowed")
	}
	ok2, pos2, wait2 := q.Acquire("sn2")
	if ok2 {
		t.Fatalf("second device should wait while first is downloading")
	}
	if pos2 != 1 {
		t.Fatalf("second device position = %d, want 1", pos2)
	}
	if wait2 != 5 {
		t.Fatalf("first in queue should retry in 5s, got %d", wait2)
	}
	// 重复申请不重复入队。
	_, pos2b, _ := q.Acquire("sn2")
	if pos2b != 1 {
		t.Fatalf("re-acquire should keep position 1, got %d", pos2b)
	}

	// 第一台释放后，第二台应被放行。
	q.Release("sn1")
	ok2b, _, _ := q.Acquire("sn2")
	if !ok2b {
		t.Fatalf("second device should be allowed after first released")
	}
}

// TestDownloadQueueLimit2 验证并发数为 2 时两台同时下载。
func TestDownloadQueueLimit2(t *testing.T) {
	q := NewDownloadQueue(2, time.Minute)
	if ok, _, _ := q.Acquire("sn1"); !ok {
		t.Fatalf("sn1 should be allowed")
	}
	if ok, _, _ := q.Acquire("sn2"); !ok {
		t.Fatalf("sn2 should be allowed with limit=2")
	}
	ok, pos, _ := q.Acquire("sn3")
	if ok {
		t.Fatalf("sn3 should wait when 2 devices are downloading")
	}
	if pos != 1 {
		t.Fatalf("sn3 position = %d, want 1", pos)
	}
}

// TestDownloadQueueGlobal 全局队列：不同策略的设备也共用同一队列，互不插队。
func TestDownloadQueueGlobal(t *testing.T) {
	q := NewDownloadQueue(1, time.Minute)
	if ok, _, _ := q.Acquire("sn-plan-a"); !ok {
		t.Fatalf("sn-plan-a should be allowed")
	}
	// 另一个策略的设备也必须排队（带宽是全局共享的）。
	if ok, _, _ := q.Acquire("sn-plan-b"); ok {
		t.Fatalf("device from another plan must also wait (global queue)")
	}
	q.Release("sn-plan-a")
	if ok, _, _ := q.Acquire("sn-plan-b"); !ok {
		t.Fatalf("sn-plan-b should be allowed after sn-plan-a released")
	}
}

// TestDownloadQueueExpire 占用超时后自动释放，避免设备崩溃卡住队列。
func TestDownloadQueueExpire(t *testing.T) {
	q := NewDownloadQueue(1, 10*time.Millisecond)
	if ok, _, _ := q.Acquire("sn1"); !ok {
		t.Fatalf("sn1 should be allowed")
	}
	time.Sleep(30 * time.Millisecond)
	if ok, _, _ := q.Acquire("sn2"); !ok {
		t.Fatalf("expired lease should be released automatically")
	}
}

// TestDownloadQueueReleaseAll 设备离线时清理占用并放行下一台。
func TestDownloadQueueReleaseAll(t *testing.T) {
	q := NewDownloadQueue(1, time.Minute)
	if ok, _, _ := q.Acquire("sn1"); !ok {
		t.Fatalf("sn1 should be allowed")
	}
	q.ReleaseAll("sn1")
	if ok, _, _ := q.Acquire("sn2"); !ok {
		t.Fatalf("sn2 should be allowed after ReleaseAll")
	}
}

// TestDownloadQueueSetLimit 调大并发后等待队列依次放行。
func TestDownloadQueueSetLimit(t *testing.T) {
	q := NewDownloadQueue(1, time.Minute)
	q.Acquire("sn1")
	q.Acquire("sn2")
	q.Acquire("sn3")
	active, waiting := q.Stats()
	if active != 1 || waiting != 2 {
		t.Fatalf("stats = (%d,%d), want (1,2)", active, waiting)
	}
	q.SetLimit(3)
	active, waiting = q.Stats()
	if active != 3 || waiting != 0 {
		t.Fatalf("after SetLimit stats = (%d,%d), want (3,0)", active, waiting)
	}
}
