// 行业方案页的能力声明与就绪引导。
//
// 医护端截图暴露的两个问题都源于「口径没有数据来源」：
//   1. 场景配置没声明 ui.capabilities，页面只能显示「本场景未声明额外能力」；
//   2. 算法未就绪的 60004 被原样糊进结果区，用户不知道下一步做什么。
// 这两条用静态断言钉住：改回硬编码口径或直接透传错误码都会在这里失败。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(here, '..', '..')
const read = (p) => readFileSync(join(repoRoot, p), 'utf8')
const readJson = (p) => JSON.parse(read(p))
const has = (text, needle, msg) => assert.equal(text.includes(needle), true, msg || '缺少：' + needle)
const notHas = (text, needle, msg) => assert.equal(text.includes(needle), false, msg || '不该出现：' + needle)

const solution = read('frontend/src/views/admin/SolutionView.vue')
const schema = readJson('config/engine/scene.schema.json')
const enterprise = readJson('config/engine/scenes/enterprise.json')
const hospital = readJson('config/engine/scenes/hospital.json')

test('场景 schema 放行 ui.capabilities（否则场景包加载直接被拒）', () => {
  const uiProps = schema.$defs.ui.properties
  assert.ok(uiProps.capabilities, 'schema $defs.ui 缺少 capabilities 定义')
})

test('enterprise.json 声明了行业专属能力', () => {
  const caps = enterprise.ui.capabilities
  assert.ok(Array.isArray(caps) && caps.length >= 3, 'enterprise.ui.capabilities 必须是非空数组')
  for (const kw of ['影响力', '社群', '流失']) {
    assert.ok(caps.some((c) => c.includes(kw)), '企业能力缺关键词：' + kw)
  }
})

test('hospital.json 声明了行业专属能力', () => {
  const caps = hospital.ui.capabilities
  assert.ok(Array.isArray(caps) && caps.length >= 3, 'hospital.ui.capabilities 必须是非空数组')
  for (const kw of ['诊疗', '高危', '依从']) {
    assert.ok(caps.some((c) => c.includes(kw)), '医院能力缺关键词：' + kw)
  }
})

test('行业方案页优先读配置的 ui.capabilities，不再只看 abilities', () => {
  has(solution, 'cur?.ui?.capabilities?.length')
  // abilities 只作附加能力补充，不能反客为主
  has(solution, '附加能力')
  notHas(solution, "cur?.abilities?.length\n      ? `本场景能力")
})

test('算法未就绪（60004）就地给引导，不透传后端原文', () => {
  has(solution, 'err?.code === 60004')
  has(solution, '先到「关系图谱」页确认当前场景已导入数据')
})

test('入场动效与场景请求并行，首次渲染不再等网络', () => {
  has(solution, 'const stagger = enterStagger(rootEl.value')
  has(solution, 'await stagger')
  notHas(solution, 'enterStagger(rootEl.value, { selector: \'.scene-brief, .q-card\' })\n})')
})
