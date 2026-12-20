package preview

import (
	"testing"

	"github.com/gorilla/websocket"
)

func TestHubSubscribeUnsubscribeAndBroadcast(t *testing.T) {
	h := NewHub()
	c1, c2 := &websocket.Conn{}, &websocket.Conn{}
	s1, first1 := h.Subscribe("sn1", c1)
	s2, first2 := h.Subscribe("sn1", c2)
	if !first1 {
		t.Fatal("first subscriber must be flagged as first")
	}
	if first2 {
		t.Fatal("second subscriber must not be flagged as first")
	}
	if h.SubscriberCount("sn1") != 2 {
		t.Fatal("expected two subscribers")
	}
	h.Broadcast("sn1", []byte("frame"))
	if len(s1.send) != 1 || len(s2.send) != 1 {
		t.Fatal("expected frame queued for both subscribers")
	}
	h.Unsubscribe("sn1", s1)
	h.Unsubscribe("sn1", s2)
	if h.SubscriberCount("sn1") != 0 {
		t.Fatal("expected no subscribers")
	}
}

func TestHubBroadcastDropsOldestWhenFull(t *testing.T) {
	h := NewHub()
	s, _ := h.Subscribe("sn1", &websocket.Conn{})
	h.Broadcast("sn1", []byte("1"))
	h.Broadcast("sn1", []byte("2"))
	if len(s.send) != 1 {
		t.Fatalf("expected buffer to hold only newest frame, got %d", len(s.send))
	}
	got := <-s.send
	if string(got) != "2" {
		t.Fatalf("expected newest frame 2, got %q", got)
	}
}

func TestHubUnsubscribeReturnsTrueOnlyWhenEmpty(t *testing.T) {
	h := NewHub()
	s1, _ := h.Subscribe("sn1", &websocket.Conn{})
	s2, _ := h.Subscribe("sn1", &websocket.Conn{})
	if h.Unsubscribe("sn1", s1) {
		t.Fatal("expected false while one subscriber remains")
	}
	if !h.Unsubscribe("sn1", s2) {
		t.Fatal("expected true when no subscribers remain")
	}
}

func TestHubSubscriberCountUnknownSN(t *testing.T) {
	h := NewHub()
	if h.SubscriberCount("missing") != 0 {
		t.Fatal("expected 0 for unknown sn")
	}
}

// TestHubSubscribeIsFirstReacquiredAfterEmpty 验证：当某 SN 的订阅者全部退订后，
// 再次订阅会被重新判定为 first（isFirst 依赖锁内 len(set)==1，而非全局计数）。
func TestHubSubscribeIsFirstReacquiredAfterEmpty(t *testing.T) {
	h := NewHub()
	s1, first1 := h.Subscribe("sn1", &websocket.Conn{})
	if !first1 {
		t.Fatal("first subscriber must be flagged as first")
	}
	if !h.Unsubscribe("sn1", s1) {
		t.Fatal("expected true when no subscribers remain")
	}
	_, first2 := h.Subscribe("sn1", &websocket.Conn{})
	if !first2 {
		t.Fatal("subscribe after empty set must be flagged as first again")
	}
}

func TestHubBroadcastNoSubscribers(t *testing.T) {
	h := NewHub()
	h.Broadcast("sn1", []byte("frame")) // must not panic or block
	if h.SubscriberCount("sn1") != 0 {
		t.Fatal("broadcast should not create subscribers")
	}
}
