// 通知未读数接口的空值防御：接口抖动不能让全站布局白屏。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const src = readFileSync(new URL('../src/stores/notify.js', import.meta.url), 'utf8')

test('fetchUnread 不把未校验的响应直接写进 state', () => {
  assert.match(src, /const data = await notifyApi\.unread\(\)/, '应先接住返回值再校验')
  assert.match(src, /if \(!data \|\| typeof data\.total !== 'number' \|\| !data\.byType\) return/,
    'null / 结构缺失时必须保持原 state')
  assert.doesNotMatch(src, /this\.unread = await notifyApi\.unread\(\)/,
    '不允许把未经校验的响应直接赋值给 state')
})

test('未读数 byType 缺字段时补零，避免 NaN 扩散', () => {
  assert.match(src, /WARNING: 0, NOTICE: 0, SYSTEM: 0, \.\.\.data\.byType/,
    'byType 缺项时用零值兜底')
})
