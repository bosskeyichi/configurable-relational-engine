// 接单闭环的界面口径：状态用语、打分校验、编号唯一性。
//
// 这些断言防的是设计规范 8.6/8.7 的两条红线：状态枚举原文上屏、
// 分值校验放过越界值把信誉分一次拉穿。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  statusText,
  statusTone,
  validateBudget,
  validateScore,
  validatePublish,
  newTaskId
} from '../src/utils/orderStory.js'

test('四个状态都译成界面用语，不出现枚举原文', () => {
  assert.equal(statusText('published'), '待接单')
  assert.equal(statusText('accepted'), '已接单')
  assert.equal(statusText('completed'), '已完成')
  assert.equal(statusText('cancelled'), '已取消')
})

test('没有状态时说明还没发布，未知取值不猜', () => {
  assert.equal(statusText(''), '未发布')
  assert.equal(statusText('weird'), '状态未知')
})

test('状态点 tone 只区分可操作与终结，不做彩虹色', () => {
  assert.equal(statusTone('published'), 'ok')
  assert.equal(statusTone('completed'), 'neutral')
  assert.equal(statusTone('cancelled'), 'warn')
})

test('预算校验给动作文案，越界与小数都拒', () => {
  assert.equal(validateBudget(10), '')
  assert.equal(validateBudget(500), '')
  assert.equal(validateBudget(9), '预算填写 10–500 的整数')
  assert.equal(validateBudget(501), '预算填写 10–500 的整数')
  assert.equal(validateBudget(10.5), '预算填写 10–500 的整数')
  assert.equal(validateBudget('abc'), '预算填写 10–500 的整数')
})

test('打分只接受 1–5 的整数', () => {
  assert.equal(validateScore(5, '星级'), '')
  assert.equal(validateScore(0, '星级'), '星级打分 1–5 星，步进 1')
  assert.equal(validateScore(6, '星级'), '星级打分 1–5 星，步进 1')
  assert.equal(validateScore(3.5, '星级'), '星级打分 1–5 星，步进 1')
})

test('发布校验一次只给一条问题', () => {
  assert.equal(validatePublish({ title: '', skillCode: '', budget: 20, areaCode: '' }), '填写任务名称')
  assert.equal(validatePublish({ title: '代取', skillCode: '', budget: 20, areaCode: '' }), '填写需要的技能')
  assert.equal(validatePublish({ title: '代取', skillCode: '跑腿', budget: 20, areaCode: '' }), '填写服务区域')
  assert.equal(validatePublish({ title: '代取', skillCode: '跑腿', budget: 20, areaCode: '东区' }), '')
})

test('同一毫秒内连续生成的编号不重复', () => {
  const ids = new Set()
  for (let i = 0; i < 200; i++) ids.add(newTaskId(1796000000000))
  assert.equal(ids.size, 200)
})
