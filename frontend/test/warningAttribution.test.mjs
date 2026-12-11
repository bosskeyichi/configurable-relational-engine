import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  attributionHeadline,
  buildDeltaOption,
  formatChangeRate,
  formatDelta,
  normalizeAttribution
} from '../src/views/screen/attributionModel.js'

// 与后端 AttributionService 的实测出参同形（字段名与嵌套层级都照抄）
const okPayload = {
  metric: 'warningCount',
  metricLabel: '预警数量',
  dimension: '规则',
  periodDays: 7,
  currentRange: '2026-12-03 ~ 2026-12-09',
  previousRange: '2026-11-26 ~ 2026-12-02',
  current: 62,
  previous: 0,
  delta: 62,
  changeRate: null,
  dimensions: [
    { name: 'RULE_B', current: 5, previous: 0, delta: 5, share: 8.1 },
    { name: 'LOW_CONSUME_3D', current: 21, previous: 0, delta: 21, share: 33.9 },
    { name: 'RULE_A', current: 36, previous: 0, delta: 36, share: 58.1 }
  ],
  status: 'ok',
  conclusion: '本期预警上升 62 条，其中 33.9% 来自「LOW_CONSUME_3D」（规则）增加 21 条。'
}

test('归因维度按变化绝对值降序，图表与明细共用同一顺序', () => {
  const m = normalizeAttribution(okPayload)
  assert.deepEqual(m.rows.map((r) => r.name), ['RULE_A', 'LOW_CONSUME_3D', 'RULE_B'])
  assert.equal(m.rows[0].delta, 36)
  assert.equal(m.status, 'ok')
  assert.equal(m.currentRange, okPayload.currentRange)
})

test('后端漏给占比时用绝对值之和补算，不留下空白列', () => {
  const m = normalizeAttribution({
    ...okPayload,
    dimensions: [
      { name: 'A', current: 3, previous: 0, delta: 3 },
      { name: 'B', current: 1, previous: 0, delta: 1 }
    ]
  })
  assert.deepEqual(m.rows.map((r) => r.share), [75, 25])
})

test('占比按绝对值之和算：正负相抵不会让分母失真', () => {
  const m = normalizeAttribution({
    ...okPayload,
    dimensions: [
      { name: '涨', current: 10, previous: 4, delta: 6, share: 0 },
      { name: '跌', current: 2, previous: 6, delta: -4, share: 0 }
    ]
  })
  // |6| + |-4| = 10，占比 60% / 40%，而不是按净差 2 算
  assert.deepEqual(m.rows.map((r) => r.share), [60, 40])
})

test('no-data 与 unavailable 必须原样保留，不能都折成空结果', () => {
  const noData = normalizeAttribution({
    ...okPayload,
    status: 'no-data',
    current: 0,
    previous: 0,
    delta: 0,
    dimensions: [],
    conclusion: '最近 14 天没有预警记录，无法归因。'
  })
  assert.equal(noData.status, 'no-data')
  assert.equal(attributionHeadline(noData), '最近 14 天没有预警记录，无法归因')

  const unavailable = normalizeAttribution({
    ...okPayload,
    status: 'unavailable',
    dimensions: [],
    conclusion: '归因数据暂时取不到（Connection refused），稍后重试。'
  })
  assert.equal(unavailable.status, 'unavailable')
  // 取不到时用固定文案：后端 conclusion 里的异常原文不该上屏
  assert.equal(attributionHeadline(unavailable), '归因数据暂时取不到，稍后重试')
})

test('status 缺失时按有无分项判断；未知状态按取不到处理', () => {
  const withRows = normalizeAttribution({ ...okPayload, status: undefined })
  assert.equal(withRows.status, 'ok')

  const emptyNoStatus = normalizeAttribution({ ...okPayload, status: undefined, dimensions: [] })
  assert.equal(emptyNoStatus.status, 'no-data')

  const weird = normalizeAttribution({ ...okPayload, status: 'error', dimensions: [] })
  assert.equal(weird.status, 'unavailable')
})

test('ok 状态的结论原样透出，前端不改写措辞', () => {
  const m = normalizeAttribution(okPayload)
  assert.equal(attributionHeadline(m), okPayload.conclusion)
})

test('periodDays 缺失时回退到调用方给的周期，no-data 天数按两期合计说', () => {
  const m = normalizeAttribution(
    { ...okPayload, status: 'no-data', periodDays: null, dimensions: [] },
    10
  )
  assert.equal(m.periodDays, 10)
  assert.equal(attributionHeadline(m), '最近 20 天没有预警记录，无法归因')
})

test('变化量与变化率的展示口径：上期为 0 时不显示 0%', () => {
  assert.equal(formatDelta(62), '+62')
  assert.equal(formatDelta(-3), '-3')
  assert.equal(formatDelta(0), '0')
  assert.equal(formatChangeRate(null), '上期为 0，无法算变化率')
  assert.equal(formatChangeRate(12.3), '+12.3%')
  assert.equal(formatChangeRate(-4.5), '-4.5%')
})

test('条形图类目反序，第一项落在最上方；正负分两条序列', () => {
  const m = normalizeAttribution({
    ...okPayload,
    dimensions: [
      { name: '涨', current: 10, previous: 4, delta: 6, share: 60 },
      { name: '跌', current: 2, previous: 6, delta: -4, share: 40 }
    ]
  })
  const option = buildDeltaOption(m, {
    up: '#111111',
    down: '#222222',
    axis: '#333333',
    grid: '#444444'
  })
  assert.deepEqual(option.yAxis.data, ['跌', '涨'])
  assert.deepEqual(option.series[0].data, [null, 6])
  assert.deepEqual(option.series[1].data, [-4, null])
  // 负数标签贴在条形左端，否则会盖住零轴
  assert.equal(option.series[1].label.position, 'left')
})

test('tooltip 用倒序后的类目对位，显示本期/上期/变化/占比', () => {
  const m = normalizeAttribution(okPayload)
  const option = buildDeltaOption(m, {
    up: '#111111',
    down: '#222222',
    axis: '#333333',
    grid: '#444444'
  })
  const text = option.tooltip.formatter([{ dataIndex: 0 }])
  assert.match(text, /RULE_B/)
  assert.match(text, /变化 \+5 条/)
  assert.match(text, /占比 8.1%/)
})

test('空数据也能安全出配置，不会抛错', () => {
  const m = normalizeAttribution({ status: 'no-data', dimensions: [] })
  const option = buildDeltaOption(m, {
    up: '#111111',
    down: '#222222',
    axis: '#333333',
    grid: '#444444'
  })
  assert.deepEqual(option.yAxis.data, [])
  assert.doesNotThrow(() => option.tooltip.formatter([{ dataIndex: 0 }]))
})

// —— 接线断言：入口挂错卡、路径写错都不会在编译期暴露，靠这几条守住 ——

const screenSrc = readFileSync(new URL('../src/views/screen/ScreenView.vue', import.meta.url), 'utf8')
const apiSrc = readFileSync(new URL('../src/api/index.js', import.meta.url), 'utf8')

test('「为什么变」挂在预警数那张 KPI 卡上，由归因抽屉承载结果', () => {
  assert.match(screenSrc, /<StatStrip dark :items="kpis">/)
  assert.match(screenSrc, /#action/)
  // 按钮靠 item.why 判断归属，不在模板里写死下标
  assert.match(screenSrc, /v-if="item.why"/)
  assert.match(screenSrc, /<WarningAttributionDrawer v-model="attributionOpen"/)
  // 抽屉必须跟随大屏主题，否则深色大屏会滑出一块白底
  assert.match(screenSrc, /:theme="chartTheme"/)
})

test('归因接口走已实现的 analytics 路径，周期与维度由调用方传入', () => {
  assert.match(apiSrc, /\/analytics\/attribution\/warnings/)
  assert.match(apiSrc, /attributionWarnings: \(params\) =>/)
  // 抽屉内自己承载错误与重试，接口层不该再弹一条气泡
  assert.match(apiSrc, /attribution\/warnings[\s\S]{0,120}silent: true/)
})
