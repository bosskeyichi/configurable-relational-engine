// 同参读请求的去重与短时缓存。
// 只处理「谁发请求、结果给谁」这一层，不碰 axios 实例与页面状态：
// 页面改动由其他成员负责，这里提供可直接接入的纯函数工具。
// 写请求不要接入：去重会让两次提交被合并成一次，短缓存会把旧结果当成新结果。

const DEFAULT_CACHE_MS = 0
const DEFAULT_MAX_ENTRIES = 200

function stableValue(value, seen) {
  if (value === null || typeof value !== 'object') {
    if (typeof value === 'function' || typeof value === 'symbol') return String(value)
    return value === undefined ? '__undefined__' : value
  }
  if (seen.has(value)) return '__circular__'
  seen.add(value)
  try {
    if (Array.isArray(value)) return value.map((item) => stableValue(item, seen))
    if (value instanceof Date) return 'Date:' + value.getTime()
    // FormData/Blob 的内容无法在 key 里表达，用构造名与大小区分即可
    if (typeof FormData !== 'undefined' && value instanceof FormData) return 'FormData'
    if (typeof Blob !== 'undefined' && value instanceof Blob) return 'Blob:' + value.size
    const out = {}
    for (const key of Object.keys(value).sort()) {
      out[key] = stableValue(value[key], seen)
    }
    return out
  } finally {
    seen.delete(value)
  }
}

/** 把任意参数结构序列化成稳定的 key：对象键排序，数组保序。 */
export function stableKey(value) {
  return JSON.stringify(stableValue(value, new Set()))
}

/** 从 axios 风格 config 生成去重 key；method/url 必算，params/data 有则算。 */
export function requestKey(config) {
  if (typeof config === 'string') return config
  if (!config || typeof config !== 'object') return stableKey(config)
  const method = String(config.method || 'GET').toUpperCase()
  const parts = [method, config.url || '']
  if (config.params !== undefined) parts.push(['params', config.params])
  if (config.data !== undefined) parts.push(['data', config.data])
  return stableKey(parts)
}

/**
 * 建一个请求缓存实例。
 * - 同 key 并发：共享同一个 Promise，成功或失败都从 inflight 移除。
 * - 短缓存：仅成功结果可缓存；force 只跳过缓存，不跳过并发去重。
 * - maxEntries 限制缓存条目，按写入顺序淘汰最旧的条目。
 */
export function createRequestCache(options = {}) {
  const maxEntries = Math.max(1, Number(options.maxEntries) || DEFAULT_MAX_ENTRIES)
  const shouldCache = typeof options.shouldCache === 'function' ? options.shouldCache : null
  const inflight = new Map()
  const cache = new Map()
  const stats = { hits: 0, misses: 0, deduped: 0, writes: 0, evictions: 0 }

  function trim() {
    while (cache.size > maxEntries) {
      cache.delete(cache.keys().next().value)
      stats.evictions++
    }
  }

  function cachedValue(key) {
    const entry = cache.get(key)
    if (!entry) return undefined
    if (entry.expiresAt <= Date.now()) {
      cache.delete(key)
      return undefined
    }
    return entry.value
  }

  function load(key, producer, settings = {}) {
    const ttl = Math.max(0, Number(settings.cacheMs ?? options.cacheMs ?? DEFAULT_CACHE_MS) || 0)
    const force = settings.force === true
    if (!force) {
      const hit = cachedValue(key)
      if (hit !== undefined) {
        stats.hits++
        return Promise.resolve(hit)
      }
    }
    stats.misses++
    const pending = inflight.get(key)
    if (pending) {
      stats.deduped++
      return pending
    }

    // 用 Promise.resolve().then 把 producer 包进微任务：同步抛错也能走 finally 清理
    const promise = Promise.resolve()
      .then(() => producer())
      .then((value) => {
        if (ttl > 0 && (!shouldCache || shouldCache(value))) {
          cache.set(key, { value, expiresAt: Date.now() + ttl })
          stats.writes++
          trim()
        }
        return value
      })
      .finally(() => {
        if (inflight.get(key) === promise) inflight.delete(key)
      })
    inflight.set(key, promise)
    return promise
  }

  function set(key, value, cacheMs) {
    const ttl = Math.max(0, Number(cacheMs ?? options.cacheMs ?? DEFAULT_CACHE_MS) || 0)
    if (ttl <= 0) return
    cache.set(key, { value, expiresAt: Date.now() + ttl })
    stats.writes++
    trim()
  }

  function invalidate(key) {
    if (key === undefined || key === null || key === '') {
      const count = cache.size
      cache.clear()
      return count
    }
    let removed = 0
    for (const existing of cache.keys()) {
      if (existing === key || existing.startsWith(String(key))) {
        cache.delete(existing)
        removed++
      }
    }
    return removed
  }

  function clear() {
    cache.clear()
    inflight.clear()
  }

  function snapshot() {
    return {
      ...stats,
      inflight: inflight.size,
      cached: cache.size,
    }
  }

  return { load, set, invalidate, clear, snapshot }
}

/** 把有限并发的独立任务跑完，结果按下标保序。 */
export async function mapLimit(items, limit, worker) {
  const list = Array.from(items)
  if (list.length === 0) return []
  const size = Math.max(1, Math.min(Math.floor(Number(limit) || 1), list.length))
  const results = new Array(list.length)
  let cursor = 0
  async function runner() {
    while (cursor < list.length) {
      const index = cursor++
      results[index] = await worker(list[index], index)
    }
  }
  await Promise.all(Array.from({ length: size }, () => runner()))
  return results
}
