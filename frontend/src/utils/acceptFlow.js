// 接单闭环与信誉展示的口径（服务派单场景）。
//
// 这里只放纯函数，不碰网络与响应式：口径要能被 node 直接跑断言（scripts/check-accept-flow.mjs），
// 混进组件后就只能靠人眼看了。

/** 接单闭环的三个阶段。取值来自图结构，不是 task.status 的字面值 */
export const ACCEPT_STAGE = {
  OPEN: { key: 'OPEN', label: '待接单', type: 'info' },
  ACCEPTED: { key: 'ACCEPTED', label: '已接单', type: 'warning' },
  CLOSED: { key: 'CLOSED', label: '已结束', type: 'success' }
}

/** 接单关系名，取自场景配置 relations[].key */
export const ACCEPT_REL = 'ACCEPTS'

/**
 * 从图视图的边推导任务当前处在接单闭环的哪一段。
 *
 * 为什么按 ACCEPTS 边的开闭判断、不读 task.status：
 * 状态枚举由场景配置决定，前端再写死一份枚举，换场景就对不上；
 * 而「有没有一条尚未关闭的 ACCEPTS 边」是图里唯一不依赖枚举字面值的事实。
 *
 * 注意全量查询会把已关闭的历史边一并带回来，所以不能按「存在边」判定已接单：
 * 必须看 validTo 是否为空（GraphAsOfFilter 的关闭口径是 validTo 有值即失效）。
 */
export function acceptStageOf(edges, taskId) {
  const related = (edges || []).filter((e) => e && e.type === ACCEPT_REL && e.target === taskId)
  if (!related.length) return ACCEPT_STAGE.OPEN
  const ongoing = related.filter((e) => !readValidTo(e))
  return ongoing.length ? ACCEPT_STAGE.ACCEPTED : ACCEPT_STAGE.CLOSED
}

/** 仍持有该任务的接单者（全局 id），用于展示「谁接了」 */
export function ongoingAcceptWorkers(edges, taskId) {
  return (edges || [])
    .filter((e) => e && e.type === ACCEPT_REL && e.target === taskId && !readValidTo(e))
    .map((e) => e.source)
}

/** 该任务历史上被接过的次数，含已关闭的段 */
export function acceptCountOf(edges, taskId) {
  return (edges || []).filter((e) => e && e.type === ACCEPT_REL && e.target === taskId).length
}

/** 接单时刻，取 ACCEPTS 边的 acceptAt；缺失返回空串，由调用方决定展示什么 */
export function acceptAtOf(edges, taskId) {
  const ongoing = (edges || []).find((e) => e && e.type === ACCEPT_REL && e.target === taskId && !readValidTo(e))
  const at = ongoing && ongoing.props ? ongoing.props.acceptAt : ''
  return at ? String(at) : ''
}

function readValidTo(edge) {
  const v = edge && edge.props ? edge.props.validTo : null
  return v === undefined || v === null || v === '' ? '' : String(v)
}

/**
 * 信誉分的展示口径。
 *
 * 配置里 reliabilityScore = ratingScore * 0.5 + completionRate * 40 - min(avgFinishMin, 60) * 0.2，
 * 量纲不是 0-1，直接当百分比画会画出超过 100% 的进度条。归一化沿用设计文档 §2.3 的裁剪口径
 * （raw / 100 再夹到 [0,1]），与后端需求侧评分用的是同一个换算，展示与排序才不会互相打脸。
 */
export const REPUTATION_DIVISOR = 100

/**
 * 展示分档阈值。
 *
 * 这是展示口径，不是评分口径：改这里不影响后端排序，只影响徽标颜色与文案。
 * 阈值待与后端评分权重一起定（架构 t9 的接口口径落盘后核对），目前按 0.7 / 0.4 三档。
 */
export const REPUTATION_TIERS = [
  { min: 0.7, label: '高信誉', type: 'success' },
  { min: 0.4, label: '中信誉', type: 'warning' },
  { min: 0, label: '低信誉', type: 'danger' }
]

/**
 * 信誉的两个独立分项（项目负责人裁决 K-01）。
 *
 * 拆开而不是合成一个数：合成后分低时分不清「活干得差」还是「没人愿意再找你」，
 * 运营拿到一个 0.4 不知道该补哪一头。两个分项各自 0-1，来自不同口径：
 * - ratingQuality：自己收到的评价折算；
 * - pagerankReputation：任务到人的传播分归一化，衡量「被谁认可」。
 */
export const REPUTATION_DIMENSION = {
  QUALITY: { key: 'ratingQuality', label: '评价质量' },
  RECOGNITION: { key: 'pagerankReputation', label: '被谁认可' }
}

/**
 * 解析后端信誉出参（§4.12 形状）。
 *
 * 后端同时回合成分与两个分项，这里都保留：列表排序比对看合成分，
 * 归因看分项，两者不是二选一。
 * 非数字字段一律当缺失处理，不用 0 顶替——0 会被读成「极差」，缺失只是「没有数据」。
 */
export function reputationViewOf(vo) {
  if (!vo || typeof vo !== 'object') return { missing: true, dimensions: [], tier: null, normalized: null }
  const num = (v) => (Number.isFinite(Number(v)) && v !== null && v !== '' ? Number(v) : null)
  const composite = num(vo.reputation)
  const quality = num(vo.ratingQuality)
  const recognition = num(vo.pagerankReputation)
  const dimensions = []
  if (quality !== null) dimensions.push({ ...REPUTATION_DIMENSION.QUALITY, value: clamp01(quality) })
  if (recognition !== null) dimensions.push({ ...REPUTATION_DIMENSION.RECOGNITION, value: clamp01(recognition) })
  if (composite === null && !dimensions.length) {
    return { missing: true, dimensions: [], tier: null, normalized: null }
  }
  const normalized = composite === null ? null : clamp01(composite)
  return {
    missing: false,
    composite,
    normalized,
    dimensions,
    // 冷启动的 0.5 是中性先验，不是真实评价：不标出来会被当成「中等信誉」读
    coldStart: vo.coldStart === true,
    evidenceCount: Number.isFinite(Number(vo.evidenceCount)) ? Number(vo.evidenceCount) : null,
    scorer: vo.scorer || '',
    reasons: Array.isArray(vo.reasons) ? vo.reasons : [],
    tier: normalized === null ? null : REPUTATION_TIERS.find((t) => normalized >= t.min) || null
  }
}

/**
 * 从 worker 节点属性取信誉（存量口径）。
 *
 * 只认 reliabilityScore，不拿 ratingScore 兜底：两者量纲不同（后者是星级加权，0-5 量级），
 * 静默替换会让「信誉 4.2」看起来像「4.2 分」而不是「4.2%」，比缺数据显示更容易误导。
 *
 * 节点属性若已带两个分项（K-01 后的写侧），一并取出来，缺哪个少哪个，不互相补。
 */
export function reputationOf(props) {
  const raw = props ? Number(props.reliabilityScore) : NaN
  const view = reputationViewOf(props)
  const dimensions = view.dimensions || []
  if (!Number.isFinite(raw)) {
    // 没有旧口径单值但有分项时，仍按分项展示，不因为缺 old 字段就整块判缺失
    return dimensions.length
      ? { raw: null, normalized: view.normalized, tier: view.tier, missing: false, dimensions, coldStart: view.coldStart }
      : { raw: null, normalized: null, tier: null, missing: true, dimensions: [] }
  }
  const normalized = clamp01(raw / REPUTATION_DIVISOR)
  const tier = REPUTATION_TIERS.find((t) => normalized >= t.min) || null
  return { raw, normalized, tier, missing: false, dimensions, coldStart: view.coldStart }
}

function clamp01(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return 0
  return Math.max(0, Math.min(1, n))
}
