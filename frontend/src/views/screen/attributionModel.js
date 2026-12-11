/**
 * 指标异动归因的数据整形与图表配置。
 *
 * 为什么抽成纯函数而不是写在组件里：
 * 1) 排序、占比兜底、三态文案这些判断能在 node --test 里直接验证，不必挂载组件；
 * 2) 组件只管渲染，接口字段或维度增减时只改这里一处。
 */

/** 三个拆解维度：key 直接是接口的 dimension 入参，label 是 tab 文案。 */
export const ATTRIBUTION_DIMENSIONS = [
  { key: 'rule', label: '规则' },
  { key: 'level', label: '等级' },
  { key: 'status', label: '处置状态' }
]

const num = (v) => {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

const KNOWN_STATUS = ['ok', 'no-data', 'unavailable']

/**
 * 把接口出参整形成模板能直接用的结构。
 *
 * status 三态必须原样保留：no-data 是「确实没记录」，unavailable 是「取数失败」，
 * 两者结论不同——都折成空数组的话，读者分不清该不该等。
 * 后端给了未知状态时按取不到处理，不猜成 ok。
 */
export function normalizeAttribution(raw, fallbackDays = 7) {
  const src = raw && typeof raw === 'object' ? raw : {}
  const rows = (Array.isArray(src.dimensions) ? src.dimensions : []).map((d) => ({
    name: String(d?.name ?? '未分类'),
    current: num(d?.current),
    previous: num(d?.previous),
    delta: num(d?.delta),
    share: num(d?.share)
  }))

  // 按贡献绝对值排序：先说影响最大的那一项。后端已排过，这里再排一次，
  // 是因为图表顺序与表格顺序必须一致，不能依赖某个字段恰好被维护住。
  rows.sort((a, b) => Math.abs(b.delta) - Math.abs(a.delta) || b.delta - a.delta)

  // 占比缺失时用绝对值之和补算（与后端同口径），避免表格出现一列空白。
  const absSum = rows.reduce((acc, r) => acc + Math.abs(r.delta), 0)
  for (const r of rows) {
    if (!r.share && absSum) r.share = Math.round((Math.abs(r.delta) * 1000) / absSum) / 10
  }

  /* 状态判定分三种：
   * - 已知三态原样保留；
   * - status 完全缺失（老版本出参）时按有没有分项判断，有分项就是 ok；
   * - 给了没见过的状态值按「取不到」处理——它是后端的新失败态，
   *   猜成 no-data 会让人以为「确实没发生」，反而更容易误读。 */
  const rawStatus = typeof src.status === 'string' ? src.status : ''
  const status = KNOWN_STATUS.includes(rawStatus)
    ? rawStatus
    : rawStatus
      ? 'unavailable'
      : rows.length
        ? 'ok'
        : 'no-data'
  const periodDays = num(src.periodDays) > 0 ? num(src.periodDays) : fallbackDays

  return {
    status,
    metricLabel: src.metricLabel || '预警数量',
    dimensionLabel: src.dimension || '',
    periodDays,
    currentRange: src.currentRange || '',
    previousRange: src.previousRange || '',
    current: num(src.current),
    previous: num(src.previous),
    delta: num(src.delta),
    // changeRate 为 null 是后端的明确语义：上期为 0 时变化率无定义，不能当 0 处理
    changeRate: src.changeRate === null || src.changeRate === undefined ? null : num(src.changeRate),
    conclusion: typeof src.conclusion === 'string' ? src.conclusion : '',
    rows
  }
}

/**
 * 顶部那一句话。
 *
 * ok 时直接取后端的 conclusion，前端不加修饰——归因结论里的数字由后端算，
 * 前端再拼一次只会出现两套口径。
 * no-data / unavailable 用固定文案：无记录的天数要和请求参数一致（后端按两期合计说），
 * 取不到数据时后端的 conclusion 会带异常原文，不该上屏。
 */
export function attributionHeadline(model) {
  if (!model) return ''
  if (model.status === 'no-data') return `最近 ${model.periodDays * 2} 天没有预警记录，无法归因`
  if (model.status === 'unavailable') return '归因数据暂时取不到，稍后重试'
  return model.conclusion
}

/** 变化量的带符号写法：+21 / -3 / 0。 */
export function formatDelta(delta) {
  const n = Number(delta)
  if (!Number.isFinite(n) || n === 0) return '0'
  return (n > 0 ? '+' : '') + n
}

/** 变化率：null 表示上期为 0，直接说明「无法算」，不显示 0% 骗人。 */
export function formatChangeRate(changeRate) {
  if (changeRate === null || changeRate === undefined) return '上期为 0，无法算变化率'
  const n = Number(changeRate)
  if (!Number.isFinite(n)) return '—'
  return (n > 0 ? '+' : '') + n + '%'
}

/**
 * 横向条形图配置：每个维度一条，按变化量向左右两侧延伸。
 *
 * 为什么不用瀑布图：这里的分项是「各自与上期的差」，彼此可加但不需要逐段累积，
 * 条形图能直接比较长短；零轴左右分色比分段堆叠更容易读。
 * 颜色由调用方传入（CHART_COLOR），本模块不持有色值。
 */
export function buildDeltaOption(model, colors) {
  const rows = [...(model?.rows || [])]
  // ECharts 类目轴从下往上排：反转后第一条落在最上方，与上方明细表顺序一致。
  const list = rows.reverse()
  const axisLabel = { color: colors.axis, fontSize: 12 }

  return {
    grid: { left: 8, right: 48, top: 8, bottom: 24, containLabel: true },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params) => {
        const row = list[params?.[0]?.dataIndex]
        if (!row) return ''
        return [
          row.name,
          '本期 ' + row.current + ' 条',
          '上期 ' + row.previous + ' 条',
          '变化 ' + formatDelta(row.delta) + ' 条',
          '占比 ' + row.share + '%'
        ].join('<br/>')
      }
    },
    xAxis: {
      type: 'value',
      axisLabel,
      axisLine: { show: false },
      splitLine: { lineStyle: { color: colors.grid } }
    },
    yAxis: {
      type: 'category',
      data: list.map((r) => r.name),
      axisLabel: { ...axisLabel, width: 96, overflow: 'truncate' },
      axisTick: { show: false },
      axisLine: { show: false }
    },
    // 正负分两条序列：label 需要分别贴在条形右端与左端，单序列的 label 只能给一个位置。
    series: [
      {
        name: '较上期增加',
        type: 'bar',
        barWidth: 10,
        data: list.map((r) => (r.delta > 0 ? r.delta : null)),
        itemStyle: { color: colors.up, borderRadius: [0, 2, 2, 0] },
        label: {
          show: true,
          position: 'right',
          formatter: '+{c}',
          color: colors.axis,
          fontSize: 12
        }
      },
      {
        name: '较上期减少',
        type: 'bar',
        barWidth: 10,
        data: list.map((r) => (r.delta < 0 ? r.delta : null)),
        itemStyle: { color: colors.down, borderRadius: [2, 0, 0, 2] },
        label: {
          show: true,
          position: 'left',
          formatter: '{c}',
          color: colors.axis,
          fontSize: 12
        }
      }
    ]
  }
}
