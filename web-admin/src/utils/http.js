import axios from 'axios'
import { ElMessage } from 'element-plus'
import router from '../router'

const http = axios.create({ baseURL: '/', timeout: 15000 })

// 请求拦截：注入 JWT。
http.interceptors.request.use((config) => {
  const token = localStorage.getItem('token')
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

// 响应拦截：统一处理 code / 401。
http.interceptors.response.use(
  (res) => {
    const data = res.data
    if (data && typeof data.code !== 'undefined') {
      if (data.code === 200) {
        // 空结果兜底：Go 的 nil 切片会被序列化成 null，直接用于表格 / .find() 会抛错。
        // 这里统一成空数组，避免各页面各自判空。
        if (data.data && Array.isArray(data.data) === false && data.data.list === null) {
          data.data.list = []
        }
        return data
      }
      if (data.code === 401) {
        localStorage.removeItem('token')
        ElMessage.error(data.msg || '登录已过期')
        router.push('/login')
        return Promise.reject(new Error(data.msg))
      }
      const err = new Error(data.msg || '请求失败')
      err.data = data.data
      err.code = data.code
      // 请求可传 skipErrorToast: true 自行处理错误提示（如上传队列逐文件提示）。
      if (!res.config?.skipErrorToast) ElMessage.error(data.msg || '请求失败')
      return Promise.reject(err)
    }
    return data
  },
  (err) => {
    if (err.response && err.response.status === 401) {
      localStorage.removeItem('token')
      router.push('/login')
    }
    // 超时单独提示，避免大文件上传/慢网络被笼统报成「网络错误」。
    // 请求可传 skipErrorToast: true 自行处理错误提示（如上传队列逐文件提示）。
    let msg = err.response?.data?.msg
    if (!msg) {
      if (err.code === 'ECONNABORTED' || /timeout/i.test(err.message || '')) {
        msg = '请求超时，请检查网络后重试'
      } else if (!err.response) {
        msg = '网络错误：无法连接服务器'
      } else {
        msg = `请求失败（HTTP ${err.response.status}）`
      }
    }
    if (!err.config?.skipErrorToast) ElMessage.error(msg)
    return Promise.reject(err)
  }
)

export default http
