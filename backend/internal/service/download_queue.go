package service

import (
	"sync"
	"time"
)

// DownloadQueue 素材下载排队：控制同时下载的设备数量（默认 1，严格串行）。
//
// 背景：策略发布后所有设备会同时拉取同一批视频素材，把出口带宽瞬间打满，
// 结果每台都下不完、全部失败。改为由后端发「下载令牌」：
// 同一时刻只有 limit 台设备在下载，其余设备排队等待，前一台下完释放后下一台才开始。
//
// 队列是**全局**的，不按策略隔离：出口带宽是共享资源，无论设备属于哪个策略，
// 都排在同一个队列里，保证任意时刻总下载并发不超过上限。
type DownloadQueue struct {
	mu      sync.Mutex
	limit   int                        // 并发下载设备数
	timeout time.Duration              // 单台占用令牌的最长时间，超时自动释放防止死锁
	active  map[string]time.Time       // sn -> 获取时间
	waiting []string                   // 排队 sn（FIFO，全局先到先得）
}

// NewDownloadQueue 创建下载队列。
func NewDownloadQueue(limit int, timeout time.Duration) *DownloadQueue {
	if limit <= 0 {
		limit = 1
	}
	if timeout <= 0 {
		timeout = 10 * time.Minute
	}
	return &DownloadQueue{
		limit:   limit,
		timeout: timeout,
		active:  map[string]time.Time{},
		waiting: []string{},
	}
}

// SetLimit 动态调整并发数（后台配置变更时调用）。
func (q *DownloadQueue) SetLimit(limit int) {
	if limit <= 0 {
		limit = 1
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	q.limit = limit
	// 调大并发后，把等待队列里的设备依次放行。
	q.promoteLocked()
}

// Acquire 申请下载令牌。返回是否获准、排队位置（1 起）、建议重试间隔（秒）。
func (q *DownloadQueue) Acquire(sn string) (allowed bool, position int, waitSeconds int) {
	q.mu.Lock()
	defer q.mu.Unlock()

	q.expireLocked()
	// 已持有令牌：直接放行并续期（重复调用幂等）。
	if _, ok := q.active[sn]; ok {
		q.active[sn] = time.Now()
		return true, 0, 0
	}
	// 有空位：放行。
	if len(q.active) < q.limit {
		q.removeWaitingLocked(sn)
		q.active[sn] = time.Now()
		return true, 0, 0
	}
	// 满员：入队（保持先到先得，不重复入队）。
	pos := q.enqueueLocked(sn)
	return false, pos, waitSecondsFor(pos)
}

// Release 释放令牌，并把下一台排队的设备放行。
func (q *DownloadQueue) Release(sn string) {
	q.mu.Lock()
	defer q.mu.Unlock()
	delete(q.active, sn)
	q.promoteLocked()
}

// ReleaseAll 设备离线/换策略时清理它占用的所有令牌（全局队列下等同 Release）。
func (q *DownloadQueue) ReleaseAll(sn string) {
	q.mu.Lock()
	defer q.mu.Unlock()
	delete(q.active, sn)
	q.removeWaitingLocked(sn)
	q.promoteLocked()
}

// Stats 返回全局下载状态（后台展示/排查用）。
func (q *DownloadQueue) Stats() (active int, waiting int) {
	q.mu.Lock()
	defer q.mu.Unlock()
	return len(q.active), len(q.waiting)
}

// ActiveDevices 返回当前正在下载的设备 SN（排查用）。
func (q *DownloadQueue) ActiveDevices() []string {
	q.mu.Lock()
	defer q.mu.Unlock()
	out := make([]string, 0, len(q.active))
	for sn := range q.active {
		out = append(out, sn)
	}
	return out
}

// promoteLocked 按顺序放行等待队列，直到并发数达到上限。
func (q *DownloadQueue) promoteLocked() {
	for len(q.active) < q.limit && len(q.waiting) > 0 {
		next := q.waiting[0]
		q.waiting = q.waiting[1:]
		// 已在下载中的设备不重复占位。
		if _, ok := q.active[next]; ok {
			continue
		}
		q.active[next] = time.Now()
	}
}

// expireLocked 清理超时占用（设备崩溃/断网时不会主动 Release）。
func (q *DownloadQueue) expireLocked() {
	now := time.Now()
	for sn, at := range q.active {
		if now.Sub(at) > q.timeout {
			delete(q.active, sn)
		}
	}
}

func (q *DownloadQueue) enqueueLocked(sn string) int {
	for i, s := range q.waiting {
		if s == sn {
			return i + 1
		}
	}
	q.waiting = append(q.waiting, sn)
	return len(q.waiting)
}

func (q *DownloadQueue) removeWaitingLocked(sn string) {
	for i, s := range q.waiting {
		if s == sn {
			q.waiting = append(q.waiting[:i], q.waiting[i+1:]...)
			return
		}
	}
}

// waitSecondsFor 按排队位置给出建议重试间隔（位置越靠后等得越久）。
// 排第一的设备轮询更密（5 秒），前一台下完能立刻接上，减少空等。
func waitSecondsFor(position int) int {
	if position <= 1 {
		return 5
	}
	// 粗略估算：每台平均 30 秒，最少 10 秒，最多 60 秒。
	sec := position * 30
	if sec < 10 {
		sec = 10
	}
	if sec > 60 {
		sec = 60
	}
	return sec
}
