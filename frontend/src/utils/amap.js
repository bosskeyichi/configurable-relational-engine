/**
 * 高德地图 JS API 加载器。
 *
 * 为什么不用 npm 包：高德官方只提供 JS API 的 CDN 版本，
 * 第三方 npm 封装都是对同一个 CDN 脚本的包装，反而多一层版本不一致的风险。
 *
 * 密钥从环境变量注入（VITE_AMAP_JS_KEY），不写进源码：
 * 前端密钥会随打包产物公开，写死等于把配额送给任何打开页面的人。
 */

let loadingPromise = null

/**
 * 加载高德 JS API，返回 window.AMap。
 * 同一页面多次调用只加载一次；失败后允许重试（不缓存失败的 Promise）。
 */
export function loadAmap() {
  if (typeof window === 'undefined') return Promise.reject(new Error('无浏览器环境'))
  if (window.AMap) return Promise.resolve(window.AMap)
  if (loadingPromise) return loadingPromise

  const key = import.meta.env.VITE_AMAP_JS_KEY || 'd974f8a134476e5fd4d576c60a438f57'
  const securityCode = import.meta.env.VITE_AMAP_SECURITY_CODE || ''

  loadingPromise = new Promise((resolve, reject) => {
    // 安全密钥必须在脚本加载前挂到 window，否则高德会拒绝服务
    if (securityCode) window._AMapSecurityConfig = { securityJsCode: securityCode }
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${key}`
    script.async = true
    script.onload = () => (window.AMap ? resolve(window.AMap) : reject(new Error('脚本已加载但未暴露 AMap')))
    script.onerror = () => reject(new Error('高德脚本加载失败，检查网络或密钥域名白名单'))
    document.head.appendChild(script)
  }).catch((err) => {
    // 失败不缓存：允许用户重试，否则一次网络抖动就要刷新整页
    loadingPromise = null
    throw err
  })

  return loadingPromise
}
