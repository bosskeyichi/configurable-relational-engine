// 场景差异化改动的接线断言：页面文案与区块必须跟着当前场景走，不能留校园口径。/
//
// 为什么这些要进测试而不是只靠门禁：门禁判「不能出现 hex / emoji / 内部编号」，
// 它不会发现「企业场景下侧栏仍挂着课程排行」这类语义错位——那种错位在 diff 里
// 和正常改动长得一样，只有把口径钉住才不会再回退。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const has = (text, needle, msg) => assert.equal(text.includes(needle), true, msg || '缺少：' + needle)
const notHas = (text, needle, msg) => assert.equal(text.includes(needle), false, msg || '不该出现：' + needle)

const graph = read('src/views/student/GraphView.vue')
const screen = read('src/views/screen/ScreenView.vue')
const scenes = read('src/views/admin/ScenesView.vue')
const forbidden = read('src/views/ForbiddenView.vue')

// —— 图谱页：类型标签与侧栏口径 ——

test('图谱节点类型中文名取当前场景实体清单，静态表只作兜底', () => {
  has(graph, "typeLabelMap, graphLabelOf }")
  has(graph, 'const typeLabelOf = computed(() => typeLabelMap(entityOptions.value, LEGACY_TYPE_LABEL))')
  has(graph, '{{ typeLabel(detail.label) }}')
  has(graph, '{{ typeLabel(n.label) }}')
  notHas(graph, '{{ TYPE_LABEL[detail.label] || detail.label }}')
  notHas(graph, '{{ TYPE_LABEL[n.label] || n.label }}')
})

test('「学生」类判定统一走 isStudentLabel，不再拿 STUDENT 与图上标签 Student 对撞', () => {
  has(graph, 'function isStudentLabel(label)')
  has(graph, 'if (isStudentLabel(centerType.value)) {')
  has(graph, "centerId.value = isStudentLabel(centerType.value) ? await resolveCenter() : ''")
  has(graph, 'isStudentLabel(node.label)')
  notHas(graph, "centerType.value === 'STUDENT'")
})

test('企业/医院场景不展示课程维度的区块，也不发课程排行请求', () => {
  has(graph, "const hasCourseEntity = computed(() => !!graphLabelOf(entityOptions.value, 'course'))")
  has(graph, '<template v-if="hasCourseEntity">')
  has(graph, 'rank.value = hasCourseEntity.value ? (await graphApi.courseRank(10)) || [] : []')
})

test('场景提示给可执行动作，不把仓库脚本路径写到界面上', () => {
  notHas(graph, 'frontend/scripts/switch-scene.mjs')
  has(graph, '到「场景与跨场景」页切到接单场景后再回来')
})

// —— 场景页：三业务域的事实来源 ——

test('场景卡的实体清单读后端真实字段 entityTypes，不再读不存在的 entities', () => {
  has(scenes, 'entities: (cur.entityTypes || []).map((e) => e.label || e.graphLabel || e.key).filter(Boolean)')
  notHas(scenes, 'entities: cur.entities || []')
})

test('场景页的加载失败与查询失败分开承载，空清单有单独说明', () => {
  has(scenes, "const loadError = ref('')")
  has(scenes, '场景配置没能加载出来')
  has(scenes, '这个部署还没有可切换的场景')
  has(scenes, '<div v-else-if="queryError" class="q-empty">')
})

test('场景页头部不写死部署里可能不存在的场景名', () => {
  notHas(scenes, '校园、服务接单、跑腿、位置服务')
  has(scenes, '下方列出的是当前部署可切换的业务场景')
})

test('跨场景查询的中心类型跟随当前场景，不预设 Student', () => {
  has(scenes, "const form = reactive({ centerId: '', centerType: '', depth: 2 })")
  has(scenes, "if (!form.centerType) form.centerType = cur?.entityTypes?.[0]?.graphLabel || ''")
})

// —— 大屏：口径不许写死校园 ——

test('大屏实时面板与页脚口径由场景档案给出，不写死入馆/学院', () => {
  notHas(screen, '实时：入馆人数 / 消费监控 / 预警')
  notHas(screen, '入馆人数 / 消费监控')
  has(screen, '<span class="s-panel-title">{{ realtimeTitle }}</span>')
  has(screen, 'const realtimeTitle = computed(')
  has(screen, 'const batchFoot = computed(')
  has(screen, 'const realtimeFoot = computed(')
})

// —— 大屏 KPI：活跃与预警按场景口径 ——

test('大屏 KPI 与预警面板的标签都取场景档案，不写死校园口径', () => {
  has(screen, "import { resolveSceneProfile, buildSceneKpis } from '@/utils/sceneScreenProfile'")
  /* 断言语义而不是精确代码串：KPI 现在要多做一步「按口径加后缀」，
   * 写死整行会在每次合理改动时变红，而它真正要守的是「标签从场景档案来、不写死校园口径」。 */
  has(screen, 'buildSceneKpis(overview.value.kpi, profile.value, num)')
  has(screen, 'memberTotalSource')
  has(screen, '（档案）')
  has(screen, "{{ profile.warningTitle || '实时预警' }}")
  notHas(screen, '<span class="s-panel-title">实时预警</span>')
})

test('大屏预警条目兼容三种业务域的对象字段名', () => {
  has(screen, 'w.studentName || w.employeeName || w.patientName || w.name || w.title')
  // 只认 studentName 会让企业与医院整列空白
  notHas(screen, '{{ w.studentName || w.title }}')
})

// —— 403：场景拦截与权限拦截 ——

test('403 的「去场景页」入口按角色给出，返回目标不写死校园页', () => {
  has(forbidden, 'const canSwitchScene = computed')
  has(forbidden, 'v-if="isScene && canSwitchScene"')
  has(forbidden, 'function safeHome()')
  notHas(forbidden, "router.replace('/student/portrait')")
})
