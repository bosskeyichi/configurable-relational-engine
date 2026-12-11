// scripts/check-demo-annotations.mjs
// 校验两份标注演示数据：企业项目协作网络、医院排班冲突检测。
//
// 为什么单独成脚本：这两份数据是页面指标的唯一依据，标注写错不会让任何代码抛错，
// 只会让页面算出一个看着合理、实际没依据的数。冲突条数与预期对不上时，
// 页面仍然显示「4 项冲突」，没人知道预期本来是几项。
//
// 文件名带 annotated 是门禁约定，不是随手起的名：check-scene-packs.mjs 第 216 行
// 用 !/annotated/i.test(f) 把标注语料排除在「场景演示数据集」之外，
// 那里要求 demo/ 下的文件名与场景清单集合相等。标注语料若不带这个标记，
// 会被当成 enterprise-collab、hospital-shift 两个新场景，门禁直接判失败。
import { existsSync, readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const demoDir = resolve(root, 'config', 'engine', 'demo')
const ENTERPRISE = resolve(demoDir, 'enterprise-collab-annotated.demo.json')
const HOSPITAL = resolve(demoDir, 'hospital-shift-annotated.demo.json')

let fail = 0
const check = (name, ok, detail) => {
  console.log((ok ? 'PASS ' : 'FAIL ') + name + (ok || !detail ? '' : ' :: ' + detail))
  if (!ok) fail++
}

// 禁用词与套话用码点拼，避免本文件自身被文案扫描命中（与既有门禁同一做法）
const banned = [
  String.fromCharCode(0x6bd5, 0x8bbe),
  String.fromCharCode(0x8bfe, 0x7a0b, 0x4f5c, 0x4e1a),
  String.fromCharCode(0x5927, 0x4f5c, 0x4e1a),
  String.fromCharCode(0x7b54, 0x8fa9),
  String.fromCharCode(0x6307, 0x5bfc, 0x6559, 0x5e08),
  String.fromCharCode(0x6bd5, 0x4e1a, 0x8bbe, 0x8ba1),
]
const cliches = [
  String.fromCharCode(0x8d4b, 0x80fd),
  String.fromCharCode(0x6253, 0x9020),
  String.fromCharCode(0x7efc, 0x4e0a, 0x6240, 0x8ff0),
]
const emojiRe = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/u

const readJson = (p) => {
  try {
    return { value: JSON.parse(readFileSync(p, 'utf8')), error: null }
  } catch (e) {
    return { value: null, error: e.message }
  }
}

// 文案与结构无关，但对演示数据同样成立：这两份文件会被直接贴进文档与截图
function scanCopy(name, value) {
  const flat = JSON.stringify(value)
  for (const w of banned) check(name + ' 无禁用字样', !flat.includes(w), w)
  for (const w of cliches) check(name + ' 无套话', !flat.includes(w), w)
  check(name + ' 无 emoji', !emojiRe.test(flat))
}

const SLOTS = ['AM', 'PM', 'NIGHT']
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/

/* ==================== 企业：项目协作网络 ==================== */

const entRes = readJson(ENTERPRISE)
check('企业标注数据可解析', entRes.value !== null, entRes.error)
const ent = entRes.value ?? {}

if (entRes.value) {
  const tag = '企业: '
  for (const k of ['sceneId', 'dataAsOf', 'roster', 'entities', 'relations', 'expectations', 'provenance']) {
    check(tag + '顶层字段 ' + k, ent[k] !== undefined, String(ent[k]))
  }
  check(tag + 'sceneId 为 enterprise', ent.sceneId === 'enterprise', String(ent.sceneId))
  check(tag + 'dataAsOf 可解析', !Number.isNaN(Date.parse(ent.dataAsOf)), String(ent.dataAsOf))
  scanCopy(tag.trim(), ent)

  const entities = Array.isArray(ent.entities) ? ent.entities : []
  const relations = Array.isArray(ent.relations) ? ent.relations : []
  const byId = new Map(entities.map((e) => [String(e.id), e]))
  const employees = entities.filter((e) => e.type === 'employee')
  const projects = entities.filter((e) => e.type === 'project')

  check(tag + '员工 8 名', employees.length === 8, String(employees.length))
  check(tag + '项目 3 个', projects.length === 3, String(projects.length))
  check(tag + '实体 id 唯一', byId.size === entities.length, entities.length - byId.size + ' 个重复')
  check(tag + 'roster 覆盖全部员工', employees.every((e) => (ent.roster ?? []).some((r) => r.employeeId === e.id)))

  // 关系端点必须能解析到实体：悬空端点在页面上表现为「项目没有成员」，与真空项目长得一样
  const dangling = relations.filter((r) => !byId.has(String(r.from?.id)) || !byId.has(String(r.to?.id)))
  check(tag + '关系端点均可解析', dangling.length === 0, dangling.map((r) => r.type).join(','))
  const badEnds = relations.filter((r) => {
    const f = byId.get(String(r.from?.id))?.type
    const t = byId.get(String(r.to?.id))?.type
    if (r.type === 'WORKS_ON') return !(f === 'employee' && t === 'project')
    if (r.type === 'MEMBER_OF') return !(f === 'employee' && t === 'department')
    if (r.type === 'COLLABORATES') return !(f === 'employee' && t === 'employee')
    return false
  })
  check(tag + '关系端点类型正确', badEnds.length === 0, badEnds.map((r) => r.type).join(','))
  const selfLoop = relations.filter((r) => r.type === 'COLLABORATES' && String(r.from.id) === String(r.to.id))
  check(tag + '协作边无自环', selfLoop.length === 0, String(selfLoop.length))

  // 协作边去重：同一对员工存两条会让密度超过 1
  const pairKey = (a, b) => [String(a), String(b)].sort().join('|')
  const collabKeys = relations.filter((r) => r.type === 'COLLABORATES').map((r) => pairKey(r.from.id, r.to.id))
  check(tag + '协作边无重复', new Set(collabKeys).size === collabKeys.length, String(collabKeys.length))

  const worksOn = relations.filter((r) => r.type === 'WORKS_ON')
  const projectsOf = new Map()
  for (const r of worksOn) {
    const e = String(r.from.id)
    if (!projectsOf.has(e)) projectsOf.set(e, new Set())
    projectsOf.get(e).add(String(r.to.id))
  }
  const degree = new Map()
  for (const r of relations.filter((x) => x.type === 'COLLABORATES')) {
    for (const id of [String(r.from.id), String(r.to.id)]) degree.set(id, (degree.get(id) ?? 0) + 1)
  }

  // 员工属性复算：页面按这些属性算「人均项目数」，对不上就是编的数
  const onboardOf = new Map((ent.roster ?? []).map((r) => [r.employeeId, r.onboardDate]))
  const monthsBetween = (from, to) => {
    const [fy, fm, fd] = String(from).split('-').map(Number)
    const [ty, tm, td] = String(to).slice(0, 10).split('-').map(Number)
    let m = (ty - fy) * 12 + (tm - fm)
    if (td < fd) m -= 1
    return m
  }
  const scoreRule = String(ent.scoreRule ?? '')
  check(tag + '声明了 performanceScore 复算规则', scoreRule.length > 0)
  const badProjectCount = employees.filter((e) => e.attributes?.projectCount !== (projectsOf.get(String(e.id))?.size ?? 0))
  check(tag + 'projectCount 等于参与项目数', badProjectCount.length === 0, badProjectCount.map((e) => e.id).join(','))
  const badCollab = employees.filter((e) => e.attributes?.collabCount !== (degree.get(String(e.id)) ?? 0))
  check(tag + 'collabCount 等于去重协作邻居数', badCollab.length === 0, badCollab.map((e) => e.id).join(','))
  const badTenure = employees.filter((e) => e.attributes?.tenureMonths !== monthsBetween(onboardOf.get(e.id), ent.dataAsOf))
  check(tag + 'tenureMonths 与入职日复算一致', badTenure.length === 0, badTenure.map((e) => e.id).join(','))
  const badScore = employees.filter((e) => {
    const expect = Math.min(100, Math.round((60 + 3 * e.attributes.collabCount + 0.25 * e.attributes.tenureMonths) * 10) / 10)
    return Math.abs(e.attributes.performanceScore - expect) > 1e-9
  })
  check(tag + 'performanceScore 与复算规则一致', badScore.length === 0, badScore.map((e) => e.id).join(','))
  const badMemberCount = projects.filter((p) => {
    const actual = worksOn.filter((r) => String(r.to.id) === String(p.id)).length
    return p.attributes?.memberCount !== actual
  })
  check(tag + '项目 memberCount 等于成员数', badMemberCount.length === 0, badMemberCount.map((p) => p.id).join(','))

  // 结构断言：这是本份数据存在的理由，改坏了就等于退化成随机连边
  const membersOf = (pid) => new Set(worksOn.filter((r) => String(r.to.id) === pid).map((r) => String(r.from.id)))
  const internalEdges = (pid) => {
    const m = membersOf(pid)
    return relations.filter((r) => r.type === 'COLLABORATES'
      && m.has(String(r.from.id)) && m.has(String(r.to.id))).length
  }
  const densityOf = (pairs, members) => (members < 2 ? null : pairs / ((members * (members - 1)) / 2))

  const p300 = membersOf('300')
  check(tag + '项目 300 有 5 名成员', p300.size === 5, String(p300.size))
  check(tag + '项目 300 成员两两相连（10 条内部协作边）', internalEdges('300') === 10, String(internalEdges('300')))
  check(tag + '项目 300 协作密度为 100%', densityOf(internalEdges('300'), p300.size) === 1, String(densityOf(internalEdges('300'), p300.size)))

  const p301 = membersOf('301')
  check(tag + '项目 301 有 3 名成员', p301.size === 3, String(p301.size))
  const p301Density = densityOf(internalEdges('301'), p301.size)
  check(tag + '项目 301 密度在 0 与 1 之间（部分连通）', p301Density > 0 && p301Density < 1, String(p301Density))

  // 单人项目：密度必须是 null（页面显示 —），不能是 0。
  // 0 的含义是「两个人之间没有协作」，一个人根本不存在配对，两者不能混成同一个数。
  const p302 = membersOf('302')
  check(tag + '项目 302 只有 1 名成员', p302.size === 1, String(p302.size))
  const p302Density = densityOf(internalEdges('302'), p302.size)
  check(tag + '项目 302 密度为 null 而不是 0', p302Density === null, String(p302Density))
  check(tag + 'expectations 记录单人项目密度为 null', ent.expectations?.singleMemberProject?.density === null,
    String(ent.expectations?.singleMemberProject?.density))

  // 跨项目协作：两端员工各自参与的项目集合必须有交集为空的对，否则「跨项目」是自说自话
  const crossEdges = relations.filter((r) => r.type === 'COLLABORATES').filter((r) => {
    const a = projectsOf.get(String(r.from.id)) ?? new Set()
    const b = projectsOf.get(String(r.to.id)) ?? new Set()
    return ![...a].some((p) => b.has(p))
  })
  check(tag + '跨项目协作边至少 2 条', crossEdges.length >= 2, String(crossEdges.length))
  const crossMembers = [...new Set(crossEdges.flatMap((r) => [String(r.from.id), String(r.to.id)]))].sort()
  check(tag + '跨项目协作成员与 expectations 一致',
    JSON.stringify(crossMembers) === JSON.stringify([...(ent.expectations?.crossProjectMembers ?? [])].sort()),
    crossMembers.join(','))
  check(tag + '跨项目协作边条数与 expectations 一致',
    crossEdges.length === ent.expectations?.crossProjectCollabEdgeCount, String(crossEdges.length))
  check(tag + '协作边总数与 expectations 一致',
    collabKeys.length === ent.expectations?.collabEdgeCount, String(collabKeys.length))

  // 期望值本身也要复算一遍，否则改坏了 expectations 与数据一起漂移，检查形同虚设
  for (const row of ent.expectations?.projects ?? []) {
    const actualMembers = membersOf(row.id).size
    const actualEdges = internalEdges(row.id)
    const actualDensity = densityOf(actualEdges, actualMembers)
    check(tag + 'expectations 项目 ' + row.id + ' 成员数可复算', row.memberCount === actualMembers, String(row.memberCount) + ' vs ' + actualMembers)
    check(tag + 'expectations 项目 ' + row.id + ' 协作边数可复算', row.internalCollabEdges === actualEdges, String(row.internalCollabEdges) + ' vs ' + actualEdges)
    check(tag + 'expectations 项目 ' + row.id + ' 密度可复算', row.density === actualDensity, String(row.density) + ' vs ' + String(actualDensity))
  }

  // 没有复算口径的属性一个都不许出现：出现了就说明有人凭感觉填了数。
  // 白名单按实体类型分开写，合成一个集合会让「员工带了项目字段」这种错位也通过。
  const allowedByType = {
    employee: new Set(['tenureMonths', 'projectCount', 'collabCount', 'performanceScore']),
    department: new Set(['headcount', 'avgTenure']),
    project: new Set(['memberCount']),
  }
  const extra = entities.flatMap((e) => Object.keys(e.attributes ?? {})
    .filter((k) => !(allowedByType[e.type] ?? new Set()).has(k))
    .map((k) => e.type + '.' + k))
  check(tag + '实体属性只含可复算字段', extra.length === 0, extra.slice(0, 8).join(','))

  // 部门与项目上的汇总属性同样要复算：它们是页面上「部门人均在职」与「项目人数」的直接来源。
  // 部门成员按 MEMBER_OF 边取，不按 roster 里的 deptCode 取——两边一致本身也要查。
  const departments = entities.filter((e) => e.type === 'department')
  const memberOfDept = new Map()
  for (const r of relations.filter((x) => x.type === 'MEMBER_OF')) {
    const d = String(r.to.id)
    if (!memberOfDept.has(d)) memberOfDept.set(d, new Set())
    memberOfDept.get(d).add(String(r.from.id))
  }
  const badHeadcount = departments.filter((e) => e.attributes?.headcount !== (memberOfDept.get(String(e.id))?.size ?? 0))
  check(tag + '部门 headcount 等于 MEMBER_OF 成员数', badHeadcount.length === 0, badHeadcount.map((e) => e.id).join(','))
  const badAvgTenure = departments.filter((e) => {
    const ids = memberOfDept.get(String(e.id)) ?? new Set()
    const members = employees.filter((x) => ids.has(String(x.id)))
    if (!members.length) return true
    const avg = members.reduce((s, x) => s + x.attributes.tenureMonths, 0) / members.length
    return Math.abs(e.attributes.avgTenure - Math.round(avg * 10) / 10) > 1e-9
  })
  check(tag + '部门 avgTenure 等于成员平均在职月数', badAvgTenure.length === 0, badAvgTenure.map((e) => e.id).join(','))
  const rosterDeptMismatch = (ent.roster ?? []).filter((r) => {
    const rel = relations.filter((x) => x.type === 'MEMBER_OF' && String(x.from.id) === r.employeeId)
    return rel.length !== 1 || String(rel[0].to.id) !== r.deptCode
  })
  check(tag + 'roster 的 deptCode 与 MEMBER_OF 边一致', rosterDeptMismatch.length === 0, rosterDeptMismatch.map((r) => r.employeeId).join(','))
  check(tag + '未编造协作权重', relations.every((r) => r.type !== 'COLLABORATES' || r.properties?.weight === undefined))
}

/* ==================== 医院：排班冲突检测 ==================== */

const hosRes = readJson(HOSPITAL)
check('医院标注数据可解析', hosRes.value !== null, hosRes.error)
const hos = hosRes.value ?? {}

if (hosRes.value) {
  const tag = '医院: '
  for (const k of ['sceneId', 'dataAsOf', 'doctors', 'departments', 'entities', 'expectations', 'provenance']) {
    check(tag + '顶层字段 ' + k, hos[k] !== undefined, String(hos[k]))
  }
  check(tag + 'sceneId 为 hospital', hos.sceneId === 'hospital', String(hos.sceneId))
  scanCopy(tag.trim(), hos)

  const entities = Array.isArray(hos.entities) ? hos.entities : []
  const byId = new Map(entities.map((e) => [String(e.id), e]))
  const doctors = entities.filter((e) => e.type === 'doctor')
  const depts = entities.filter((e) => e.type === 'department')

  /* 排班挂在 doctor.attributes.shifts 下，不是独立实体。
   * 原因：医院场景包没有声明 shift 实体类型，加载器遍历 entities 时遇到未声明的 type
   * 会直接抛异常，整份数据都灌不进去。页面 ConflictView 的第二取数来源正是
   * doctor.props.shifts，所以这个结构才是端到端能走通的那个。
   * 展平成带 doctorId 的扁平记录后，下面的冲突复算与页面口径一致。 */
  const shiftEntities = entities.filter((e) => e.type === 'shift')
  check(tag + '不声明独立 shift 实体（场景包未声明该类型）', shiftEntities.length === 0, String(shiftEntities.length))
  check(tag + '声明了排班来源字段', hos.shiftSource === 'doctor.attributes.shifts', String(hos.shiftSource))

  const shifts = doctors.flatMap((d) => {
    const list = Array.isArray(d.attributes?.shifts) ? d.attributes.shifts : []
    return list.map((s, i) => ({ id: d.id + '#' + (i + 1), attributes: { ...s, doctorId: String(d.id) } }))
  })
  const noShifts = doctors.filter((d) => !Array.isArray(d.attributes?.shifts) || d.attributes.shifts.length === 0)
  check(tag + '每名医生都带排班明细数组', noShifts.length === 0, noShifts.map((d) => d.id).join(','))

  check(tag + '医生 6 名', doctors.length === 6, String(doctors.length))
  check(tag + '科室 3 个', depts.length === 3, String(depts.length))
  check(tag + '排班记录不少于 12 条', shifts.length >= 12, String(shifts.length))
  check(tag + '实体 id 唯一', byId.size === entities.length, entities.length - byId.size + ' 个重复')

  const deptCodes = new Set(depts.map((d) => String(d.id)))
  const doctorIds = new Set(doctors.map((d) => String(d.id)))
  const badFields = shifts.filter((s) => {
    const a = s.attributes ?? {}
    return !a.doctorId || !a.deptCode || !a.shiftDate || !a.shiftSlot
  })
  check(tag + '排班字段齐全（doctorId/deptCode/shiftDate/shiftSlot）', badFields.length === 0, badFields.map((s) => s.id).join(','))

  // 医生节点上的 deptCode 与各条排班的 deptCode 必须一致：
  // 不一致时页面按排班的科室分组、医生行按节点属性显示，两边会各说各话
  const deptDrift = doctors.filter((d) => {
    const list = Array.isArray(d.attributes?.shifts) ? d.attributes.shifts : []
    return list.some((s) => String(s.deptCode) !== String(d.attributes?.deptCode))
  })
  check(tag + '排班的 deptCode 与医生节点一致', deptDrift.length === 0, deptDrift.map((d) => d.id).join(','))
  const badRef = shifts.filter((s) => !doctorIds.has(String(s.attributes?.doctorId)) || !deptCodes.has(String(s.attributes?.deptCode)))
  check(tag + '排班的医生与科室均可解析', badRef.length === 0, badRef.map((s) => s.id).join(','))
  const badDate = shifts.filter((s) => !DATE_RE.test(String(s.attributes?.shiftDate)) || Number.isNaN(Date.parse(s.attributes.shiftDate)))
  check(tag + 'shiftDate 为可解析的 YYYY-MM-DD', badDate.length === 0, badDate.map((s) => s.id).join(','))
  const badSlot = shifts.filter((s) => !SLOTS.includes(String(s.attributes?.shiftSlot)))
  check(tag + 'shiftSlot 取值在 AM/PM/NIGHT', badSlot.length === 0, badSlot.map((s) => s.attributes?.shiftSlot).join(','))
  const dupShift = new Set(shifts.map((s) => [s.attributes.doctorId, s.attributes.shiftDate, s.attributes.shiftSlot].join('|')))
  check(tag + '同一医生同日同时段不重复登记', dupShift.size === shifts.length, String(shifts.length - dupShift.size) + ' 条重复')

  // 页面字段候选表兜底：ConflictView 的科室候选字段不含 deptCode、时段候选字段不含 shiftSlot，
  // 缺了 deptName / shiftName 时页面取不到科室与时段，两类冲突都不会触发，
  // 而界面只会显示「未发现冲突」——这种失败看起来和「排班干净」完全一样。
  const noDeptName = shifts.filter((s) => !s.attributes?.deptName)
  check(tag + '排班带 deptName（页面科室候选字段不含 deptCode）', noDeptName.length === 0, noDeptName.map((s) => s.id).join(','))
  const noShiftName = shifts.filter((s) => !s.attributes?.shiftName)
  check(tag + '排班带 shiftName（页面时段候选字段不含 shiftSlot）', noShiftName.length === 0, noShiftName.map((s) => s.id).join(','))
  const deptNameMismatch = shifts.filter((s) => {
    const d = byId.get(String(s.attributes?.deptCode))
    return !d || d.name !== s.attributes?.deptName
  })
  check(tag + 'deptName 与科室实体一致', deptNameMismatch.length === 0, deptNameMismatch.map((s) => s.id).join(','))

  // 按页面口径复算两类冲突
  const deptSlot = new Map()
  const doctorDay = new Map()
  for (const s of shifts) {
    const a = s.attributes
    const k1 = [a.deptName, a.shiftDate, a.shiftName].join('|')
    if (!deptSlot.has(k1)) deptSlot.set(k1, [])
    deptSlot.get(k1).push(a.doctorId)
    const k2 = [a.doctorId, a.shiftDate].join('|')
    if (!doctorDay.has(k2)) doctorDay.set(k2, [])
    doctorDay.get(k2).push(a.shiftName)
  }
  const rule1 = [...deptSlot.entries()]
    .map(([k, ids]) => ({ k, ids: [...new Set(ids)] }))
    .filter((x) => x.ids.length >= 2)
    .map((x) => {
      const [dept, shiftDate, shiftName] = x.k.split('|')
      return { kind: '同科室同时段多人', dept, shiftDate, shiftName, doctors: x.ids.sort() }
    })
  const rule2 = [...doctorDay.entries()]
    .filter(([, v]) => v.length >= 2)
    .map(([k, v]) => {
      const [doctorId, shiftDate] = k.split('|')
      return { kind: '单人同日多班', doctorId, shiftDate, shiftNames: [...new Set(v)] }
    })

  check(tag + '同科室同时段多人至少 2 例', rule1.length >= 2, String(rule1.length))
  check(tag + '同一医生同日多班至少 2 例', rule2.length >= 2, String(rule2.length))
  check(tag + '冲突总数与 expectations 一致',
    rule1.length + rule2.length === hos.expectations?.totalConflictCount,
    String(rule1.length + rule2.length) + ' vs ' + String(hos.expectations?.totalConflictCount))
  check(tag + '两类冲突条数分别与 expectations 一致',
    rule1.length === hos.expectations?.conflictCountByKind?.sameDeptSameSlot
    && rule2.length === hos.expectations?.conflictCountByKind?.sameDoctorSameDay,
    JSON.stringify({ sameDeptSameSlot: rule1.length, sameDoctorSameDay: rule2.length }))

  // 冲突明细逐项对账：只比条数时，把一处冲突挪到别的科室、别的日期也照样通过
  const norm = (c) => JSON.stringify(c, Object.keys(c).sort())
  const expectAll = (hos.expectations?.conflicts ?? []).map((c) => norm({ ...c, doctors: c.doctors ? [...c.doctors].sort() : undefined, shiftNames: c.shiftNames ? [...c.shiftNames].sort() : undefined }))
  const actualAll = [...rule1, ...rule2].map((c) => norm({ ...c, doctors: c.doctors ? [...c.doctors].sort() : undefined, shiftNames: c.shiftNames ? [...c.shiftNames].sort() : undefined }))
  check(tag + '冲突明细与 expectations 逐项一致',
    JSON.stringify(expectAll.sort()) === JSON.stringify(actualAll.sort()),
    '预期 ' + expectAll.length + ' 项 / 实算 ' + actualAll.length + ' 项')

  // 干净对照：登记的干净医生与干净日期，复算后必须一条冲突都不沾
  const conflictedDoctors = new Set([...rule1.flatMap((c) => c.doctors), ...rule2.map((c) => c.doctorId)])
  const conflictedDays = new Set([...rule1.map((c) => c.shiftDate), ...rule2.map((c) => c.shiftDate)])
  const declaredCleanDoctors = hos.expectations?.cleanControl?.doctors ?? []
  const declaredCleanDays = hos.expectations?.cleanControl?.days ?? []
  check(tag + '干净对照医生非空', declaredCleanDoctors.length > 0, String(declaredCleanDoctors.length))
  check(tag + '干净对照日期非空', declaredCleanDays.length > 0, String(declaredCleanDays.length))
  const dirtyCleanDoctor = declaredCleanDoctors.filter((id) => conflictedDoctors.has(id))
  check(tag + '干净对照医生确实无冲突', dirtyCleanDoctor.length === 0, dirtyCleanDoctor.join(','))
  const dirtyCleanDay = declaredCleanDays.filter((d) => conflictedDays.has(d))
  check(tag + '干净对照日期确实无冲突', dirtyCleanDay.length === 0, dirtyCleanDay.join(','))

  // 干净排班记录：不属于任何冲突项的记录数必须大于 0，否则「误报为 0」无从验证
  const conflictDoctorDay = new Set([...rule2.map((c) => c.doctorId + '|' + c.shiftDate)])
  const conflictDeptSlot = new Set(rule1.map((c) => [c.dept, c.shiftDate, c.shiftName].join('|')))
  const cleanShifts = shifts.filter((s) => {
    const a = s.attributes
    return !conflictDoctorDay.has(a.doctorId + '|' + a.shiftDate)
      && !conflictDeptSlot.has([a.deptName, a.shiftDate, a.shiftName].join('|'))
  })
  check(tag + '存在不参与任何冲突的排班记录', cleanShifts.length > 0, String(cleanShifts.length))
  check(tag + '干净记录数 = 总记录数 - 冲突涉及记录数',
    cleanShifts.length + shifts.filter((s) => {
      const a = s.attributes
      return conflictDoctorDay.has(a.doctorId + '|' + a.shiftDate)
        || conflictDeptSlot.has([a.deptName, a.shiftDate, a.shiftName].join('|'))
    }).length === shifts.length)
  // 误报为 0 的可验证形式：干净记录逐条单独看，所在科室当日该时段只有它一个人，且该医生当日只有这一班
  const falsePositive = cleanShifts.filter((s) => {
    const a = s.attributes
    const sameSlot = shifts.filter((x) => x.attributes.deptName === a.deptName
      && x.attributes.shiftDate === a.shiftDate && x.attributes.shiftName === a.shiftName)
    const sameDay = shifts.filter((x) => x.attributes.doctorId === a.doctorId && x.attributes.shiftDate === a.shiftDate)
    return sameSlot.length !== 1 || sameDay.length !== 1
  })
  check(tag + '干净记录不会被判成冲突（误报为 0）', falsePositive.length === 0, falsePositive.map((s) => s.id).join(','))

  // 医生汇总属性复算
  const perShiftHours = hos.hoursPerShift
  check(tag + 'hoursPerShift 为正整数', Number.isInteger(perShiftHours) && perShiftHours > 0, String(perShiftHours))
  const badShiftCount = doctors.filter((d) => d.attributes?.shiftCount !== shifts.filter((s) => s.attributes.doctorId === d.id).length)
  check(tag + '医生 shiftCount 等于排班条数', badShiftCount.length === 0, badShiftCount.map((d) => d.id).join(','))
  const badHours = doctors.filter((d) => d.attributes?.dutyHours !== d.attributes.shiftCount * perShiftHours)
  check(tag + '医生 dutyHours 等于班次 × 每班时长', badHours.length === 0, badHours.map((d) => d.id).join(','))
  const badOnCall = doctors.filter((d) => {
    const days = new Set(shifts.filter((s) => s.attributes.doctorId === d.id).map((s) => s.attributes.shiftDate))
    return d.attributes?.onCallDays !== days.size
  })
  check(tag + '医生 onCallDays 等于去重日期数', badOnCall.length === 0, badOnCall.map((d) => d.id).join(','))

  // 没填的字段：与业务无关的属性不该出现占位值
  const allowedDoctor = new Set(['deptCode', 'shiftCount', 'dutyHours', 'onCallDays', 'shifts'])
  const extraDoctor = doctors.flatMap((d) => Object.keys(d.attributes ?? {}).filter((k) => !allowedDoctor.has(k)).map((k) => 'doctor.' + k))
  check(tag + '医生属性只含可复算字段', extraDoctor.length === 0, extraDoctor.join(','))
  check(tag + '科室未编造床位与占用率',
    depts.every((d) => Object.keys(d.attributes ?? {}).length === 0),
    depts.map((d) => Object.keys(d.attributes ?? {}).join('+')).join(','))
}

/* ==================== 与既有门禁的关系 ==================== */

// 标注语料的文件名必须带 annotated：这是 check-scene-packs.mjs 排除它们的唯一依据。
// 去掉标记后，这两份文件会被当成两个新场景，那边立刻判「多出」。
const entName = 'enterprise-collab-annotated.demo.json'
const hosName = 'hospital-shift-annotated.demo.json'
check('企业标注文件名带 annotated 标记', /annotated/i.test(entName), entName)
check('医院标注文件名带 annotated 标记', /annotated/i.test(hosName), hosName)
check('两份标注数据均存在于 demo 目录', existsSync(ENTERPRISE) && existsSync(HOSPITAL))

console.log(fail === 0 ? 'ALL PASS' : 'FAILED ' + fail)
process.exit(fail === 0 ? 0 : 1)
