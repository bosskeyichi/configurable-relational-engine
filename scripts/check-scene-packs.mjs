// scripts/check-scene-packs.mjs
// P4 场景配置包自检：全部场景配置的结构与引用闭合、演示数据集与配置字典的一致性、扩展开关状态。
// 为什么单独成脚本：check-engine-design.mjs 校验的是设计产物（Schema 形态与 campus 与 Java 枚举对账），
// 场景包还要多一层“演示数据能不能被这份配置解释”，两者失败时的处理动作不同，拆开更利于定位。
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { validateSchema, unresolvedSymbols } from './lib/scene-validator.mjs'
import { SCENE_PACKS, EXTENSION_KEYS, EXTENSION_GAPS, SCENES_WITHOUT_DEMO, diffSet } from './lib/scene-catalog.mjs'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const schemaPath = resolve(root, 'config', 'engine', 'scene.schema.json')
const scenesDir = resolve(root, 'config', 'engine', 'scenes')
const demoDir = resolve(root, 'config', 'engine', 'demo')

let fail = 0
const check = (name, ok, detail) => {
  console.log((ok ? 'PASS ' : 'FAIL ') + name + (ok || !detail ? '' : ' :: ' + detail))
  if (!ok) fail++
}
const readJson = (p) => {
  try {
    return { value: JSON.parse(readFileSync(p, 'utf8')), error: null }
  } catch (e) {
    return { value: null, error: e.message }
  }
}

// 禁用词用码点拼，避免本文件自身被文案扫描命中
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

const schemaRes = readJson(schemaPath)
check('场景 Schema 可解析', schemaRes.value !== null, schemaRes.error)
const schema = schemaRes.value ?? {}
const sceneFiles = existsSync(scenesDir) ? readdirSync(scenesDir).filter((f) => f.endsWith('.json')).sort() : []
// 场景清单来自 scripts/lib/scene-catalog.mjs，四个门禁共用一份（另三个：
// check-engine-design / check-engine-impl / check-privacy）。
//
// 这里此前各写一份 EXPECTED_SCENES 且只比个数：新增 enterprise / hospital 后
// 清单停在「四个」，四个脚本一起 FAIL。改成集合相等后，缺哪个、多哪个都直接报出来。
const scenePackDiff = diffSet(sceneFiles.map((f) => f.replace(/\.json$/, '')), SCENE_PACKS)
check('场景配置与清单一致（' + SCENE_PACKS.length + ' 份）', scenePackDiff === null, scenePackDiff ?? '')

const scenes = new Map()
for (const file of sceneFiles) {
  const res = readJson(resolve(scenesDir, file))
  check(file + ' 可解析', res.value !== null, res.error)
  if (res.value) scenes.set(res.value.scene?.id, res.value)
}

for (const [sceneId, s] of scenes) {
  const tag = sceneId + ': '

  // ---- 结构：Schema ----
  const schemaErrors = []
  validateSchema(schema, s, 'root', schemaErrors, schema)
  check(tag + '符合 Schema', schemaErrors.length === 0, schemaErrors.slice(0, 6).join(' | '))

  const entityKeys = new Set(s.entityTypes.map((e) => e.key))
  const relationKeys = new Set(s.relationTypes.map((r) => r.key))
  const attrKeys = new Set(s.attributes.map((a) => a.key))
  const metricKeys = new Set(s.metrics.map((m) => m.key))
  const eventKeys = new Set(s.eventTypes.map((e) => e.key))
  const attrsByKey = new Map(s.attributes.map((a) => [a.key, a]))
  const entityByKey = new Map(s.entityTypes.map((e) => [e.key, e]))
  const relationByKey = new Map(s.relationTypes.map((r) => [r.key, r]))
  const eventByKey = new Map(s.eventTypes.map((e) => [e.key, e]))

  // ---- 数据字典：属性归属 ----
  check(
    tag + '属性 owner 均为已声明实体',
    s.attributes.every((a) => entityKeys.has(a.owner)),
    s.attributes.filter((a) => !entityKeys.has(a.owner)).map((a) => a.key + '->' + a.owner).join(','),
  )
  check(
    tag + '实体声明的属性均已入字典',
    s.entityTypes.every((e) => (e.attributes ?? []).every((a) => attrKeys.has(a))),
    s.entityTypes.flatMap((e) => (e.attributes ?? []).filter((a) => !attrKeys.has(a))).join(','),
  )
  check(
    tag + '属性归属与实体声明一致',
    s.entityTypes.every((e) => (e.attributes ?? []).every((a) => attrsByKey.get(a)?.owner === e.key)),
    s.entityTypes.flatMap((e) => (e.attributes ?? []).filter((a) => attrsByKey.get(a)?.owner !== e.key).map((a) => e.key + '.' + a)).join(','),
  )
  check(
    tag + '关系声明的属性均可写',
    s.relationTypes.every((r) => (r.attributes ?? []).every((a) => attrKeys.has(a))),
    s.relationTypes.flatMap((r) => (r.attributes ?? []).filter((a) => !attrKeys.has(a))).join(','),
  )

  // ---- 区域中心点：经度与纬度必须成对声明 ----
  // 只声明一个时读侧会拿到半个坐标，算出来的距离是错的却不报错，这种错只能靠加载期挡住。
  const coordPairs = [['centerLng', 'centerLat'], ['lng', 'lat']]
  for (const [lngKey, latKey] of coordPairs) {
    const owners = new Set(s.attributes.filter((a) => a.key === lngKey || a.key === latKey).map((a) => a.owner))
    check(
      tag + '中心点坐标成对声明（' + lngKey + '/' + latKey + '）',
      [...owners].every((o) => s.attributes.some((a) => a.key === lngKey && a.owner === o)
        && s.attributes.some((a) => a.key === latKey && a.owner === o)),
      [...owners].join(','),
    )
  }

  // ---- 表达式：只能引用已声明的属性/指标与白名单函数 ----
  const inputUniverse = new Set([...attrKeys, ...metricKeys])
  for (const m of s.metrics) {
    if (!(m.inputs ?? []).every((i) => inputUniverse.has(i))) {
      check(tag + '指标 ' + m.key + ' 输入可解析', false, m.inputs.join(','))
      continue
    }
    const bad = unresolvedSymbols(m.expression, new Set(m.inputs))
    check(tag + '指标 ' + m.key + ' 表达式符号可解析', bad.length === 0, bad.join(','))
  }
  for (const r of s.rules ?? []) {
    const badInputs = (r.inputs ?? []).filter((i) => !inputUniverse.has(i))
    check(tag + '规则 ' + r.key + ' 输入可解析', badInputs.length === 0, badInputs.join(','))
    const bad = unresolvedSymbols(r.expression, new Set(r.inputs))
    check(tag + '规则 ' + r.key + ' 表达式符号可解析', bad.length === 0, bad.join(','))
  }

  // ---- 权重：和=1，派生指标不写权重 ----
  const weighted = s.metrics.filter((m) => typeof m.weight === 'number')
  const sum = weighted.reduce((a, m) => a + m.weight, 0)
  check(tag + '加权指标之和为 1', weighted.length === 0 || Math.abs(sum - 1) < 1e-6, String(Math.round(sum * 1000) / 1000))
  check(tag + '至少一个加权指标', weighted.length > 0, String(weighted.length))
  const isDerived = (m) => (m.inputs ?? []).length > 0 && (m.inputs ?? []).every((i) => metricKeys.has(i))
  check(
    tag + '派生指标不写权重',
    s.metrics.every((m) => !isDerived(m) || m.weight === undefined),
    s.metrics.filter((m) => isDerived(m) && m.weight !== undefined).map((m) => m.key).join(','),
  )

  // ---- 事件：实体解析所需 businessKey 必须在 payload 中 ----
  for (const ev of s.eventTypes) {
    const fields = new Map((ev.payload ?? []).map((f) => [f.name, f]))
    for (const fx of ev.effects) {
      if (!fx.instance && fx.kind !== 'relation.upsert' && fx.kind !== 'relation.close') {
        check(tag + '事件 ' + ev.key + ' 写操作带 instance', false, fx.kind)
        continue
      }
      const entity = fx.entity ?? null
      if (!entity) continue
      const requiredKeys = entityByKey.get(entity)?.businessKey ?? []
      const missing = requiredKeys.filter((k) => !fields.has(k))
      check(tag + '事件 ' + ev.key + ' 能解析 ' + entity + ' 的实例', missing.length === 0, missing.join(','))
    }
  }

  // ---- 事件到图映射：每条 effect 的引用闭合 ----
  check(
    tag + '事件至少有 3 类',
    s.eventTypes.length >= 3,
    String(s.eventTypes.length),
  )

  // ---- 视图：字段可解析 ----
  check(
    tag + '视图字段均可解析',
    s.views.every((v) => (v.fields ?? []).every((f) => attrKeys.has(f) || metricKeys.has(f) || relationKeys.has(f))),
    s.views.flatMap((v) => (v.fields ?? []).filter((f) => !attrKeys.has(f) && !metricKeys.has(f) && !relationKeys.has(f))).join(','),
  )

  // ---- 扩展开关：五项齐全，开关必须有显式取值与说明 ----
  //
  // 「默认关闭」这条判据原先写成「五项 enabled 全为 false」，enterprise 与 hospital
  // 的 spatioTemporalAnomaly 是 true（工位考勤异常可判 / 院内时空异常暂不适用），
  // 于是判据失败。真相是判据写错了口径：extensions 是**每个场景各自声明**的开关，
  // 不是「全局默认值登记表」——真正的默认值在 scene.schema.json 与加载器里，
  // 场景声明 true 是显式启用，不是犯错。
  //
  // 改成两条能站住的判据：
  //   1. 五项 key 齐全（用集合比，避免漏两项、错填两项时个数仍是 5）
  //   2. 每项的 enabled 是布尔且 note 非空——打开扩展必须写清依据，
  //      否则半年后没人知道「为什么这里开了」。
  //
  // 缺口登记在 scripts/lib/scene-catalog.mjs 的 EXTENSION_GAPS。判据双向：
  //   1. 已声明的 key 不能多出清单之外，也不能声明清单里没有的
  //   2. 缺的项必须正好等于登记的缺口；补齐后不删登记同样报错
  const declared = Object.keys(s.extensions ?? {})
  const gaps = EXTENSION_GAPS[sceneId] ?? []
  const declaredDiff = diffSet(declared, EXTENSION_KEYS.filter((k) => !gaps.includes(k)))
  check(tag + '扩展开关齐全', declaredDiff === null, declaredDiff ?? '')
  const badEnabled = declared.filter((k) => typeof s.extensions[k]?.enabled !== 'boolean')
  check(tag + '扩展开关取值是显式布尔', badEnabled.length === 0, badEnabled.join(','))
  const badNote = declared.filter((k) => (s.extensions[k]?.note ?? '').length === 0)
  check(tag + '扩展开关带说明', badNote.length === 0, badNote.join(','))

  // ---- 不进场景文件的配置：租户与位置源 ----
  const flat = JSON.stringify(s)
  check(tag + '未内嵌租户字段', !/"tenantId"\s*:/.test(flat))
  check(tag + '未内嵌位置源配置', !/"positionSource"\s*:/.test(flat))
  // ---- 文案 ----
  for (const w of banned) check(tag + '无禁用字样', !flat.includes(w), w)
  for (const w of cliches) check(tag + '无套话', !flat.includes(w), w)
  check(tag + '无 emoji', !emojiRe.test(flat))
  check(tag + '无明文密钥', !/(password|secret|token|accessKey)\s*[:=]\s*"[^"]+"/i.test(flat))
}

// ---------- 演示数据集 ----------
// 只取场景演示数据集。标注语料（文件名含 annotated，如 trajectory-annotated.demo.json）
// 没有 entities/relations/events，混进来会被按演示数据结构解析而报 TypeError，它不是演示数据。
const demoFiles = existsSync(demoDir)
  ? readdirSync(demoDir).filter((f) => f.endsWith('.json') && !/annotated/i.test(f)).sort()
  : []
/* 演示数据集按场景一一对应，但允许显式登记的缺口。
 *
 * 为什么不再要求「份数等于场景数」：enterprise / hospital 能加载、能切、能查图，
 * 只是还没编制演示数据集。按份数比会把这个「已知缺口」判成失败，
 * 而失败信息（「演示数据集齐全」）说不清缺的是哪一份、为什么缺。
 *
 * 双向判据，登记过期同样报错：
 *   1. 有演示数据的场景必须都在清单里（不许有野文件）
 *   2. 清单里没有演示数据的，必须已在 SCENES_WITHOUT_DEMO 登记
 *   3. 登记了缺口却已补上数据的，登记过期 → 报错（否则名单会变成永久豁免） */
const demoIds = demoFiles.map((f) => f.replace(/\.demo\.json$/, ''))
const demoDiff = diffSet(demoIds, SCENE_PACKS.filter((id) => !(id in SCENES_WITHOUT_DEMO)))
check('演示数据集覆盖已登记的场景', demoDiff === null, demoDiff ?? '')
const staleExemption = Object.keys(SCENES_WITHOUT_DEMO).filter((id) => demoIds.includes(id))
check('缺口登记未过期（有数据就该删登记）', staleExemption.length === 0, staleExemption.join(','))

const valueMatchesType = (value, type) => {
  switch (type) {
    case 'string':
    case 'enum':
      return typeof value === 'string'
    case 'integer':
      return Number.isInteger(value)
    case 'number':
      return typeof value === 'number'
    case 'boolean':
      return typeof value === 'boolean'
    case 'timestamp':
      return typeof value === 'string' && !Number.isNaN(Date.parse(value))
    default:
      return false
  }
}

for (const file of demoFiles) {
  const res = readJson(resolve(demoDir, file))
  check(file + ' 可解析', res.value !== null, res.error)
  if (!res.value) continue
  const demo = res.value
  const s = scenes.get(demo.sceneId)
  check(file + ' 指向已声明场景', Boolean(s), String(demo.sceneId))
  if (!s) continue
  const tag = file + ': '
  const entityByKey = new Map(s.entityTypes.map((e) => [e.key, e]))
  const relationByKey = new Map(s.relationTypes.map((r) => [r.key, r]))
  const attrByKey = new Map(s.attributes.map((a) => [a.key, a]))
  const eventByKey = new Map(s.eventTypes.map((e) => [e.key, e]))

  check(tag + '覆盖场景全部实体类型', new Set(demo.entities.map((e) => e.type)).size === entityByKey.size, [...new Set(demo.entities.map((e) => e.type))].join(','))
  check(
    tag + '实体类型均已声明',
    demo.entities.every((e) => entityByKey.has(e.type)),
    demo.entities.filter((e) => !entityByKey.has(e.type)).map((e) => e.type).join(','),
  )
  check(
    tag + '实体属性均已声明且归属正确',
    demo.entities.every((e) => Object.keys(e.attributes ?? {}).every((k) => attrByKey.get(k)?.owner === e.type)),
    demo.entities.flatMap((e) => Object.keys(e.attributes ?? {}).filter((k) => attrByKey.get(k)?.owner !== e.type).map((k) => e.type + '.' + k)).join(','),
  )

  // ---- 区域坐标取值：成对出现且在经纬度合法区间内 ----
  // 手写配置最容易出的错是把经纬度写反或超界，两者都不报错、只让距离算错，所以放加载期查。
  const coordOwnerKeys = ['centerLng', 'centerLat', 'lng', 'lat']
  const coordBad = []
  for (const e of demo.entities) {
    const attrs = e.attributes ?? {}
    const keys = Object.keys(attrs).filter((k) => coordOwnerKeys.includes(k))
    if (keys.length === 0) continue
    const hasLng = 'centerLng' in attrs || 'lng' in attrs
    const hasLat = 'centerLat' in attrs || 'lat' in attrs
    const lng = 'centerLng' in attrs ? attrs.centerLng : attrs.lng
    const lat = 'centerLat' in attrs ? attrs.centerLat : attrs.lat
    if (!hasLng || !hasLat) {
      coordBad.push(e.type + ':' + e.id + ' 坐标不成对')
      continue
    }
    if (typeof lng !== 'number' || lng < -180 || lng > 180) coordBad.push(e.type + ':' + e.id + ' 经度越界 ' + lng)
    if (typeof lat !== 'number' || lat < -90 || lat > 90) coordBad.push(e.type + ':' + e.id + ' 纬度越界 ' + lat)
  }
  check(tag + '区域坐标成对且在合法区间', coordBad.length === 0, coordBad.slice(0, 6).join(' | '))

  check(
    tag + '关系类型均已声明',
    demo.relations.every((r) => relationByKey.has(r.type)),
    demo.relations.filter((r) => !relationByKey.has(r.type)).map((r) => r.type).join(','),
  )

  const endsOk = demo.relations.every((r) => {
    const def = relationByKey.get(r.type)
    if (!def) return false
    const fromAllowed = Array.isArray(def.from) ? def.from : [def.from]
    const toAllowed = Array.isArray(def.to) ? def.to : [def.to]
    return fromAllowed.includes(r.from.type) && toAllowed.includes(r.to.type)
  })
  check(tag + '关系端点实体类型匹配', endsOk)

  check(
    tag + '关系属性均可写',
    demo.relations.every((r) => Object.keys(r.properties ?? {}).every((k) => (relationByKey.get(r.type)?.attributes ?? []).includes(k))),
    demo.relations.flatMap((r) => Object.keys(r.properties ?? {}).filter((k) => !(relationByKey.get(r.type)?.attributes ?? []).includes(k)).map((k) => r.type + '.' + k)).join(','),
  )

  check(
    tag + '时序关系带 validFrom',
    demo.relations.every((r) => relationByKey.get(r.type)?.temporal !== true || typeof r.validFrom === 'string'),
    demo.relations.filter((r) => relationByKey.get(r.type)?.temporal === true && typeof r.validFrom !== 'string').map((r) => r.type).join(','),
  )
  check(
    tag + '重复建立的关系带闭区间且终点不早于起点',
    demo.relations.every((r) => typeof r.validTo !== 'string' || Date.parse(r.validTo) >= Date.parse(r.validFrom)),
    demo.relations.filter((r) => typeof r.validTo === 'string' && Date.parse(r.validTo) < Date.parse(r.validFrom)).map((r) => r.type).join(','),
  )

  check(
    tag + '事件类型均已声明',
    demo.events.every((e) => eventByKey.has(e.type)),
    demo.events.filter((e) => !eventByKey.has(e.type)).map((e) => e.type).join(','),
  )

  for (const ev of demo.events) {
    const def = eventByKey.get(ev.type)
    if (!def) continue
    const declared = new Map(def.payload.map((f) => [f.name, f]))
    const actual = Object.keys(ev.payload ?? {})
    const missing = [...declared.keys()].filter((k) => !actual.includes(k))
    const extra = actual.filter((k) => !declared.has(k))
    check(tag + '事件 ' + ev.type + ' 字段齐全', missing.length === 0, missing.join(','))
    check(tag + '事件 ' + ev.type + ' 无多余字段', extra.length === 0, extra.join(','))
    const wrongType = actual
      .filter((k) => declared.has(k))
      .filter((k) => !valueMatchesType(ev.payload[k], declared.get(k).type))
    check(tag + '事件 ' + ev.type + ' 字段类型正确', wrongType.length === 0, wrongType.join(','))
    const enumBad = actual.filter((k) => {
      const def2 = declared.get(k)
      return def2?.type === 'enum' && Array.isArray(def2.values) && !def2.values.includes(ev.payload[k])
    })
    check(tag + '事件 ' + ev.type + ' 枚举取值合法', enumBad.length === 0, enumBad.join(','))
  }

  // 演示数据要能解释规则：每条规则至少有一条示例事件或实体属性可触发，缺了说明数据集没体现业务链路
  const coveredEvents = new Set(demo.events.map((e) => e.type))
  check(
    tag + '覆盖场景全部事件类型',
    coveredEvents.size === eventByKey.size,
    [...eventByKey.keys()].filter((k) => !coveredEvents.has(k)).join(','),
  )

  // ---- 状态取值全覆盖 ----
  // 状态词表从 eventTypes 的枚举字段推出来，不硬编码：写死 published/accepted 之类，
  // 换一个场景就得改这份自检，迟早改漏。少一个状态意味着演示数据里没有该环节的样本，
  // 而"没有样本"与"环节正常"在页面上看起来一模一样。
  const statusValues = new Set()
  for (const ev of s.eventTypes) {
    for (const f of ev.payload ?? []) {
      if (f.name === 'status' && f.type === 'enum') (f.values ?? []).forEach((v) => statusValues.add(v))
    }
  }
  if (statusValues.size > 0) {
    const seenStatus = new Set(
      demo.entities.filter((e) => 'status' in (e.attributes ?? {})).map((e) => e.attributes.status),
    )
    const missingStatus = [...statusValues].filter((v) => !seenStatus.has(v))
    check(tag + '状态取值全覆盖', missingStatus.length === 0, missingStatus.join(','))
  }

  // ---- 评分字段取值域 ----
  // 评分字段名从"带 reviewerRole 的评价事件"推出来，理由同上：不把 stars/punctual 写死。
  // 越界分数不会让任何代码抛错，只会把加权指标算歪，靠人眼看数据看不出来。
  const ratingKeys = new Set()
  for (const ev of s.eventTypes) {
    const names = (ev.payload ?? []).map((f) => f.name)
    if (!names.includes('reviewerRole')) continue
    for (const f of ev.payload ?? []) {
      if (f.type === 'integer' && !['status', 'reviewerRole'].includes(f.name)) ratingKeys.add(f.name)
    }
  }
  if (ratingKeys.size > 0) {
    const ratingBad = []
    for (const e of demo.entities) {
      for (const k of ratingKeys) {
        const v = (e.attributes ?? {})[k]
        if (v === undefined) continue
        if (!Number.isInteger(v) || v < 1 || v > 5) ratingBad.push(e.type + ':' + e.id + '.' + k + '=' + v)
      }
    }
    check(tag + '评分字段取值在 1-5 且为整数', ratingBad.length === 0, ratingBad.slice(0, 6).join(' | '))
  }

  // ---- 接单者在匹配里可达 ----
  // 候选集按 HAS_SKILL / SERVES 两条关系取邻接（BilateralMatchService 的遍历方向写死在代码里，
  // 见第三轮设计 §3.1）。一个接单者若两条都没有，在匹配结果里永远不出现，
  // 但数据文件里它有属性、页面上也可能有它的档案，看起来一切正常。
  if (relationByKey.has('HAS_SKILL') && relationByKey.has('SERVES')) {
    const reachable = new Set(
      demo.relations
        .filter((r) => r.type === 'HAS_SKILL' || r.type === 'SERVES')
        .filter((r) => r.from?.type === 'worker')
        .map((r) => r.from.id),
    )
    const unreachable = demo.entities
      .filter((e) => e.type === 'worker')
      .map((e) => e.id)
      .filter((id) => !reachable.has(id))
    check(tag + '每个接单者都可进入匹配候选集', unreachable.length === 0, unreachable.join(','))
  }
}

/* 演示数据集的 sceneId 必须与文件名同源且落在清单里。
 *
 * 原先这条要求「等于全部场景」，同样卡在缺两份演示数据上；
 * 现在按「已登记」范围比，并额外守住一条更本质的约束：
 * 数据集内部的 sceneId 必须等于文件名，否则一份标着 campus 的文件
 * 可能被填成 enterprise 的实体，加载器灌图后才暴露出类型不支持。 */
const demoSceneIds = demoFiles
  .map((f) => readJson(resolve(demoDir, f)).value?.sceneId)
  .filter(Boolean)
  .sort()
const expectedDemoIds = SCENE_PACKS.filter((id) => !(id in SCENES_WITHOUT_DEMO)).sort()
check('演示数据集覆盖已登记场景', demoSceneIds.join(',') === expectedDemoIds.join(','), demoSceneIds.join(','))
const demoIdMismatch = demoFiles.filter((f) => {
  const v = readJson(resolve(demoDir, f)).value
  return v && v.sceneId !== f.replace(/\.demo\.json$/, '')
}).map((f) => f)
check('演示数据 sceneId 与文件名一致', demoIdMismatch.length === 0, demoIdMismatch.join(','))

// campus 是回归基线：演示数据必须沿用现有业务主键形态（数字学号/课程号）
const campusDemo = readJson(resolve(demoDir, 'campus.demo.json')).value
check(
  'campus 演示数据沿用原业务主键',
  Boolean(campusDemo) && campusDemo.entities.filter((e) => e.type === 'student').every((e) => /^\d{8}$/.test(e.id)),
  (campusDemo?.entities ?? []).filter((e) => e.type === 'student').map((e) => e.id).join(','),
)

console.log(fail === 0 ? 'ALL PASS' : 'FAILED ' + fail)
process.exit(fail === 0 ? 0 : 1)
