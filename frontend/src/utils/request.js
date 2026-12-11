import axios from 'axios'
import { ElMessage } from 'element-plus'
import { CODE, sectionHint } from './constants'
import { getToken, getRefreshToken, saveSession, clearSession } from './token'

// 数据模式：real（默认，只走真实接口，失败即报错）/ auto（真实优先、失败降级演示数据并亮角标）/ mock（仅演示）
// 默认从 auto 收紧为 real（qa 第十一轮 U-03）：auto 会在后端全挂时用演示数据把页面填满，
// 「页面有数」掩盖「后端一个都没通」，任何人都无法从界面上判断数据真假。
// 需要无后端演示时显式设 VITE_DATA_MODE=auto 或 mock。
export const DATA_MODE = import.meta.env.VITE_DATA_MODE || 'real'

const service = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  timeout: 20000, // NL2SQL 端到端 ≤15s（裁决 Q-A），留 5s 余量
  headers: { 'Content-Type': 'application/json;charset=utf-8' }
})

/*
 * 场景不由前端按路由推断。
 *
 * 前端三个场景共用同一批路由（只有 student/graph 一个路径），路由前缀无法
 * 表达「这是医护端页面」；按前缀注入只会把 admin 的全局场景（例如 enterprise）
 * 覆盖成 campus，反而让页面查错域。
 *
 * 正确的两段式在服务端：
 *  - 普通账号：网关注入账号绑定的场景，客户端无法越权；
 *  - 管理员：跟随「当前激活场景」（场景与跨场景页切换即改全局），
 *    不需要前端声明。
 */
// —— 请求拦截：注入 JWT 与 TraceId（§0.4 请求头）——
service.interceptors.request.use(
  (config) => {
    const token = getToken()
    if (token) config.headers.Authorization = `Bearer ${token}`
    config.headers['X-Trace-Id'] = genTraceId()
    return config
  },
  (error) => Promise.reject(error)
)

// —— 刷新令牌：并发请求只刷新一次（§1.3 refreshToken 一次性轮换）——
let refreshing = null
function refreshToken() {
  if (refreshing) return refreshing
  const rt = getRefreshToken()
  if (!rt) return Promise.reject(new Error('no refresh token'))
  refreshing = axios
    .post(`${service.defaults.baseURL}/auth/refresh`, { refreshToken: rt })
    .then((res) => {
      const body = res.data || {}
      if (body.code !== CODE.OK || !body.data) throw new Error(body.message || 'refresh failed')
      saveSession(body.data)
      return body.data.token
    })
    .finally(() => {
      refreshing = null
    })
  return refreshing
}

// —— 响应拦截：统一拆包 + 错误码分段提示（§0.5）——
service.interceptors.response.use(
  async (response) => {
    const body = response.data
    // 二进制流（导出/文件）直接返回
    if (body instanceof Blob) return body
    if (!body || typeof body.code === 'undefined') return body

    if (body.code === CODE.OK) return body.data

    // Token 过期 / 失效：尝试刷新一次，失败则登出
    if (body.code === CODE.TOKEN_EXPIRED || body.code === CODE.TOKEN_REVOKED) {
      const original = response.config
      if (!original._retried) {
        original._retried = true
        try {
          const newToken = await refreshToken()
          original.headers.Authorization = `Bearer ${newToken}`
          return service(original)
        } catch {
          forceLogin('登录状态已过期，请重新登录')
          return Promise.reject(normalizeError(body))
        }
      }
      forceLogin('登录状态已过期，请重新登录')
      return Promise.reject(normalizeError(body))
    }

    if (body.code === CODE.UNAUTHORIZED) {
      forceLogin('请先登录')
      return Promise.reject(normalizeError(body))
    }

    // 其余错误：一码一提示
    // silent：页面自己有四态承载时（例如租户守卫的令牌无效态），气泡会和页面提示说同一件事，
    // 而且气泡 3 秒就走、页面提示还在，读的人会以为状态变了。由页面独占提示更清楚。
    const err = normalizeError(body)
    if (!response.config?.silent) {
      ElMessage({ message: err.userMessage, type: err.code === CODE.SCOPE_DENIED ? 'warning' : 'error', duration: 3500 })
    }
    return Promise.reject(err)
  },
  (error) => {
    // 4xx/5xx 响应体里带着业务码时，必须按业务码透传。
    // 之前一律包成 code=-1「网络异常」，等于把「学生不存在（40002）」这类
    // 有明确语义的结果降级成网络故障：页面既给不出正确提示，调用方也没法按码分支。
    const body = error?.response?.data
    if (body && typeof body.code === 'number' && body.code !== 0) {
      const bizErr = normalizeError(body)
      bizErr.raw = error
      if (error?.response?.status === 401) forceLogin('请先登录')
      return Promise.reject(bizErr)
    }
    const err = {
      code: -1,
      message: error?.message || '网络异常',
      userMessage: '网络异常或服务未启动，请检查网关是否可用',
      traceId: '',
      raw: error
    }
    if (error?.response?.status === 401) {
      forceLogin('请先登录')
    } else if (error?.code === 'ECONNABORTED') {
      err.userMessage = '请求超时（>20s），后端可能繁忙'
    }
    return Promise.reject(err)
  }
)

function normalizeError(body) {
  return {
    code: body.code,
    message: body.message,
    userMessage: body.message ? `${body.message}（${body.code}）` : sectionHint(body.code),
    traceId: body.traceId || '',
    raw: body
  }
}

function genTraceId() {
  return Math.random().toString(16).slice(2, 10) + Date.now().toString(16).slice(-8)
}

let loginRedirecting = false
function forceLogin(msg) {
  clearSession()
  if (loginRedirecting) return
  loginRedirecting = true
  ElMessage.warning(msg)
  const redirect = encodeURIComponent(location.hash.replace(/^#/, '') || '/screen')
  setTimeout(() => {
    location.hash = `#/login?redirect=${redirect}`
    loginRedirecting = false
  }, 300)
}

/**
 * 带演示数据降级的请求。
 * - real：直连后端，失败抛错（T5/T6 联调、接口测试用）
 * - mock：不发请求，直接返回演示数据（演示兜底 / 无后端演示）
 * - auto：先请求真实接口，失败或后端未启动时降级演示数据，页面顶部横幅列出失败接口与原因（O-2）
 */
export async function request(config, mockFactory) {
  if (DATA_MODE === 'mock') {
    return typeof mockFactory === 'function' ? mockFactory() : mockFactory
  }
  try {
    const data = await service(config)
    // 成功即清角标（U-02）：角标语义是「当前这屏是不是演示数据」，不是「历史上失败过」。
    // 后端恢复后页面应自动回到真实口径，否则一次失败永久挂标（§73 角标缓存）。
    resetMock()
    return data
  } catch (err) {
    if (DATA_MODE === 'real' || typeof mockFactory === 'undefined') throw err
    markMock(config, err)
    return typeof mockFactory === 'function' ? mockFactory() : mockFactory
  }
}

// 演示降级状态（App.vue 订阅）：active 控制横幅显隐，failures 是失败接口明细。
// 明细按「方法 路径」去重、最新在前、最多 6 条——横幅要回答的是「哪个接口挂了」，
// 不是请求日志，重复失败的增量信息为零。
export const mockState = { active: false, failures: [] }
const mockListeners = new Set()
export function onMockChange(fn) {
  mockListeners.add(fn)
  return () => mockListeners.delete(fn)
}
function describeFailure(config, err) {
  const method = String(config?.method || 'GET').toUpperCase()
  const base = config?.baseURL || service.defaults.baseURL || '/api'
  const path = `${base}${config?.url || ''}`.replace(/\/{2,}/g, '/')
  const status = err?.raw?.response?.status || err?.status
  let reason
  if (err?.code === -1) {
    reason = status ? `HTTP ${status} · ${err.message || '网络异常'}` : `${err.message || '网络异常'}（连接未建立或超时）`
  } else if (err?.code) {
    reason = `业务码 ${err.code}${err.message ? ' · ' + err.message : ''}`
  } else {
    reason = err?.message || '请求失败'
  }
  return { key: `${method} ${path}`, method, path, reason }
}
function markMock(config, err) {
  const entry = describeFailure(config, err)
  const idx = mockState.failures.findIndex((f) => f.key === entry.key)
  if (idx >= 0) mockState.failures.splice(idx, 1)
  mockState.failures.unshift(entry)
  if (mockState.failures.length > 6) mockState.failures.length = 6
  mockState.active = true
  // 已亮着也要重发：订阅方需要拿到更新后的失败明细
  mockListeners.forEach((fn) => fn(true))
}
export function resetMock() {
  mockState.failures = []
  if (mockState.active) {
    mockState.active = false
    mockListeners.forEach((fn) => fn(false))
  }
}

export default service
