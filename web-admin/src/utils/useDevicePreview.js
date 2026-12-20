import { ref, shallowRef, unref, onMounted, onBeforeUnmount } from 'vue'

/**
 * 设备屏幕实时预览 composable。
 *
 * WebSocket 断开时，只要预览仍处于开启状态就自动重连；用户主动 stop() 时不重连。
 * 后端帧以原始 JPEG 二进制消息推送，上一帧 object URL 会及时释放。
 */
export function useDevicePreview(sn) {
  const frameUrl = shallowRef('')
  const status = ref('idle') // idle | connecting | connected | disconnected | error

  let ws = null
  let wsSn = ''
  let objectURL = ''
  let reconnectTimer = null
  let reconnectWanted = false
  let reconnectAttempt = 0

  function revoke() {
    if (objectURL) {
      URL.revokeObjectURL(objectURL)
      objectURL = ''
      frameUrl.value = ''
    }
  }

  function clearReconnectTimer() {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer)
      reconnectTimer = null
    }
  }

  function buildURL(targetSn) {
    const token = localStorage.getItem('token') || ''
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    const host = window.location.host
    return `${proto}//${host}/api/admin/devices/${encodeURIComponent(targetSn)}/preview/ws?token=${encodeURIComponent(token)}`
  }

  function scheduleReconnect() {
    if (!reconnectWanted || reconnectTimer) return
    const targetSn = unref(sn)
    if (!targetSn) return
    const delay = Math.min(8000, 1000 * (2 ** Math.min(reconnectAttempt, 3)))
    reconnectAttempt += 1
    status.value = 'connecting'
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null
      if (reconnectWanted) connect(targetSn)
    }, delay)
  }

  function connect(targetSn) {
    if (!reconnectWanted) return
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
      if (wsSn === targetSn) return
      stopSocket()
    }
    status.value = 'connecting'
    let socket
    try {
      socket = new WebSocket(buildURL(targetSn))
    } catch (e) {
      status.value = 'error'
      scheduleReconnect()
      return
    }
    ws = socket
    wsSn = targetSn
    socket.binaryType = 'blob'

    socket.onopen = () => {
      if (ws !== socket) return
      reconnectAttempt = 0
      status.value = 'connected'
    }
    socket.onmessage = (event) => {
      if (ws !== socket) return
      const data = event.data
      if (!(data instanceof Blob)) return
      const blob = new Blob([data], { type: 'image/jpeg' })
      const url = URL.createObjectURL(blob)
      if (objectURL) URL.revokeObjectURL(objectURL)
      objectURL = url
      frameUrl.value = url
      status.value = 'connected'
    }
    socket.onclose = () => {
      if (ws !== socket) return
      ws = null
      wsSn = ''
      if (reconnectWanted) {
        status.value = 'disconnected'
        scheduleReconnect()
      } else {
        status.value = 'idle'
      }
    }
    socket.onerror = () => {
      if (ws !== socket) return
      status.value = 'error'
      // 某些浏览器只触发 error，不立即触发 close；主动关闭让 onclose 统一调度重连。
      try { socket.close() } catch (e) { /* ignore */ }
    }
  }

  function start() {
    const nextSn = unref(sn)
    if (!nextSn) return
    reconnectWanted = true
    clearReconnectTimer()
    reconnectAttempt = 0
    connect(nextSn)
  }

  function stopSocket() {
    const socket = ws
    ws = null
    wsSn = ''
    if (!socket) return
    try {
      socket.onclose = null
      socket.onerror = null
      socket.onmessage = null
      socket.onopen = null
      socket.close()
    } catch (e) {
      /* ignore */
    }
  }

  function stop() {
    reconnectWanted = false
    clearReconnectTimer()
    reconnectAttempt = 0
    stopSocket()
    revoke()
    status.value = 'idle'
  }

  function onVisibilityChange() {
    if (!reconnectWanted || document.visibilityState !== 'visible') return
    const ready = ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)
    if (!ready) {
      clearReconnectTimer()
      reconnectAttempt = 0
      connect(unref(sn))
    }
  }

  onMounted(() => document.addEventListener('visibilitychange', onVisibilityChange))
  onBeforeUnmount(() => {
    document.removeEventListener('visibilitychange', onVisibilityChange)
    stop()
  })

  return { start, stop, frameUrl, status }
}
