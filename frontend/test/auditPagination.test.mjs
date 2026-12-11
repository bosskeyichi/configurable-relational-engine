// 写入审计页的分页口径：服务端分页 + 本地再分页会复现「第 2 页永远空」。
//
// 这条测试锁两件事：
//   1. 数据是「全量快照」——KPI 统计的是全量，不是当前页；
//   2. 页面只翻一次接口，分页器不再触发重新请求。
// 只断言函数不够：函数都对、页面把 resp.items 当成全量再切一遍，缺陷照样在。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { collectAll, paginate, summarize, filterRecords, MAX_PAGE_SIZE } from '../src/utils/auditView.js'

const frontend = join(dirname(fileURLToPath(import.meta.url)), '..')
const view = readFileSync(join(frontend, 'src/views/admin/AuditView.vue'), 'utf8')

/** 模拟后端：total 条记录，按 page/size 切页返回（与 PageResult 同形） */
function fakeServer(total) {
  const rows = Array.from({ length: total }, (_, i) => ({
    eventKey: 'k' + i,
    sceneId: i % 2 ? 'campus' : 'service-dispatch',
    eventType: 'TAKES',
    occurredAt: '2026-11-20 10:00:00',
    // 前 10 条失败、其余成功：分母错算成当前页时成功率会明显偏
    status: i < 10 ? 'FAILED' : 'APPLIED'
  }))
  const calls = []
  const fetchPage = async (page, size) => {
    calls.push({ page, size })
    const start = (page - 1) * size
    return { items: rows.slice(start, start + size), total: rows.length, page, size, dataAsOf: '2026-11-20 10:00:00' }
  }
  return { rows, calls, fetchPage }
}

test('第 2 页非空：全量快照再本地分页', async () => {
  const server = fakeServer(45)
  const snap = await collectAll(server.fetchPage, { size: 20 })
  assert.equal(snap.items.length, 45)
  const p2 = paginate(snap.items, 2, 20)
  assert.equal(p2.items.length, 20, '第 2 页应当是 20 条')
  assert.equal(p2.total, 45)
  assert.equal(p2.pages, 3)
  assert.equal(paginate(snap.items, 3, 20).items.length, 5)
})

test('只拿服务端当前页再切页会复现缺陷（守住回归形态）', () => {
  // 服务端已按 page=2,size=20 返回 20 条，前端再按第 2 页切一次 → 空
  const currentPage = Array.from({ length: 20 }, (_, i) => ({ eventKey: 'k' + i, status: 'APPLIED' }))
  assert.equal(paginate(currentPage, 2, 20).items.length, 0)
})

test('KPI 统计全量而不是当前页', async () => {
  const server = fakeServer(45)
  const snap = await collectAll(server.fetchPage, { size: 20 })
  const all = summarize(snap.items)
  assert.equal(all.total, 45)
  assert.equal(all.counts.find((c) => c.key === 'FAILED').count, 10)
  assert.equal(all.counts.find((c) => c.key === 'APPLIED').count, 35)
  // 只统计第一页时失败数只有 10 条中的 10 条、成功 10 条——两者必须不同，否则这条断言没意义
  const firstPage = summarize(snap.items.slice(0, 20))
  assert.notEqual(all.counts.find((c) => c.key === 'APPLIED').count, firstPage.counts.find((c) => c.key === 'APPLIED').count)
})

test('筛选也作用在全量快照上', async () => {
  const server = fakeServer(45)
  const snap = await collectAll(server.fetchPage, { size: 20 })
  assert.equal(filterRecords(snap.items, { sceneId: 'campus' }).length, 22)
  assert.equal(filterRecords(snap.items.slice(0, 20), { sceneId: 'campus' }).length, 10)
})

test('逐页取到 total 为止，不多发请求', async () => {
  const server = fakeServer(45)
  await collectAll(server.fetchPage, { size: 20 })
  assert.deepEqual(server.calls.map((c) => c.page), [1, 2, 3])
})

test('size 收敛到接口上限，按请求的 size 推页数会漏数据', async () => {
  const server = fakeServer(45)
  const snap = await collectAll(server.fetchPage, { size: 9999 })
  assert.equal(server.calls[0].size, MAX_PAGE_SIZE)
  assert.equal(snap.items.length, 45)
})

test('空数据只请求一次', async () => {
  const server = fakeServer(0)
  const snap = await collectAll(server.fetchPage, { size: 20 })
  assert.deepEqual(snap.items, [])
  assert.equal(snap.total, 0)
  assert.equal(snap.truncated, false)
  assert.equal(server.calls.length, 1)
})

test('超过行数上限时截断并标记，不静默少给', async () => {
  const server = fakeServer(45)
  const snap = await collectAll(server.fetchPage, { size: 20, maxRows: 25 })
  assert.equal(snap.items.length, 25)
  assert.equal(snap.truncated, true)
  assert.equal(snap.total, 45)
})

test('响应缺 total 时按已取条数收手，不空转', async () => {
  let n = 0
  const fetchPage = async (page, size) => {
    n++
    if (page === 1) return { items: Array.from({ length: 20 }, (_, i) => ({ eventKey: 'k' + i })) }
    return { items: [] }
  }
  const snap = await collectAll(fetchPage, { size: 20 })
  assert.equal(snap.items.length, 20)
  assert.equal(n, 2)
})

test('页面只翻一次接口：分页器不再触发重新加载', () => {
  assert.match(view, /collectAll\(/)
  assert.equal(/@current-change="reload"/.test(view), false, '分页器仍会重新请求接口，本地分页等于白做')
  assert.equal(/graphApi\.eventAudit\(\{\s*page:\s*page\.value/.test(view), false, 'reload 仍把当前页码传给接口')
})
