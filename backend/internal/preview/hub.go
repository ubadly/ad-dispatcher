package preview

import (
	"sync"

	"github.com/gorilla/websocket"
)

// Subscriber 表示一个订阅了某设备屏幕预览流的连接。
// send 为容量 1 的帧缓冲，Broadcast 非阻塞地覆盖最旧帧。
type Subscriber struct {
	conn *websocket.Conn
	send chan []byte
}

// Messages 返回订阅者的帧缓冲通道，供上层写循环读取并写出到网络。
// 该通道由 Hub 写入、由调用方读取；调用方负责在连接关闭时停止读取。
func (s *Subscriber) Messages() <-chan []byte { return s.send }

// EnqueueFrame 非阻塞地把一帧写入订阅者缓冲；缓冲满时丢弃旧帧，保持最新画面优先。
func (s *Subscriber) EnqueueFrame(frame []byte) {
	if s == nil || len(frame) == 0 {
		return
	}
	select {
	case s.send <- frame:
	default:
		select {
		case <-s.send:
		default:
		}
		select {
		case s.send <- frame:
		default:
		}
	}
}

// Hub 管理按 SN 分组的订阅者集合。
// websocket.Conn 仅作为订阅者身份标识，不在此任务内读写任何网络数据。
type Hub struct {
	mu   sync.Mutex
	subs map[string]map[*Subscriber]struct{}
}

// NewHub 创建一个空 Hub。
func NewHub() *Hub {
	return &Hub{subs: make(map[string]map[*Subscriber]struct{})}
}

// Subscribe 为指定 SN 注册订阅者，返回订阅者及该订阅者是否为该 SN 的首个订阅者。
// isFirst 与订阅登记在同一把锁内判定，供调用方原子地决定是否启动预览会话，
// 避免先 Subscribe 再单独查询 SubscriberCount 造成的 TOCTOU 竞态。
func (h *Hub) Subscribe(sn string, conn *websocket.Conn) (*Subscriber, bool) {
	sub := &Subscriber{conn: conn, send: make(chan []byte, 1)}
	h.mu.Lock()
	defer h.mu.Unlock()
	set := h.subs[sn]
	if set == nil {
		set = make(map[*Subscriber]struct{})
		h.subs[sn] = set
	}
	set[sub] = struct{}{}
	return sub, len(set) == 1
}

// Unsubscribe 移除订阅者；当该 SN 已无任何订阅者时返回 true。
// 若订阅者不属于该 SN（例如该 SN 的订阅集合已被清理），仍清理空集合并返回 true。
func (h *Hub) Unsubscribe(sn string, sub *Subscriber) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	set, ok := h.subs[sn]
	if !ok {
		return true
	}
	if _, exists := set[sub]; !exists {
		if len(set) == 0 {
			delete(h.subs, sn)
		}
		return len(set) == 0
	}
	delete(set, sub)
	if len(set) == 0 {
		delete(h.subs, sn)
		return true
	}
	return false
}

// Broadcast 向指定 SN 的全部订阅者推送帧。
// 非阻塞：缓冲满时丢弃最旧帧并入队最新帧。
func (h *Hub) Broadcast(sn string, frame []byte) {
	h.mu.Lock()
	set := h.subs[sn]
	subs := make([]*Subscriber, 0, len(set))
	for s := range set {
		subs = append(subs, s)
	}
	h.mu.Unlock()

	for _, s := range subs {
		select {
		case s.send <- frame:
		default:
			select {
			case <-s.send:
			default:
			}
			select {
			case s.send <- frame:
			default:
			}
		}
	}
}

// SubscriberCount 返回指定 SN 的订阅者数量。
func (h *Hub) SubscriberCount(sn string) int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.subs[sn])
}
