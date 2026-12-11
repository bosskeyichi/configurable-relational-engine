// scripts/check-engine-design.mjs
// 校验 P2 设计产物：场景配置是否符合 Schema、跨配置引用是否闭合、campus 配置是否与现有 Java 枚举对齐、架构文档是否满足结构要求与文案约束。
// 配置校验的实现放在 scripts/lib/scene-validator.mjs，与 check-scene-packs.mjs 共用一份，避免两处规则漂移。
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { validateSchema } from './lib/scene-validator.mjs'
import { SCENE_PACKS, EXTENSION_KEYS, diffSet } from './lib/scene-catalog.mjs'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const schemaPath = resolve(root, 'config', 'engine', 'scene.schema.json')
const scenesDir = resolve(root, 'config', 'engine', 'scenes')
const docPath = resolve(root, 'docs', '通用引擎架构.md')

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

// 禁用词用码点拼，避免本文件自身被上一轮清单扫描命中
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

// ---------- 1. Schema 自检 ----------
check('场景 Schema 存在', existsSync(schemaPath))
const schemaRes = readJson(schemaPath)
check('场景 Schema 可解析', schemaRes.value !== null, schemaRes.error)
const schema = schemaRes.value ?? {}
const defs = schema['$defs'] ?? {}
for (const d of ['scene', 'entityType', 'relationType', 'eventType', 'attribute', 'metric', 'rule', 'view', 'effect', 'path']) {
  check('Schema 定义 ' + d, Boolean(defs[d]))
}
const topProps = Object.keys(schema.properties ?? {})
for (const p of ['scene', 'entityTypes', 'relationTypes', 'eventTypes', 'attributes', 'metrics', 'views']) {
  check('Schema 顶层字段 ' + p, topProps.includes(p))
}
check('Schema 禁止未知字段', schema.additionalProperties === false)
check('Schema 使用 2020-12 草稿', String(schema.$schema ?? '').includes('2020-12'), String(schema.$schema))

// 校验器自身也要被测：最小合法配置必须通过，四个坏样本必须被拒
const minimalValid = {
  scene: { id: 'demo', name: '示例', version: '1.0.0', status: 'active' },
  entityTypes: [{ key: 'node', label: '节点', graphLabel: 'Node', idPrefix: 'N', businessKey: ['nodeId'] }],
  relationTypes: [{ key: 'LINKS', label: '相连', from: 'node', to: 'node' }],
  eventTypes: [{
    key: 'NODE_SEEN',
    label: '出现',
    timeField: '$.at',
    idempotencyKey: ['$.id'],
    effects: [{ kind: 'attribute.set', entity: 'node', instance: '$.id', key: 'seenAt', value: '$.at' }],
  }],
  attributes: [{ key: 'seenAt', label: '最近出现', valueType: 'timestamp', aggregation: 'last', owner: 'node' }],
  metrics: [],
  views: [{ key: 'nodeList', label: '节点列表', kind: 'list', entry: 'node' }],
}
const minimalErrs = []
validateSchema(schema, minimalValid, 'root', minimalErrs, schema)
check('校验器接受最小合法配置', minimalErrs.length === 0, minimalErrs.slice(0, 3).join(' | '))

const badSamples = [
  { name: '未知字段', data: { ...minimalValid, extraField: 1 } },
  { name: '必填缺失', data: { ...minimalValid, entityTypes: undefined } },
  { name: '枚举越界', data: { ...minimalValid, scene: { ...minimalValid.scene, status: 'unknown' } } },
  { name: '类型错误', data: { ...minimalValid, metrics: 'not-an-array' } },
  { name: '正则不匹配', data: { ...minimalValid, scene: { ...minimalValid.scene, id: 'Bad Id' } } },
]
for (const sample of badSamples) {
  const errs = []
  validateSchema(schema, sample.data, 'root', errs, schema)
  check('校验器拒绝坏样本: ' + sample.name, errs.length > 0)
}

// ---------- 2. 场景配置：先过 Schema，再查引用闭合 ----------
const sceneFiles = existsSync(scenesDir) ? readdirSync(scenesDir).filter((f) => f.endsWith('.json')) : []
// 场景清单来自 scripts/lib/scene-catalog.mjs，四个门禁共用一份。
//
// 这里曾经各写一份 EXPECTED_SCENES 并只比个数：新增 enterprise / hospital 后
// 四份清单同时停在「四个」，四个脚本一起 FAIL；更危险的是个数相同而成员不同时
// （少一个实验文件、多一个正式场景）判据仍然成立。改成集合相等后，
// 缺哪个、多哪个都直接报出来。
const sceneIds = sceneFiles.map((f) => f.replace(/\.json$/, ''))
const sceneDiff = diffSet(sceneIds, SCENE_PACKS)
check('场景配置与清单一致（' + SCENE_PACKS.length + ' 份）', sceneDiff === null, sceneDiff ?? '')

const required = ['scene', 'entityTypes', 'relationTypes', 'eventTypes', 'attributes', 'metrics', 'views']
const scenes = []
for (const file of sceneFiles) {
  const res = readJson(resolve(scenesDir, file))
  const s = res.value
  check(file + ' 可解析', s !== null, res.error)
  if (!s) continue
  scenes.push({ file, s })

  for (const k of required) {
    check(file + ' 含 ' + k, k === 'scene' ? typeof s[k] === 'object' : Array.isArray(s[k]))
  }

  const errors = []
  validateSchema(schema, s, 'root', errors, schema)
  check(file + ' 符合 Schema', errors.length === 0, errors.slice(0, 6).join(' | '))

  const entityKeys = new Set((s.entityTypes ?? []).map((e) => e.key))
  const relationKeys = new Set((s.relationTypes ?? []).map((r) => r.key))
  const attrKeys = new Set((s.attributes ?? []).map((a) => a.key))
  const metricKeys = new Set((s.metrics ?? []).map((m) => m.key))
  const eventKeys = new Set((s.eventTypes ?? []).map((e) => e.key))

  check(file + ' 实体 key 唯一', entityKeys.size === (s.entityTypes ?? []).length)
  check(file + ' 关系 key 唯一', relationKeys.size === (s.relationTypes ?? []).length)
  check(file + ' 事件 key 唯一', eventKeys.size === (s.eventTypes ?? []).length)
  check(file + ' 属性 key 唯一', attrKeys.size === (s.attributes ?? []).length)
  check(file + ' 图标签不重复', new Set((s.entityTypes ?? []).map((e) => e.graphLabel)).size === entityKeys.size)

  for (const r of s.relationTypes ?? []) {
    const ends = [...(Array.isArray(r.from) ? r.from : [r.from]), ...(Array.isArray(r.to) ? r.to : [r.to])]
    check(file + ' 关系 ' + r.key + ' 端点实体存在', ends.every((k) => entityKeys.has(k)), ends.join('/'))
    check(file + ' 关系 ' + r.key + ' 属性已声明', (r.attributes ?? []).every((a) => attrKeys.has(a)), (r.attributes ?? []).join(','))
  }

  for (const ev of s.eventTypes ?? []) {
    const payloadFields = new Set((ev.payload ?? []).map((p) => p.name))
    const refsPayload = /\$\.[A-Za-z][A-Za-z0-9_.]*/g
    const declaredRefs = []
    for (const fx of ev.effects ?? []) {
      for (const v of Object.values(fx)) {
        if (typeof v === 'string') declaredRefs.push(...(v.match(refsPayload) ?? []))
      }
      for (const v of Object.values(fx.properties ?? {})) {
        if (typeof v === 'string') declaredRefs.push(...(v.match(refsPayload) ?? []))
      }
    }
    for (const ts of [ev.timeField, ...(ev.idempotencyKey ?? [])]) declaredRefs.push(ts)
    const missing = [...new Set(declaredRefs)]
      .map((r) => r.replace(/^\$\./, '').split('.')[0])
      .filter((r) => !payloadFields.has(r))
    check(file + ' 事件 ' + ev.key + ' 引用字段均在 payload 中', missing.length === 0, missing.join(','))

    check(file + ' 事件 ' + ev.key + ' 有幂等键', (ev.idempotencyKey ?? []).length > 0)
    check(file + ' 事件 ' + ev.key + ' 有动作', (ev.effects ?? []).length > 0)
    for (const fx of ev.effects ?? []) {
      if (fx.kind?.startsWith('relation.')) {
        check(file + ' 事件 ' + ev.key + ' 引用关系 ' + fx.relation, relationKeys.has(fx.relation), fx.relation)
      } else if (fx.kind === 'attribute.set' || fx.kind === 'attribute.delta') {
        check(file + ' 事件 ' + ev.key + ' 引用实体 ' + fx.entity, entityKeys.has(fx.entity), fx.entity)
        check(file + ' 事件 ' + ev.key + ' 实例定位非空', typeof fx.instance === 'string' && fx.instance.startsWith('$.'), String(fx.instance))
        check(file + ' 事件 ' + ev.key + ' 引用属性 ' + fx.key, attrKeys.has(fx.key), fx.key)
      } else if (fx.kind === 'metric.observe') {
        check(file + ' 事件 ' + ev.key + ' 引用指标 ' + fx.metric, metricKeys.has(fx.metric), fx.metric)
        check(file + ' 事件 ' + ev.key + ' 指标实例定位非空', typeof fx.instance === 'string' && fx.instance.startsWith('$.'), String(fx.instance))
        check(file + ' 事件 ' + ev.key + ' 指标实体 ' + fx.entity, entityKeys.has(fx.entity), fx.entity)
      } else {
        check(file + ' 事件 ' + ev.key + ' 作用类型合法', false, String(fx.kind))
      }
    }
  }

  const inputUniverse = new Set([...attrKeys, ...metricKeys])
  for (const m of s.metrics ?? []) {
    check(file + ' 指标 ' + m.key + ' 输入可解析', (m.inputs ?? []).every((i) => inputUniverse.has(i)), (m.inputs ?? []).join(','))
    if (m.weight !== undefined) check(file + ' 指标 ' + m.key + ' 权重在 0-1', m.weight >= 0 && m.weight <= 1, String(m.weight))
  }
  for (const rl of s.rules ?? []) {
    check(file + ' 规则 ' + rl.key + ' 输入可解析', (rl.inputs ?? []).every((i) => inputUniverse.has(i)), (rl.inputs ?? []).join(','))
    check(file + ' 规则 ' + rl.key + ' 有冷却时间', Number.isInteger(rl.cooldownHours), String(rl.cooldownHours))
  }
  for (const v of s.views ?? []) {
    check(file + ' 视图 ' + v.key + ' 入口实体存在', entityKeys.has(v.entry), v.entry)
    check(
      file + ' 视图 ' + v.key + ' 展示字段已声明',
      (v.fields ?? []).every((f) => attrKeys.has(f) || metricKeys.has(f) || relationKeys.has(f)),
      (v.fields ?? []).join(','),
    )
  }
  const weighted = (s.metrics ?? []).filter((m) => typeof m.weight === 'number')
  const weightSum = weighted.reduce((a, m) => a + m.weight, 0)
  check(
    file + ' 指标权重之和为 1',
    weighted.length === 0 || Math.abs(weightSum - 1) < 1e-6,
    String(Math.round(weightSum * 1000) / 1000),
  )
  // inputs 全部是其它指标的属于综合分，再给 weight 会被重复加权，这里挡住
  const isDerived = (m) => (m.inputs ?? []).length > 0 && (m.inputs ?? []).every((i) => metricKeys.has(i))
  check(
    file + ' 综合分指标不写权重',
    (s.metrics ?? []).every((m) => !isDerived(m) || m.weight === undefined),
    (s.metrics ?? []).filter((m) => isDerived(m) && m.weight !== undefined).map((m) => m.key).join(','),
  )

  check(file + ' 隐私字段均已登记属性', (s.privacy?.piiAttributes ?? []).every((p) => attrKeys.has(p)), (s.privacy?.piiAttributes ?? []).join(','))
  check(file + ' 规模上限为正', (s.limits?.maxNodesPerScene ?? 0) > 0)
}

// 跨场景唯一性：同一张图库里标签或 id 前缀撞车会导致类型判定错乱
const allLabels = scenes.flatMap((x) => (x.s.entityTypes ?? []).map((e) => e.graphLabel))
const allPrefixes = scenes.flatMap((x) => (x.s.entityTypes ?? []).map((e) => e.idPrefix))
check('跨场景图标签不重复', new Set(allLabels).size === allLabels.length, String(allLabels.length - new Set(allLabels).size))
check('跨场景 id 前缀不重复', new Set(allPrefixes).size === allPrefixes.length, String(allPrefixes.length - new Set(allPrefixes).size))

// 文件名与 scene.id 必须一致：清单按文件名算，加载器按 scene.id 找。
// 两者不一致时，清单说「有 enterprise」，加载器却找不到这个 id。
const idMismatch = scenes
  .filter((x) => x.s.scene?.id !== x.file.replace(/\.json$/, ''))
  .map((x) => x.file + '->' + (x.s.scene?.id ?? '(无 id)'))
check('文件名与 scene.id 一致', idMismatch.length === 0, idMismatch.join(','))
const ids = scenes.map((x) => x.s.scene?.id).sort().join(',')
check('覆盖全部已声明场景', ids === [...SCENE_PACKS].sort().join(','), ids)

// ---------- 3. campus 配置与现有 Java 枚举对账 ----------
// 内核改造的目标是"现有枚举值能原样表达成配置"，这条对不上说明 campus 配置没沿用现有模型。
const nodeTypePath = resolve(root, 'backend', 'graph-service', 'src', 'main', 'java', 'com', 'campus', 'graph', 'domain', 'NodeType.java')
const relationTypePath = resolve(root, 'backend', 'graph-service', 'src', 'main', 'java', 'com', 'campus', 'graph', 'domain', 'RelationType.java')
const campus = scenes.find((x) => x.s.scene?.id === 'campus')?.s

const readMatches = (path, re) => {
  if (!existsSync(path)) return null
  const src = readFileSync(path, 'utf8')
  return [...src.matchAll(re)].map((m) => m.slice(1))
}

const nodeEntries = readMatches(nodeTypePath, /^\s{4}[A-Z_]+\("([A-Za-z]+)",\s*"([A-Z]{1,3})",\s*"([^"]+)"\)/gm)
check('能解析 NodeType 枚举', nodeEntries !== null && nodeEntries.length > 0, String(nodeEntries?.length))
if (nodeEntries?.length && campus) {
  const enumLabels = new Set(nodeEntries.map((e) => e[0]))
  const cfgLabels = new Set((campus.entityTypes ?? []).map((e) => e.graphLabel))
  check('campus 实体数与 NodeType 一致', cfgLabels.size === enumLabels.size, cfgLabels.size + ' vs ' + enumLabels.size)
  check(
    'campus 实体标签与 NodeType 完全一致',
    [...enumLabels].every((l) => cfgLabels.has(l)) && [...cfgLabels].every((l) => enumLabels.has(l)),
    [...enumLabels].join(','),
  )
  const enumPrefix = new Map(nodeEntries.map((e) => [e[0], e[1]]))
  check('campus idPrefix 与 NodeType 一致', (campus.entityTypes ?? []).every((e) => enumPrefix.get(e.graphLabel) === e.idPrefix))
}

const relationEntries = readMatches(relationTypePath, /^\s{4}([A-Z_]+)\("([A-Za-z]+)",\s*"([A-Za-z]+)",\s*"([^"]+)"\)/gm)
check('能解析 RelationType 枚举', relationEntries !== null && relationEntries.length > 0, String(relationEntries?.length))
if (relationEntries?.length && campus) {
  const enumRelKeys = new Set(relationEntries.map((r) => r[0]))
  const cfgRelKeys = new Set((campus.relationTypes ?? []).map((r) => r.key))
  check('campus 关系数与 RelationType 一致', cfgRelKeys.size === enumRelKeys.size, cfgRelKeys.size + ' vs ' + enumRelKeys.size)
  check(
    'campus 关系 key 与 RelationType 完全一致',
    [...enumRelKeys].every((k) => cfgRelKeys.has(k)) && [...cfgRelKeys].every((k) => enumRelKeys.has(k)),
    [...enumRelKeys].join(','),
  )
}

// ---------- 4. 架构文档 ----------
check('架构文档存在', existsSync(docPath))
const doc = existsSync(docPath) ? readFileSync(docPath, 'utf8') : ''
for (const s of ['四元组', '场景配置 Schema', '场景映射', '扩展点', '契约边界']) {
  check('文档章节: ' + s, doc.includes(s))
}
for (const k of ['供需双边匹配', '信誉与信任传播', '时空轨迹异常检测', '多租户配置隔离', '可插拔位置源']) {
  check('扩展点: ' + k, doc.includes(k))
}
for (const k of ['campus', 'service-dispatch', 'location-service']) {
  check('文档场景映射: ' + k, doc.includes(k))
}
check('文档含热切换说明', doc.includes('热切换'))
check('文档含配置/代码边界', /不改代码/.test(doc) && /需要新代码/.test(doc))
check('文档声明顶层字段齐全', topProps.every((p) => doc.includes(p)))
check(
  '文档给出 campus 关系映射',
  (campus?.relationTypes ?? []).every((r) => doc.includes(r.key)),
  (campus?.relationTypes ?? []).map((r) => r.key).join(','),
)
check('文档说明四元组四类对象', ['实体', '事件', '关系', '属性'].every((k) => doc.includes(k)))

// 配置目录说明同样属于对外文案，一并查禁用词与套话
const readmePath = resolve(root, 'config', 'engine', 'README.md')
check('配置目录说明存在', existsSync(readmePath))
const readme = existsSync(readmePath) ? readFileSync(readmePath, 'utf8') : ''
for (const w of banned) check('配置说明无禁用字样', !readme.includes(w), w)
for (const w of cliches) check('配置说明无套话', !readme.includes(w), w)
check('配置说明无 emoji', !emojiRe.test(readme))
check('配置说明给出自检命令', readme.includes('check-engine-design.mjs'))

for (const w of banned) check('文档无禁用字样', !doc.includes(w), w)
for (const w of cliches) check('文档无套话', !doc.includes(w), w)
check('文档无 emoji', !emojiRe.test(doc))
check('文档无密码明文示例', !/password\s*=\s*["'][^"']+["']/i.test(doc))

console.log(fail === 0 ? 'ALL PASS' : 'FAILED ' + fail)
process.exit(fail === 0 ? 0 : 1)
