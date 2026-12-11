// scripts/check-engine-impl.mjs
// P3 配置驱动内核的实现自检：检查加载器/热切换/类型抽象是否真的落地，
// 以及是否守住了 P2 定的边界（配置能覆盖什么、哪里必须写代码）。
// 只做静态检查；运行期行为由 graph-service 的 SceneConfigTest 覆盖。
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { validateSchema } from './lib/scene-validator.mjs'
import { SCENE_PACKS, EXTENSION_KEYS, EXTENSION_GAPS, diffSet } from './lib/scene-catalog.mjs'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const engineDir = join(root, 'backend/graph-service/src/main/java/com/campus/graph/engine')
const domainDir = join(root, 'backend/graph-service/src/main/java/com/campus/graph/domain')
const daoDir = join(root, 'backend/graph-service/src/main/java/com/campus/graph/dao')
const testDir = join(root, 'backend/graph-service/src/test/java/com/campus/graph')
const configDir = join(root, 'config/engine')

let pass = 0
const fails = []
const check = (name, ok, detail) => {
  if (ok) {
    pass++
  } else {
    fails.push(name + (detail ? ' -> ' + detail : ''))
  }
}
const read = (p) => readFileSync(p, 'utf8')
const listJava = (dir) => readdirSync(dir).filter((f) => f.endsWith('.java'))

// 1. 内核文件就位
const required = [
  'SceneModel.java',
  'SceneConfigLoader.java',
  'SceneSchemaValidator.java',
  'SceneRegistry.java',
  'SceneExpression.java',
  'SceneCalculator.java',
  'SceneConfigException.java',
  'GraphSceneTypes.java',
]
for (const f of required) {
  check('内核类存在 ' + f, existsSync(join(engineDir, f)))
}

// 2. 类型抽象：存储层不再直接依赖枚举签名
const store = read(join(daoDir, 'GraphStore.java'))
check('存储接口用 GraphTypeRef', store.includes('GraphTypeRef'))
check('存储接口用 RelationTypeRef', store.includes('RelationTypeRef'))
check('存储接口不再出现 NodeType 参数', !/\bNodeType\b\s+\w+,/.test(store))
for (const f of ['GraphTypeRef.java', 'RelationTypeRef.java', 'GraphTypeCatalog.java', 'SceneTypeRef.java', 'SceneRelationTypeRef.java']) {
  check('领域抽象存在 ' + f, existsSync(join(domainDir, f)))
}
check('NodeType 实现 GraphTypeRef', read(join(domainDir, 'NodeType.java')).includes('implements GraphTypeRef'))
check('RelationType 实现 RelationTypeRef', read(join(domainDir, 'RelationType.java')).includes('implements RelationTypeRef'))

// 3. 五步校验顺序：Schema -> 引用闭合 -> 权重，且失败不产出模型
const loader = read(join(engineDir, 'SceneConfigLoader.java'))
// 按调用名匹配，不写死实参名。
// 原判据写的是 checkReferences(model, issues)，但加载器里的局部变量已改名为 parsed
// （SceneConfigLoader.java:134 是 checkReferences(parsed, issues)），
// 于是 idxRefs=-1、idxWeight=-1，两条判据都判失败——而实际调用顺序是对的。
// 判据盯着实参名，实参名一改就假红；盯着调用名，重构变量名不会误报。
const idxSchema = loader.indexOf('schemaValidator().validate(')
const idxRefs = loader.indexOf('checkReferences(')
const idxWeight = loader.indexOf('checkMetricWeights(')
check('加载器先做 Schema 校验', idxSchema >= 0)
check('加载器再做引用闭合', idxRefs > idxSchema)
check('加载器最后校验权重口径', idxWeight > idxRefs)
check('加载失败抛异常而不返回半成品', loader.includes('throw new SceneConfigException'))

// 4. 硬约束：属性/指标写入必须带 instance
check('属性作用校验 instance', /属性作用缺少实例定位 instance/.test(loader))
check('指标作用校验 instance', /指标作用缺少实例定位 instance/.test(loader))

// 5. 热切换：双缓冲 + 回滚 + 审计 + 不可热切换字段拦截
const registry = read(join(engineDir, 'SceneRegistry.java'))
check('注册表保留上一版本', registry.includes('previous'))
check('注册表提供回滚', registry.includes('rollback'))
check('注册表记录切换审计', registry.includes('auditTrail'))
check('注册表拦截 graphLabel 变更', registry.includes('graphLabel'))
check('切换失败不改线上状态', registry.includes('verifyHotSwitchable(current, next)'))

// 6. 控制器提供场景热切换 API
const controllerPath = join(root, 'backend/graph-service/src/main/java/com/campus/graph/controller/SceneController.java')
check('场景控制器存在', existsSync(controllerPath))
if (existsSync(controllerPath)) {
  const ctrl = read(controllerPath)
  for (const p of ['/current', '/list', '/audit', '/switch', '/rollback']) {
    check('场景接口含 ' + p, ctrl.includes('"' + p + '"'))
  }
  check('切换接口要内部令牌', ctrl.includes('X-Internal-Token'))
  check('接口不回传密钥值', !/resolveAmapKey\(\)/.test(ctrl))
}

// 7. 表达式只支持登记过的函数，不执行任意代码
const expr = read(join(engineDir, 'SceneExpression.java'))
check('表达式只用 min/max', expr.includes('"min".equals') && expr.includes('"max".equals'))
check('表达式缺值报错', expr.includes('无值'))
check('表达式拒绝未登记函数', expr.includes('不支持的函数'))

// 8. 校验关键字两边一致（Java 与 scripts/lib/scene-validator.mjs）
const javaValidator = read(join(engineDir, 'SceneSchemaValidator.java'))
const keywords = ['minItems', 'minLength', 'maxLength', 'pattern', 'minimum', 'maximum', 'enum', 'oneOf', 'additionalProperties', 'required', 'properties', 'items']
for (const k of keywords) {
  check('Java 校验器支持 ' + k, javaValidator.includes('"' + k + '"'))
}
const mjsValidator = read(join(root, 'scripts/lib/scene-validator.mjs'))
for (const k of keywords) {
  check('脚本校验器支持 ' + k, mjsValidator.includes('schema.' + k) || mjsValidator.includes('[' + "'" + k + "'" + ']'))
}

// 9. 场景文件仍符合 Schema，且不含租户/位置源字段
const schema = JSON.parse(read(join(configDir, 'scene.schema.json')))
const sceneFiles = readdirSync(join(configDir, 'scenes')).filter((f) => f.endsWith('.json'))
// 场景清单来自 scripts/lib/scene-catalog.mjs（与 check-engine-design / check-privacy /
// check-scene-packs 共用）。此前四份清单各写一份且只比个数，新增 enterprise / hospital 后一起过期。
const implSceneDiff = diffSet(sceneFiles.map((f) => f.replace(/\.json$/, '')), SCENE_PACKS)
check('场景配置与清单一致（' + SCENE_PACKS.length + ' 份）', implSceneDiff === null, implSceneDiff ?? '')
for (const f of sceneFiles) {
  const text = read(join(configDir, 'scenes', f))
  const json = JSON.parse(text)
  const errs = []
  validateSchema(schema, json, '$', errs, schema)
  check(f + ' 仍符合 Schema', errs.length === 0, errs.slice(0, 3).join(' | '))
  check(f + ' 不含 tenantId', !/"tenantId"/.test(text))
  check(f + ' 不含 positionSource', !/"positionSource"/.test(text))
  // 五项扩展开关必须齐全：config/engine/README.md 约定「五项扩展开关放 extensions 且默认关闭」，
  // 少写一项不会报错，只会在运行期按默认值静默降级——这正是加载期要挡的类型。
  // 判据按 key 集合比，不比个数：漏两项、错填两项时个数可能仍是 5。
  // 缺口按 scripts/lib/scene-catalog.mjs 的 EXTENSION_GAPS 登记，判据双向（见该文件的说明）。
  const ext = json.extensions ?? {}
  const gaps = EXTENSION_GAPS[f.replace(/\.json$/, '')] ?? []
  const extDiff = diffSet(Object.keys(ext), EXTENSION_KEYS.filter((k) => !gaps.includes(k)))
  check(f + ' 含五项扩展开关', extDiff === null, extDiff ?? '')
}

// 10. 校园仍为默认场景
const runtimeOrLoader = loader
check('默认场景为 campus', /DEFAULT_TENANT/.test(runtimeOrLoader) && runtimeOrLoader.includes('"campus"'))

// 11. 内核里不得出现 if (scene == "xxx") 这类分支
const banned = /(if|switch)\s*\(?[^\n]*(sceneId|scene)[^\n]*("campus"|"service-dispatch"|"location-service")/
for (const dir of [engineDir, domainDir]) {
  for (const f of listJava(dir)) {
    check('无按场景写分支 ' + f, !banned.test(read(join(dir, f))))
  }
}

// 11b. 事件执行器：一整条写路径都在，且没有按场景写分支
const executorPath = join(engineDir, 'SceneEffectExecutor.java')
check('事件执行器存在', existsSync(executorPath))
if (existsSync(executorPath)) {
  const ex = read(executorPath)
  for (const kind of ['relation.upsert', 'relation.close', 'attribute.set', 'attribute.delta', 'metric.observe']) {
    check('执行器处理 ' + kind, ex.includes('"' + kind + '"'))
  }
  check('执行器用整批事务', ex.includes('applyBatch'))
  check('执行器走持久幂等', ex.includes('tryClaim') && ex.includes('markApplied'))
  check('执行器不自己重试', !/for \(int retry|while \(.*retry/i.test(ex))
  check('关边不删边', !ex.includes('deleteEdges'))
  check('relation.upsert 不自动建点', !/relation\.upsert[\s\S]{0,600}upsertNode\(/.test(ex))
}
check('批量写入类型存在', existsSync(join(domainDir, 'GraphEffectBatch.java')))
check('路径求值存在', existsSync(join(engineDir, 'EffectPathResolver.java')))
check('幂等键存在', existsSync(join(engineDir, 'SceneEventKey.java')))
check('事件日志 DAO 存在', existsSync(join(daoDir, 'EventLogDao.java')))
const storeText = read(join(daoDir, 'GraphStore.java'))
for (const m of ['upsertEdgeVersioned', 'closeEdge', 'setNodeProperty', 'incrementNodeProperty', 'applyBatch', 'nodeExists']) {
  check('存储接口含 ' + m, storeText.includes(m))
}
const sqlText = read(join(root, 'backend/graph-service/src/main/resources/schema-graph.sql'))
check('event_log 表已声明', sqlText.includes('event_log'))
check('event_key 唯一索引', sqlText.includes('uk_event_key'))

// 12. 测试覆盖加载、切换、表达式与回归
const testText = read(join(testDir, 'engine/SceneConfigTest.java'))
for (const name of ['loadsAllScenes', 'rejectsUnknownField', 'rejectsDanglingRelation', 'rejectsMissingInstance', 'hotSwitchAndRollback', 'rejectsLabelChange', 'expressionRejectsBadInput', 'calculatorUsesConfig', 'campusIsBaseline']) {
  check('引擎测试含 ' + name, testText.includes(name))
}
const execTestPath = join(testDir, 'engine/SceneEffectExecutorTest.java')
check('执行器测试存在', existsSync(execTestPath))
if (existsSync(execTestPath)) {
  const exTest = read(execTestPath)
  for (const name of ['temporalEdgeKeepsSegments', 'closeOnlyNewestOpenSegment', 'attributeDeltaAccumulates',
    'missingEndpointRollsBackWholeBatch', 'idempotency', 'everyConfiguredEventExecutes']) {
    check('执行器测试含 ' + name, exTest.includes(name))
  }
}
check('回归测试仍在', existsSync(join(testDir, 'GraphServiceSmokeTest.java')))

console.log('')
console.log(pass + ' PASS / ' + fails.length + ' FAIL')
if (fails.length > 0) {
  for (const f of fails) {
    console.log('FAIL ' + f)
  }
  process.exit(1)
}
console.log('ALL PASS')
