import http from '../utils/http'

// 轮询单个指令回执；超时后返回 done=false，由调用方展示“使用上次数据”。
export async function pollAckUntilDone(msgID, timeoutMs = 3000, intervalMs = 250) {
  const deadline = Date.now() + timeoutMs
  const idle = { done: false, ok: false, error: '' }
  while (Date.now() < deadline) {
    try {
      const res = await http.get(`/api/admin/commands/${msgID}/ack`)
      const ack = res?.data || idle
      if (ack.done) return { done: !!ack.done, ok: !!ack.ok, error: ack.error || "" }
    } catch (e) {
      // 查询失败继续重试，最终由超时分支提示未响应。
    }
    await new Promise((resolve) => setTimeout(resolve, intervalMs))
  }
  return idle
}
