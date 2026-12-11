// 3D 星图布局：确定性环带分布。
//
// 约束来自设计规范 6.4：同一数据集两次进入必须落在同一坐标，任何"每次随机重排"都会让
// 用户以为图变了（旧 G6 力导向布局每次抖动，是幻影/堆叠问题的一半来源）。
// 因此这里所有位置都由 id 的哈希决定，不含 Math.random、不含时间因子。

export const RING_RADII = [0, 112, 188, 262]
// 环带厚度取半径的约 1/6：既有立体层次，又不会让同环相邻点在三维上贴近
export const RING_THICKNESS = [0, 18, 26, 34]
export const NODE_LIMIT = 800

// 类型顺序决定环内扇区顺序：同类型自然聚在一起，视觉上能读出"这是课程带/社团带"
//
// 静态表只覆盖校园六类，企业/医院场景的 Employee、Department、Project、Patient、Doctor
// 在表里一个都没有，会全部落到同一档，环带分区在这两个场景等于失效。
// 因此类型顺序改由调用方按当前场景的实体清单传入；这份常量只在调用方没传时兜底。
// 这里保持纯函数：不读接口、不读 store，否则布局确定性无从测试。
export const TYPE_ORDER = ['Student', 'Course', 'Club', 'Teacher', 'Dept', 'Dorm']

/** 生效的类型顺序：调用方传了非空清单就用它，否则退回静态表。 */
export function typeOrder(types) {
  const list = (Array.isArray(types) ? types : []).map((t) => String(t ?? '').trim()).filter(Boolean)
  return list.length ? list : TYPE_ORDER
}

// FNV-1a：稳定、无依赖、分布够用。换 hash 会让所有节点坐标变化，别轻易改。
export function hash01(input) {
  const s = String(input)
  let h = 0x811c9dc5
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = Math.imul(h, 0x01000193) >>> 0
  }
  return h / 0x100000000
}

/* 类型在环内的档位。未知类型统一落到最后一档——它们不参与分区，
 * 但不能因此和已知类型挤在同一扇区。 */
export function typeRank(label, types) {
  const order = typeOrder(types)
  const idx = order.indexOf(String(label ?? '').trim())
  return idx >= 0 ? idx : order.length
}

export function buildDegrees(nodes, edges) {
  const degree = new Map(nodes.map((n) => [n.id, 0]))
  for (const e of edges) {
    if (degree.has(e.source)) degree.set(e.source, degree.get(e.source) + 1)
    if (degree.has(e.target)) degree.set(e.target, degree.get(e.target) + 1)
  }
  return degree
}

// 中心节点：显式指定优先，否则取度数最大者；同分按 id 字典序，保证两次进入选中同一个
export function pickCenter(nodes, degree, centerId) {
  if (centerId && nodes.some((n) => n.id === centerId)) return centerId
  let best = null
  for (const n of nodes) {
    const d = degree.get(n.id) || 0
    if (best === null || d > best.d || (d === best.d && String(n.id) < String(best.id))) {
      best = { id: n.id, d }
    }
  }
  return best ? best.id : null
}

// 跳数：BFS 从中心出发；孤立点落到最外环，避免堆在原点互相遮挡
export function buildHops(nodes, edges, centerId) {
  const hop = new Map(nodes.map((n) => [n.id, -1]))
  if (!centerId) return hop
  const adj = new Map(nodes.map((n) => [n.id, []]))
  for (const e of edges) {
    if (adj.has(e.source) && adj.has(e.target)) {
      adj.get(e.source).push(e.target)
      adj.get(e.target).push(e.source)
    }
  }
  hop.set(centerId, 0)
  const queue = [centerId]
  for (let head = 0; head < queue.length; head++) {
    const id = queue[head]
    const next = hop.get(id) + 1
    for (const nb of adj.get(id) || []) {
      if (hop.get(nb) === -1) {
        hop.set(nb, next)
        queue.push(nb)
      }
    }
  }
  return hop
}

/**
 * 计算每个节点的世界坐标。
 * data.types 是当前场景的实体类型顺序（按场景配置下发），决定环内扇区排序；
 * 不传时退回静态 TYPE_ORDER，校园场景的调用点不必改。
 * @returns {{ positions: Map<string, {x:number,y:number,z:number,ring:number,degree:number,hop:number}>, rings: Array<{r:number,count:number}> }}
 */
export function buildLayout(data) {
  const nodes = data?.nodes || []
  const edges = data?.edges || []
  const degree = buildDegrees(nodes, edges)
  const centerId = pickCenter(nodes, degree, data?.stats?.centerId)
  const hop = buildHops(nodes, edges, centerId)

  // 环半径按节点数自适应：只有十来个节点时，固定半径会把一跳邻居甩到很远，
  // 画面显得空；节点上千时又会挤成一团。按平方根缩放，两端都收敛。
  // 缩放只影响尺度不影响顺序，环半径仍然严格递增。
  const scale = Math.min(1, Math.max(0.6, Math.sqrt(nodes.length / 80)))

  const positions = new Map()
  const buckets = RING_RADII.map(() => [])

  for (const n of nodes) {
    const h = hop.get(n.id)
    const ring = h === 0 ? 0 : h === 1 ? 1 : h === 2 ? 2 : 3
    buckets[ring].push(n)
  }

  // 类型顺序只算一次：逐节点重算是 O(n·m)，800 个节点乘十几类没有必要
  const order = typeOrder(data?.types)

  for (let ring = 0; ring < buckets.length; ring++) {
    const list = buckets[ring]
    // 排序键：类型 → id。同类型成扇区，id 保证顺序稳定
    list.sort((a, b) => typeRank(a.label, order) - typeRank(b.label, order) || String(a.id).localeCompare(String(b.id)))

    const base = RING_RADII[ring] * scale
    const thickness = RING_THICKNESS[ring] * scale

    // 单环节点过多时按子带错开半径：节点总数上限 800，一个环塞满会把相邻两点
    // 压到同一像素上（旧 G6 力导向的堆叠就是这么来的）。子带让同环相邻点至少
    // 相差一个半径偏移量，角度再错开半个格位。
    const bands = ring === 0 ? 1 : Math.max(1, Math.min(4, Math.ceil(list.length / 40)))
    const perBand = Math.ceil(list.length / bands)
    const gap = (Math.PI * 2) / perBand
    const bandStep = base * 0.09

    list.forEach((n, i) => {
      const band = i % bands
      const k = Math.floor(i / bands)
      // 角度抖动必须小于半个格位，否则相邻两点会并成一颗星
      const jitter = (hash01(n.id + '#a') - 0.5) * gap * 0.3
      // 相邻子带错开半个格位，避免同角度叠在一条射线上
      const angle = (k + 0.5) * gap + jitter + (band * gap) / 2
      const radius = base + (band - (bands - 1) / 2) * bandStep
      const y = (hash01(n.id + '#y') - 0.5) * thickness * 0.6 + base * 0.04
      positions.set(n.id, {
        x: Math.cos(angle) * radius,
        y,
        z: Math.sin(angle) * radius,
        ring,
        degree: degree.get(n.id) || 0,
        hop: hop.get(n.id) ?? -1
      })
    })
  }

  return {
    positions,
    centerId,
    scale,
    rings: buckets.map((b, i) => ({ r: RING_RADII[i] * scale, count: b.length }))
  }
}

// 节点在屏幕上的直径（像素基准），度数加权，中心节点最亮最大
export function nodeSize(entry, isCenter) {
  // 度数加权但收敛得快：叶子节点也要看得见，否则图看起来只有中心一颗星
  if (isCenter) return 9
  return 4 + Math.min(3.5, (entry.degree || 0) * 0.6)
}
