// 事件写入审计的展示口径，按 docs/第五轮事件回放与审计面板设计.md §2.1/§2.3 对齐。
//
// 只放纯函数：分类、过滤、分页与统计都要能被 node 直接断言（scripts/check-audit-view.mjs）。
// 口径必须写死在一处——"成功了多少"在不同人嘴里是不同数字，根因都是各处各算一遍。

/**
 * 五类分类，取自设计 §2.1 的表格。
 *
 * 为什么不照搬 event_log.status 三态：
 * - PENDING 要按 updated_at 拆成「处理中」与「卡死」：PENDING 超过 5 分钟是进程崩溃残留
 *   （EventLogDao.PENDING_TIMEOUT_MINUTES），和刚开始跑的事件混在一起看，会漏掉真正卡住的。
 * - 「重复投递」在 event_log 里没有行（tryClaim 撞唯一键直接返回 false，不 INSERT），
 *   来源是 event_dup_count 分钟桶，不能从 status 推。
 */
export const AUDIT_CATEGORY = {
  APPLIED: { key: 'APPLIED', label: '写入成功', type: 'success' },
  PENDING: { key: 'PENDING', label: '处理中', type: 'info' },
  STUCK: { key: 'STUCK', label: '卡死', type: 'warning' },
  FAILED: { key: 'FAILED', label: '失败', type: 'danger' },
  DUPLICATE: { key: 'DUPLICATE', label: '重复投递', type: 'warning' }
}

/** 展示顺序固定：图例与统计卡片的位置每次都一样，扫一眼就知道第几项是什么 */
export const AUDIT_CATEGORY_ORDER = ['APPLIED', 'PENDING', 'STUCK', 'FAILED', 'DUPLICATE']

/** 卡死阈值，与 EventLogDao.PENDING_TIMEOUT_MINUTES 同为 5 分钟；改一处必须改另一处 */
export const STUCK_AFTER_MINUTES = 5

/**
 * 把一条事件记录归到展示分类。
 *
 * 未知取值不给分类、也不并入写入成功：把不确定的算成成功会让成功率虚高，
 * 而虚高的成功率比缺数据显示更危险。汇总时单列「未归入」。
 */
export function classify(record) {
  if (!record || typeof record !== 'object') return null
  const status = String(record.status || '').toUpperCase()
  if (status === 'FAILED') return AUDIT_CATEGORY.FAILED
  if (status === 'APPLIED') return AUDIT_CATEGORY.APPLIED
  if (status === 'PENDING') {
    // 后端若已给出 stuck 标记，以它为准；没有再按 updated_at 与阈值推算
    if (record.stuck === true) return AUDIT_CATEGORY.STUCK
    const age = minutesSince(record.updatedAt || record.createdAt)
    if (age !== null && age >= STUCK_AFTER_MINUTES) return AUDIT_CATEGORY.STUCK
    return AUDIT_CATEGORY.PENDING
  }
  return null
}

/**
 * 统计各分类条数。
 *
 * 五类恒在（没有则 0）：图例不该因为某天没有失败就少一项，少一项会让人以为
 * 这个分类不存在，等真出现失败反而不认得。
 * 「未归入」与「重复投递」单独统计：前者是后端口径没覆盖到的显式出口，
 * 后者来自 event_dup_count，不参与 event_log 的分类。
 */
export function summarize(records, duplicateCount = 0) {
  const counts = Object.fromEntries(AUDIT_CATEGORY_ORDER.map((k) => [k, 0]))
  let unclassified = 0
  for (const r of records || []) {
    const c = classify(r)
    if (c) counts[c.key] = (counts[c.key] || 0) + 1
    else unclassified++
  }
  // 重复投递条数来自独立数据源：传了就用，没传保持 0，不从事件行里推
  counts.DUPLICATE = Math.max(0, Number(duplicateCount) || 0)

  const total = (records || []).length + counts.DUPLICATE

  // 成功率的分母只含 event_log 里归入分类的行，同时剔除「未归入」与「重复投递」：
  // - 未归入：分母含未知项时，一次口径漂移会把成功率整体拉低，读起来像写入变差；
  // - 重复投递：它本来就永不 APPLIED（撞唯一键直接返回，不写图），
  //   把它算进分母等于"幂等保护越有效、成功率越低"——一次正常重投就能把 100% 砸到个位数。
  // 两个剔除方向相反但理由一致：分母只放"本该判成败"的那部分。
  const known = total - unclassified - counts.DUPLICATE
  return {
    counts: AUDIT_CATEGORY_ORDER.map((k) => ({ ...AUDIT_CATEGORY[k], count: counts[k] })),
    total,
    known,
    unclassified,
    appliedRate: known > 0 ? counts.APPLIED / known : null
  }
}

/**
 * 过滤。空条件表示不过滤，不把空串当"匹配空值"。
 *
 * 时间左闭右开：'from' 含、'to' 不含。闭区间会让同一时刻被两天同时计入，
 * 日报与月报的合计对不上。
 * "卡死"是派生态，不是库里的 status，按 status 过滤时要用 PENDING 再叠加 stuck。
 */
export function filterRecords(records, filter = {}) {
  const from = parseTime(filter.from)
  const to = parseTime(filter.to)
  const scene = (filter.sceneId || '').trim()
  const eventType = (filter.eventType || '').trim()
  const status = (filter.status || '').trim().toUpperCase()
  const category = (filter.category || '').trim().toUpperCase()
  return (records || []).filter((r) => {
    if (!r || typeof r !== 'object') return false
    const at = parseTime(r.occurredAt || r.createdAt)
    if (from !== null && (at === null || at < from)) return false
    if (to !== null && (at === null || at >= to)) return false
    if (scene && String(r.sceneId || '') !== scene) return false
    if (eventType && String(r.eventType || '') !== eventType) return false
    if (status && String(r.status || '').toUpperCase() !== status) return false
    if (category) {
      const c = classify(r)
      if (!c || c.key !== category) return false
    }
    return true
  })
}

/** 分页上限，与设计 §2.3 的 size 上限 200 一致；超限收敛并在结果里标 clamped */
export const MAX_PAGE_SIZE = 200
export const DEFAULT_PAGE_SIZE = 50

/**
 * 分页。page 从 1 起；越界返回空页而不是抛错，翻页手感不受数据变少影响。
 *
 * size 超上限时收敛到 200 并置 clamped：静默改小会让调用方以为拿到的就是请求的条数。
 */
export function paginate(records, page = 1, size = DEFAULT_PAGE_SIZE) {
  const list = records || []
  const p = Math.max(1, Math.floor(Number(page) || 1))
  const raw = Math.max(1, Math.floor(Number(size) || DEFAULT_PAGE_SIZE))
  const s = Math.min(raw, MAX_PAGE_SIZE)
  const start = (p - 1) * s
  return {
    items: list.slice(start, start + s),
    total: list.length,
    page: p,
    size: s,
    pages: Math.max(1, Math.ceil(list.length / s)),
    clamped: raw > MAX_PAGE_SIZE
  }
}

/**
 * 单次加载的条数上限。审计页有导出需求，全量本来就要拉；但一次点开就无上限地翻页，
 * 记录多的时候会把浏览器拖死，所以给一个上限并如实标记截断。
 */
export const MAX_AUDIT_ROWS = 5000

/**
 * 把服务端分页的接口翻成全量快照。
 *
 * 为什么不让后端分页、前端只渲染当前页：分类筛选里的「重复投递」不来自 event_log 的行
 * （撞唯一键直接返回，不 INSERT），后端 events 接口的 status 参数表达不出这一类；
 * KPI 的成功率分母口径也在本模块定死。两套口径各算一遍必然对不上，所以分页与统计统一收在
 * 前端，接口只负责按时间窗给数据。代价是首次加载要多几次请求，换来的是筛选、翻页、
 * KPI 与导出四者永远看同一份数据。
 *
 * 逐页累加到 total 为止，不按固定页数猜：后端 size 会收敛到 200，按请求的 size 推算页数会漏数据。
 * 取到空页立即收手——再翻也是空，多翻一次就多一次白跑的请求。
 */
export async function collectAll(fetchPage, options = {}) {
  const rawSize = Math.floor(Number(options.size) || MAX_PAGE_SIZE)
  const size = Math.min(Math.max(1, rawSize), MAX_PAGE_SIZE)
  const maxRows = Math.max(size, Math.floor(Number(options.maxRows) || MAX_AUDIT_ROWS))
  const items = []
  let total = 0
  let dataAsOf = ''
  for (let page = 1; ; page++) {
    const resp = await fetchPage(page, size)
    const batch = Array.isArray(resp) ? resp : resp?.items || []
    if (resp && !Array.isArray(resp)) {
      total = Math.max(total, Number(resp.total) || 0)
      if (resp.dataAsOf) dataAsOf = resp.dataAsOf
    }
    items.push(...batch)
    if (!batch.length) break
    // total 缺失（老接口或降级响应）时按已取条数判断，避免空转翻页
    if (total > 0 && items.length >= total) break
    if (items.length >= maxRows) break
  }
  const truncated = total > 0 && items.length < total
  return {
    items: items.slice(0, maxRows),
    total: Math.max(total, items.length),
    truncated,
    dataAsOf
  }
}

/** 从记录里抽过滤下拉的可选值，去重后按字典序，保证两次加载顺序一致 */
export function distinctValues(records, key) {
  const set = new Set()
  for (const r of records || []) {
    const v = r && r[key]
    if (v !== undefined && v !== null && String(v) !== '') set.add(String(v))
  }
  return Array.from(set).sort()
}

/**
 * 时间解析。只认能被 Date 正确解析的字符串，解析不出来返回 null 而不是 NaN：
 * NaN 参与比较恒为 false，会让整条过滤静默失效，比直接判无效更难查。
 */
export function parseTime(v) {
  if (v === undefined || v === null || v === '') return null
  const t = new Date(typeof v === 'number' ? v : String(v).replace(' ', 'T')).getTime()
  return Number.isFinite(t) ? t : null
}

/** 距今天数，用于卡死判定；时间缺失返回 null，由调用方决定当"处理中"还是"未归入" */
function minutesSince(v) {
  const t = parseTime(v)
  if (t === null) return null
  return (Date.now() - t) / 60000
}

/** detail 截断到 200 字符：库里 512，异常栈会把响应与表格撑开 */
export function truncateDetail(v, max = 200) {
  const s = v === undefined || v === null ? '' : String(v)
  return s.length > max ? s.slice(0, max) + '…' : s
}
