package service

import (
	"sync"
	"testing"
	"time"
)

// TestCommandAckRegistryLifecycle 验证 msg_id 注册、未注册查询与到期失效。
func TestCommandAckRegistryLifecycle(t *testing.T) {
	r := NewCommandAckRegistry()
	r.Register("m1", time.Now().Add(time.Hour))
	if got, ok := r.Get("m1"); !ok || got.Done {
		t.Fatalf("registered ack = %+v, ok=%v; want pending", got, ok)
	}
	if _, ok := r.Get("missing"); ok {
		t.Fatalf("unregistered msg_id should not be found")
	}
	r.Register("expired", time.Now().Add(-time.Second))
	if _, ok := r.Get("expired"); ok {
		t.Fatalf("expired msg_id should be ignored")
	}
}

// TestCommandAckRegistryComplete 验证回执会把等待项标记为已完成并保留成功结果与错误说明。
func TestCommandAckRegistryComplete(t *testing.T) {
	r := NewCommandAckRegistry()
	r.Register("m2", time.Now().Add(time.Hour))
	r.Complete("m2", false, "status upload failed")
	got, ok := r.Get("m2")
	if !ok || !got.Done || got.OK || got.Error != "status upload failed" {
		t.Fatalf("completed ack = %+v, ok=%v", got, ok)
	}
}

func TestCommandAckRegistryConcurrent(t *testing.T) {
	r := NewCommandAckRegistry()
	r.Register("m3", time.Now().Add(time.Hour))
	var wg sync.WaitGroup
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r.Get("m3")
		}()
	}
	wg.Wait()
	if _, ok := r.Get("m3"); !ok {
		t.Fatalf("ack should survive concurrent reads")
	}
}
