/**
 * 分片上传（支持断点续传）。
 *
 * 流程：init（拿 upload_id 与已传偏移）→ 逐片 PUT → complete（合并校验入库）。
 * 上传进度与 upload_id 记录在 localStorage：页面刷新、浏览器崩溃、网络中断后
 * 重新选择同一个文件，会自动从断点继续，而不是从头再传。
 */

const CHUNK_SIZE = 4 * 1024 * 1024 // 每片 4MB
const STORAGE_KEY = 'ad_upload_sessions'
// 会话保留 24 小时，与服务端临时文件 TTL 一致。
const SESSION_TTL = 24 * 3600 * 1000

function loadSessions() {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}')
  } catch {
    return {}
  }
}

function saveSessions(sessions) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(sessions))
  } catch {
    /* 配额满等情况忽略：仅失去断点续传能力 */
  }
}

// 会话 key：文件名 + 大小 + 最后修改时间，用于识别"同一个文件"。
function sessionKey(file) {
  return `${file.name}|${file.size}|${file.lastModified || 0}`
}

function getSession(file) {
  const sessions = loadSessions()
  const s = sessions[sessionKey(file)]
  if (!s) return null
  if (Date.now() - s.at > SESSION_TTL) {
    delete sessions[sessionKey(file)]
    saveSessions(sessions)
    return null
  }
  return s
}

function setSession(file, data) {
  const sessions = loadSessions()
  const key = sessionKey(file)
  if (!data) delete sessions[key]
  else sessions[key] = { ...data, at: Date.now() }
  // 清理过期会话。
  for (const k of Object.keys(sessions)) {
    if (Date.now() - sessions[k].at > SESSION_TTL) delete sessions[k]
  }
  saveSessions(sessions)
}

/**
 * 分片上传一个文件。
 * @param {object} http axios 实例
 * @param {File} file 文件
 * @param {object} opts { type, name, remark, onProgress(percent, loaded, total), signal }
 * @returns {Promise<object>} 后端 complete 的返回数据
 */
export async function uploadFileResumable(http, file, opts = {}) {
  const { onProgress, signal } = opts
  // 1. 初始化 / 恢复会话。
  let session = getSession(file)
  let init
  try {
    init = await http.post(
      '/api/admin/assets/upload/init',
      {
        upload_id: session?.uploadId || '',
        filename: file.name,
        size: file.size,
        type: opts.type || 0,
        name: opts.name || '',
        remark: opts.remark || ''
      },
      { timeout: 0, skipErrorToast: true }
    )
  } catch (e) {
    // 会话失效（服务端已清理）：清掉本地记录，重新初始化一次。
    setSession(file, null)
    init = await http.post(
      '/api/admin/assets/upload/init',
      { filename: file.name, size: file.size, type: opts.type || 0, name: opts.name || '', remark: opts.remark || '' },
      { timeout: 0, skipErrorToast: true }
    )
  }
  const uploadId = init.data.upload_id
  let offset = Number(init.data.offset) || 0
  setSession(file, { uploadId, offset })

  // 2. 逐片上传。
  while (offset < file.size) {
    if (signal?.aborted) throw new Error('上传已取消')
    const end = Math.min(offset + CHUNK_SIZE, file.size)
    const chunk = file.slice(offset, end)
    let res
    try {
      res = await http.put(`/api/admin/assets/upload/${uploadId}`, chunk, {
        headers: {
          'Content-Type': 'application/octet-stream',
          'X-Upload-Offset': String(offset)
        },
        timeout: 0,
        skipErrorToast: true,
        signal,
        onUploadProgress: (e) => {
          // 分片内的进度：已传字节 = 断点 + 当前分片已传。
          const total = e.total && e.total > 0 ? e.total : chunk.size
          const loaded = offset + (e.loaded || 0)
          const percent = file.size > 0 ? Math.min(99, Math.round((loaded / file.size) * 100)) : 0
          if (onProgress) onProgress(percent, loaded, file.size, total)
        }
      })
    } catch (e) {
      // 偏移不匹配（服务端有更完整的进度）：用服务端返回的偏移重同步后继续。
      const serverOffset = e?.data?.offset
      if (e?.code === 409 && typeof serverOffset === 'number') {
        offset = serverOffset
        setSession(file, { uploadId, offset })
        continue
      }
      throw e
    }
    offset = Number(res.data.offset) || end
    setSession(file, { uploadId, offset })
    if (onProgress) onProgress(Math.min(99, Math.round((offset / file.size) * 100)), offset, file.size)
  }

  // 3. 合并完成。
  const done = await http.post(
    `/api/admin/assets/upload/${uploadId}/complete`,
    { name: opts.name || '', type: opts.type || 0, remark: opts.remark || '' },
    { timeout: 0, skipErrorToast: true }
  )
  setSession(file, null)
  if (onProgress) onProgress(100, file.size, file.size)
  return done.data
}

/** 放弃某文件的上传会话（同时删除服务端临时文件）。 */
export async function abortUpload(http, file) {
  const session = getSession(file)
  setSession(file, null)
  if (!session?.uploadId) return
  try {
    await http.delete(`/api/admin/assets/upload/${session.uploadId}`, { skipErrorToast: true })
  } catch {
    /* 忽略：服务端会按 TTL 清理 */
  }
}

/** 查询某文件是否有未完成的上传（用于提示"可断点续传"）。 */
export function hasPendingUpload(file) {
  const s = getSession(file)
  return !!(s && s.uploadId && s.offset > 0)
}
