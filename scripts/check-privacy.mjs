// scripts/check-privacy.mjs
// R4 轻量隐私计算的静态自检：默认关闭、参数合法、脱敏能力在位、场景文件里不夹带隐私开关。
// 只做静态断言；随机噪声的统计性质由 ScenePrivacyTest 覆盖（那里能拿到真值区间）。
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { SCENE_PACKS, diffSet } from './lib/scene-catalog.mjs'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const engineDir = join(root, 'backend/graph-service/src/main/java/com/campus/graph/engine')
const testPath = join(root, 'backend/graph-service/src/test/java/com/campus/graph/engine/ScenePrivacyTest.java')
const runtimePath = join(root, 'config/engine/runtime.json')
const scenesDir = join(root, 'config/engine/scenes')

let pass = 0
const fails = []
const check = (name, ok, detail) => {
  if (ok) pass++
  else fails.push(name + (detail ? ' -> ' + detail : ''))
}
const read = (p) => readFileSync(p, 'utf8')

// 1. 四个能力类就位
for (const f of ['PrivacyGuard.java', 'ScenePrivacy.java', 'SensitiveMasker.java', 'DataLevel.java']) {
  check('隐私类存在 ' + f, existsSync(join(engineDir, f)))
}

const guard = existsSync(join(engineDir, 'PrivacyGuard.java')) ? read(join(engineDir, 'PrivacyGuard.java')) : ''
check('扰动器支持关闭态', guard.includes('DISABLED'))
check('扰动器噪声尺度按 epsilon 反比', guard.includes('sensitivity / epsilon'))
check('扰动器拒绝非法 epsilon', guard.includes('epsilon 必须是大于 0'))
check('计数扰动不为负', guard.includes('Math.max(0L'))
check('比例扰动裁剪到 0 到 1', guard.includes('Math.min(noisy, 1d)'))

const masker = existsSync(join(engineDir, 'SensitiveMasker.java')) ? read(join(engineDir, 'SensitiveMasker.java')) : ''
for (const m of ['maskPhone', 'maskEmail', 'maskName', 'maskIdCard', 'maskCoordinate', 'hash', 'aggregate']) {
  check('脱敏函数在位 ' + m, masker.includes(m))
}
check('未知脱敏动作回落到掩码', masker.includes('default -> mask(value)'))
check('通用掩码长度不跟随原文', /value\.charAt\(0\) \+ "\*\*\*\*"/.test(masker))

const level = existsSync(join(engineDir, 'DataLevel.java')) ? read(join(engineDir, 'DataLevel.java')) : ''
for (const l of ['PUBLIC', 'INTERNAL', 'SENSITIVE', 'PII']) {
  check('数据分级含 ' + l, level.includes(l))
}
check('分级可从属性推导', level.includes('public static DataLevel of('))
check('分级可比较高低', level.includes('atLeast'))

const facade = existsSync(join(engineDir, 'ScenePrivacy.java')) ? read(join(engineDir, 'ScenePrivacy.java')) : ''
check('门面提供关闭态', facade.includes('disabled()') && facade.includes('PrivacyGuard.DISABLED'))
check('脱敏在关闭时不生效', facade.includes('!config.enabled()'))
check('对外描述不含种子', !/out\.put\("seed"/.test(facade))
check('未知属性按 PII 处理', facade.includes('DataLevel.PII'))

// 2. 运行时配置：默认关闭且参数合法
check('运行时配置存在', existsSync(runtimePath))
let runtime = {}
try {
  runtime = JSON.parse(read(runtimePath))
} catch (e) {
  check('运行时配置可解析', false, e.message)
}
const priv = runtime.privacy ?? {}
check('运行时配置含 privacy 段', Boolean(runtime.privacy))
check('隐私扰动默认关闭', priv.enabled === false, String(priv.enabled))
check('epsilon 为大于 0 的有限数', typeof priv.epsilon === 'number' && priv.epsilon > 0 && Number.isFinite(priv.epsilon), String(priv.epsilon))
check('sensitivity 为大于 0 的有限数', typeof priv.sensitivity === 'number' && priv.sensitivity > 0, String(priv.sensitivity))
check('maskAction 取值已登记', ['mask', 'hash', 'aggregate', 'none'].includes(priv.maskAction), String(priv.maskAction))
check('运行时配置无明文密钥', !/(amapKey|password|secret|token)\s*:\s*"[A-Za-z0-9_\-]{8,}"/i.test(read(runtimePath)))

// 3. 加载器：参数在解析期校验
const loader = read(join(engineDir, 'SceneConfigLoader.java'))
check('加载器解析 privacy 段', loader.includes('parsePrivacy'))
check('加载器校验 epsilon', loader.includes('privacy.epsilon 必须是大于 0'))
check('加载器校验 maskAction', loader.includes('privacy.maskAction 只能取'))
check('运行时配置带隐私字段', /record RuntimeConfig\([^)]*PrivacyConfig privacy\)/s.test(loader))
check('缺 privacy 段按关闭处理', loader.includes('PrivacyConfig.disabled()'))

// 4. 场景文件不夹带隐私开关：开关是部署能力，写进场景会让同一份配置跨环境表现不同
const sceneFiles = readdirSync(scenesDir).filter((f) => f.endsWith('.json'))
// 场景清单来自 scripts/lib/scene-catalog.mjs（与另外三个门禁共用）。
// 此前各写一份且只比个数：新增 enterprise / hospital 后四份清单一起过期。
const privacySceneDiff = diffSet(sceneFiles.map((f) => f.replace(/\.json$/, '')), SCENE_PACKS)
check('场景配置与清单一致（' + SCENE_PACKS.length + ' 份）', privacySceneDiff === null, privacySceneDiff ?? '')
for (const f of sceneFiles) {
  const text = read(join(scenesDir, f))
  check(f + ' 不含 epsilon', !/"epsilon"/.test(text))
  check(f + ' 不含 privacy.enabled', !/"privacy"\s*:\s*\{[^}]*"enabled"/s.test(text))
}

// 5. 单测覆盖点
check('隐私单测存在', existsSync(testPath))
const test = existsSync(testPath) ? read(testPath) : ''
for (const name of [
  'disabledKeepsValues',
  'noiseIsReproduciblePerKey',
  'smallerEpsilonMeansLargerNoise',
  'countNeverNegative',
  'ratioStaysInRange',
  'maskPhoneAndEmail',
  'dataLevelFromAttribute',
  'noneStillMasksPii',
  'runtimeWithoutPrivacyIsDisabled',
  'runtimeRejectsBadEpsilon',
  'repoRuntimeDefaultsToDisabled',
]) {
  check('单测含 ' + name, test.includes(name))
}
// 噪声值本身不可断言：写死一个具体噪声的测试换种子就整片失败，且证明不了任何性质
// 关闭态断言等值是对的（原样返回）；开启态只断言区间与单调性，不写死具体噪声
const disabledBlock = test.slice(test.indexOf('void disabledKeepsValues'), test.indexOf('void disabledKeepsMapIdentity'))
check('单测覆盖关闭态等值返回', /assertEquals\(1234\.0d,\s*guard\.perturb/.test(disabledBlock))
check('单测断言噪声区间', test.includes('assertTrue(strong > weak * 5'))
check('单测断言计数非负', test.includes('assertTrue(guard.perturbCount(0L'))

// 6. 文案纪律
const banned = [
  String.fromCharCode(0x6bd5, 0x8bbe),
  String.fromCharCode(0x8bfe, 0x7a0b, 0x4f5c, 0x4e1a),
  String.fromCharCode(0x7b54, 0x8fa9),
]
const cliches = [String.fromCharCode(0x8d4b, 0x80fd), String.fromCharCode(0x6253, 0x9020)]
const emojiRe = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/u
for (const f of ['PrivacyGuard.java', 'ScenePrivacy.java', 'SensitiveMasker.java', 'DataLevel.java']) {
  const p = join(engineDir, f)
  if (!existsSync(p)) continue
  const text = read(p)
  for (const w of banned) check(f + ' 无禁用字样', !text.includes(w), w)
  for (const w of cliches) check(f + ' 无套话', !text.includes(w), w)
  check(f + ' 无 emoji', !emojiRe.test(text))
}

console.log('')
console.log(pass + ' PASS / ' + fails.length + ' FAIL')
if (fails.length > 0) {
  for (const f of fails) console.log('FAIL ' + f)
  process.exit(1)
}
console.log('ALL PASS')
