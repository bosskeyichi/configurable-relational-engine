// 三个串域缺陷的接线断言：示例文案、接单区块、预警数据都必须跟着当前场景走。
//
// 为什么用静态断言：这三处错的不是逻辑分支，而是「口径没有数据来源」——
// 占位写死校园示例、接单区块无条件渲染、降级数据只有校园一套。
// 它们都能通过构建，只有把口径钉住才不会在下次改动里回退。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = join(here, '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const has = (text, needle, msg) => assert.equal(text.includes(needle), true, msg || '缺少：' + needle)
const notHas = (text, needle, msg) => assert.equal(text.includes(needle), false, msg || '不该出现：' + needle)

const who = read('src/views/common/WhoCanHelpView.vue')
const graph = read('src/views/student/GraphView.vue')
const solution = read('src/views/admin/SolutionView.vue')
const api = read('src/api/index.js')
const mock = read('src/utils/mock.js')

// —— 问题 1：找人页示例按场景 ——

test('找人页示例问句按场景给，不再写死校园示例', () => {
  has(who, 'const QUESTION_EXAMPLE = {')
  has(who, "campus: '谁会做课程关系推荐'")
  has(who, "enterprise: '谁能接手这个项目'")
  has(who, "hospital: '谁会看心血管'")
  has(who, ':placeholder="questionHint"')
  notHas(who, 'placeholder="例如：谁会做课程关系推荐"')
  // 错误提示与占位同一口径，否则填错时又退回校园示例
  has(who, '先写一句你要做的事，比如「\' + exampleQuestion.value')
})

// —— 问题 2：接单 Tab 只在校园且节点类型适合时显示 ——

test('接单 Tab 同时受场景与节点类型约束', () => {
  has(graph, 'const canUseOrderTabs = computed(')
  has(graph, "sceneUi.sceneId.value === 'campus'")
  has(graph, "const ORDER_NODE_LABELS = ['Task', 'Worker']")
  has(graph, 'orderNodeLabels.value.includes(detail.value?.label)')
  // 四段 Tab、三块面板与评价表单都走同一个判据
  has(graph, '<div v-if="canUseOrderTabs" class="d-tabs">')
  has(graph, `<div v-if="canUseOrderTabs && tab === 'publish'" class="d-panel">`)
  has(graph, `<div v-if="canUseOrderTabs && tab === 'match'" class="d-panel">`)
  has(graph, `<div v-else-if="canUseOrderTabs && tab === 'accept'" class="d-panel">`)
  has(graph, '<div v-else-if="canUseOrderTabs" class="d-panel">')
  notHas(graph, 'sceneTaskCapable !== false')
})

test('校园的接单提示仍在，非校园不出现这块说明', () => {
  has(graph, '到「场景与跨场景」页切到接单场景后再回来')
  has(graph, 'v-if="campusScene && sceneTaskCapable === false"')
})

// —— 问题 3：预警按场景取数，降级不拿校园数据顶替 ——

test('方案页把 sceneId 传给预警接口，并按场景写空态', () => {
  has(solution, 'realtimeApi.warnings({ page: 1, size: 8 }, sceneId.value)')
  has(solution, "enterprise: '当前没有命中离职风险的员工。'")
  has(solution, "hospital: '当前没有需要优先随访的患者。'")
  has(solution, 'list.filter((x) => !x.studentName && !x.studentId)')
  notHas(solution, "note: rows.length ? '' : '当前没有命中的预警。'")
})

test('预警降级数据只给校园，非校园返回空页', () => {
  has(api, 'warnings: (params, sceneId) =>')
  has(api, 'mock.mockWarnings(params?.page, params?.size, params?.status, sceneId)')
  has(mock, "mockWarnings = (page = 1, size = 20, status, sceneId = 'campus')")
  has(mock, "if (sceneId !== 'campus') return { records: [], total: 0, page, size, pages: 0 }")
})
