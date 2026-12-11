// 推荐页三个区块的失败隔离，必须真的执行一遍才算验证过。
//
// 第十轮阶段 1 出口门禁的失败项：管理员进推荐页只看到空态。根因是课程、
// 社团、同学三条请求共用一个 try，同学那条必然 404，失败把另两条的成功结果
// 一起带走了。这里锁住的是隔离本身——一条失败不许影响其余两条。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { settleSection } from '../src/utils/settle.js'

test('成功时原样返回数据', async () => {
  const r = await settleSection(async () => [{ courseId: 1023 }])
  assert.equal(r.ok, true)
  assert.deepEqual(r.data, [{ courseId: 1023 }])
})

test('失败时不抛出，只标记 ok=false 并保留错误码', async () => {
  const r = await settleSection(async () => {
    throw { code: 40002, message: '学生不存在' }
  })
  assert.equal(r.ok, false)
  assert.deepEqual(r.data, [])
  assert.equal(r.error.code, 40002)
})

test('接口返回 null 时归一成空数组，不让模板吃到 null', async () => {
  const r = await settleSection(async () => null)
  assert.equal(r.ok, true)
  assert.deepEqual(r.data, [])
})

test('三条并取：同学一条失败，课程与社团照常出数', async () => {
  const [course, club, mate] = await Promise.all([
    settleSection(async () => [{ courseId: 1023 }, { courseId: 1024 }]),
    settleSection(async () => [{ clubId: 7 }]),
    settleSection(async () => {
      throw { code: 40002, message: '学生不存在' }
    })
  ])
  assert.equal(course.ok, true)
  assert.equal(course.data.length, 2)
  assert.equal(club.ok, true)
  assert.equal(club.data.length, 1)
  assert.equal(mate.ok, false)
  assert.deepEqual(mate.data, [])
})

test('三条全失败时各自独立报告，不互相覆盖', async () => {
  const results = await Promise.all([
    settleSection(async () => {
      throw { code: 60004 }
    }),
    settleSection(async () => {
      throw { code: -1 }
    }),
    settleSection(async () => {
      throw { code: 40002 }
    })
  ])
  assert.deepEqual(results.map((r) => r.error.code), [60004, -1, 40002])
})
