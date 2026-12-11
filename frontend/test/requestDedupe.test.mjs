// 请求去重工具的边界：并发合并、失败可重试、短缓存只放成功结果、并发池保序。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stableKey, requestKey, createRequestCache, mapLimit } from '../src/utils/requestDedupe.js'

test('同参并发只调用一次请求函数', async () => {
  const cache = createRequestCache()
  let calls = 0
  const producer = async () => {
    calls++
    await new Promise((resolve) => setTimeout(resolve, 10))
    return { value: 7 }
  }
  const [a, b, c] = await Promise.all([
    cache.load('k', producer),
    cache.load('k', producer),
    cache.load('k', producer),
  ])
  assert.equal(calls, 1)
  assert.deepEqual(a, { value: 7 })
  assert.strictEqual(a, b)
  assert.strictEqual(b, c)
  assert.equal(cache.snapshot().deduped, 2)
})

test('不同 key 不合并', async () => {
  const cache = createRequestCache()
  const seen = []
  const producer = async (name) => {
    seen.push(name)
    return name
  }
  await Promise.all([cache.load('a', () => producer('a')), cache.load('b', () => producer('b'))])
  assert.deepEqual(seen.sort(), ['a', 'b'])
})

test('请求失败后清掉 inflight，下一次可以重试', async () => {
  const cache = createRequestCache()
  let calls = 0
  const producer = () => {
    calls++
    return Promise.reject(new Error('down'))
  }
  const first = cache.load('k', producer)
  const second = cache.load('k', producer)
  assert.strictEqual(first, second)
  await assert.rejects(first, /down/)
  await assert.rejects(second, /down/)
  await assert.rejects(cache.load('k', producer), /down/)
  assert.equal(calls, 2)
  assert.equal(cache.snapshot().inflight, 0)
  assert.equal(cache.snapshot().cached, 0)
})

test('同步抛错也清掉 inflight', async () => {
  const cache = createRequestCache()
  await assert.rejects(
    cache.load('k', () => { throw new Error('sync') }),
    /sync/
  )
  assert.equal(cache.snapshot().inflight, 0)
})

test('成功结果在 TTL 内命中，过期后重新取', async () => {
  const cache = createRequestCache()
  let calls = 0
  const producer = async () => ++calls
  assert.equal(await cache.load('k', producer, { cacheMs: 30 }), 1)
  assert.equal(await cache.load('k', producer, { cacheMs: 30 }), 1)
  assert.equal(cache.snapshot().hits, 1)
  await new Promise((resolve) => setTimeout(resolve, 40))
  assert.equal(await cache.load('k', producer, { cacheMs: 30 }), 2)
  assert.equal(cache.snapshot().hits, 1)
})

test('force 跳过缓存但仍合并同参并发', async () => {
  const cache = createRequestCache()
  let calls = 0
  const producer = async () => {
    calls++
    return calls
  }
  await cache.load('k', producer, { cacheMs: 1000 })
  const [a, b] = await Promise.all([
    cache.load('k', producer, { cacheMs: 1000, force: true }),
    cache.load('k', producer, { cacheMs: 1000, force: true }),
  ])
  assert.equal(a, 2)
  assert.equal(b, 2)
  assert.equal(calls, 2)
})

test('shouldCache 拒绝的结果不写入缓存', async () => {
  const cache = createRequestCache({ shouldCache: (value) => value.ok === true })
  let calls = 0
  const producer = async () => ({ ok: false, n: ++calls })
  assert.deepEqual(await cache.load('k', producer, { cacheMs: 1000 }), { ok: false, n: 1 })
  assert.deepEqual(await cache.load('k', producer, { cacheMs: 1000 }), { ok: false, n: 2 })
  assert.equal(cache.snapshot().cached, 0)
})

test('stableKey 与键顺序、params 顺序无关', () => {
  const a = { centerType: 'STUDENT', depth: 1, params: { b: 2, a: 1 } }
  const b = { params: { a: 1, b: 2 }, depth: 1, centerType: 'STUDENT' }
  assert.equal(stableKey(a), stableKey(b))
  assert.notEqual(stableKey([1, 2]), stableKey([2, 1]))
})

test('requestKey 区分方法与路径，忽略未提供的参数', () => {
  assert.equal(requestKey({ method: 'get', url: '/graph/graph', params: { depth: 1 } }),
    requestKey({ method: 'GET', url: '/graph/graph', params: { depth: 1 } }))
  assert.notEqual(requestKey({ url: '/graph/graph' }), requestKey({ url: '/graph/rank' }))
  assert.notEqual(requestKey({ method: 'get', url: '/x' }), requestKey({ method: 'post', url: '/x' }))
  assert.equal(requestKey('custom-key'), 'custom-key')
})

test('maxEntries 淘汰最旧缓存，invalidate 按前缀清理', async () => {
  const cache = createRequestCache({ maxEntries: 2 })
  await cache.load('scene:1', async () => 1, { cacheMs: 1000 })
  await cache.load('scene:2', async () => 2, { cacheMs: 1000 })
  await cache.load('other:1', async () => 3, { cacheMs: 1000 })
  assert.equal(cache.snapshot().cached, 2)
  assert.equal(cache.snapshot().evictions, 1)
  assert.equal(cache.invalidate(), 2)
  assert.equal(cache.snapshot().cached, 0)
})

test('mapLimit 限制并发且结果保序', async () => {
  let active = 0
  let peak = 0
  const result = await mapLimit([1, 2, 3, 4, 5], 2, async (n) => {
    active++
    peak = Math.max(peak, active)
    await new Promise((resolve) => setTimeout(resolve, n === 1 ? 10 : 1))
    active--
    return n * 10
  })
  assert.deepEqual(result, [10, 20, 30, 40, 50])
  assert.equal(peak, 2)
  assert.deepEqual(await mapLimit([], 2, async () => 1), [])
})
