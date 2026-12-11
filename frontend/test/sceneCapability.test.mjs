// 场景能力判定的边界：只有「类型不在场景目录」才算不支持。
//
// 这条边界是第十一轮 D-01 的教训——campus 场景下接单区块查什么都是 40001，
// 界面却照样展示，用户以为接单坏了。反过来，把 60004（图未就绪）也当成
// 「不支持」，后端一抖动接单区块就从界面消失，同样会误导。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { resolveSceneCapability, supportsTypeFromError, TYPE_NOT_IN_SCENE } from '../src/utils/sceneCapability.js'

test('请求成功即支持该类型', () => {
  assert.equal(resolveSceneCapability({ ok: true }), true)
})

test('40001 是当前场景不支持该类型', () => {
  assert.equal(resolveSceneCapability({ ok: false, error: { code: 40001 } }), false)
  assert.equal(supportsTypeFromError({ code: TYPE_NOT_IN_SCENE }), false)
})

test('60004 图未就绪属于判不出来，不能当成不支持', () => {
  assert.equal(resolveSceneCapability({ ok: false, error: { code: 60004 } }), null)
})

test('网络异常（-1）同样判不出来', () => {
  assert.equal(resolveSceneCapability({ ok: false, error: { code: -1 } }), null)
})

test('没有错误对象时按成功处理', () => {
  assert.equal(supportsTypeFromError(null), true)
})

test('错误码是字符串时也能识别', () => {
  assert.equal(resolveSceneCapability({ ok: false, error: { code: '40001' } }), false)
})
