// AI 助手与设置页的场景化回归断言。
//
// 为什么必须进测试：用户截图确认过医院/医护端下 #/student/ai 仍是校园口径
// （示例问句、placeholder、页脚、副标题），而门禁只判「不能出现什么」，
// 不会发现「本该切换的场景没切换」——这类错位在 diff 里和正常改动长得一样。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import {
  resolveAiCopy,
  resolveSceneBusiness,
  resolveSceneWeightGroups
} from '../src/utils/sceneScreenProfile.js'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const has = (text, needle, msg) => assert.equal(text.includes(needle), true, msg || '缺少：' + needle)
const notHas = (text, needle, msg) => assert.equal(text.includes(needle), false, msg || '不该出现：' + needle)

const aiChat = read('src/components/AiChat.vue')
const aiView = read('src/views/student/AiChatView.vue')
const settings = read('src/views/admin/SettingsView.vue')

// 三场景的术语表取自 config/engine/scenes/*.json 的 terminology。
const campusModel = {
  metrics: [
    { key: 'studyScore', label: '学业分', kind: 'weighted', inputs: ['gpa', 'credit'], weight: 0.4, derived: false },
    { key: 'lifeScore', label: '生活分', kind: 'weighted', inputs: ['consumeAvg7d'], weight: 0.35, derived: false },
    { key: 'socialScore', label: '社交分', kind: 'weighted', inputs: ['memberCount'], weight: 0.25, derived: false },
    { key: 'portraitScore', label: '综合画像分', kind: 'expression', inputs: ['studyScore', 'lifeScore', 'socialScore'], weight: 0, derived: true }
  ],
  terminology: { student: '学生', course: '课程', dept: '院系', gpa: '平均绩点', potentialScore: '潜力分', warning: '预警' }
}
const enterpriseModel = {
  metrics: [
    { key: 'engagementScore', label: '投入度', kind: 'weighted', inputs: ['projectCount'], weight: 0.4, derived: false },
    { key: 'stabilityScore', label: '稳定性', kind: 'weighted', inputs: ['tenureMonths'], weight: 0.35, derived: false },
    { key: 'networkScore', label: '网络中心度', kind: 'ratio', inputs: ['collabCount'], weight: 0.25, derived: false },
    { key: 'talentScore', label: '综合人才分', kind: 'expression', inputs: ['engagementScore', 'stabilityScore', 'networkScore'], weight: 0, derived: true }
  ],
  terminology: { employee: '员工', department: '部门', project: '项目', attrition: '人员流失' }
}
const hospitalModel = {
  metrics: [
    { key: 'careIntensity', label: '诊疗强度', kind: 'weighted', inputs: ['visitCount'], weight: 0.4, derived: false },
    { key: 'adherenceScore', label: '依从得分', kind: 'weighted', inputs: ['adherenceRate'], weight: 0.3, derived: false },
    { key: 'riskScore', label: '风险得分', kind: 'weighted', inputs: ['riskLevel'], weight: 0.3, derived: false },
    { key: 'patientProfileScore', label: '患者综合分', kind: 'expression', inputs: ['careIntensity', 'adherenceScore', 'riskScore'], weight: 0, derived: true }
  ],
  terminology: { patient: '患者', doctor: '医生', department: '科室', visit: '就诊', warning: '预警' }
}

const CAMPUS_WORDS = ['学院', '专业平均', 'GPA', '各专业']

test('AI 助手示例问句按场景切换：医院不出现学生/学院/GPA', () => {
  const hospital = resolveAiCopy({ entityTypes: [{ key: 'patient', graphLabel: 'Patient' }] }, hospitalModel)
  assert.equal(hospital.business, 'hospital')
  assert.equal(hospital.suggestions.length, 4)
  const all = hospital.suggestions.join(' | ')
  for (const w of CAMPUS_WORDS) {
    assert.equal(all.includes(w), false, '医院场景的示例问句里不该出现「' + w + '」：' + all)
  }
  assert.match(all, /患者/)
  assert.match(all, /科室/)
  // 页脚按场景给推理位置，不写死「本校」
  assert.match(hospital.footNote, /本院/)
  assert.equal(hospital.footNote.includes('校园'), false)
  assert.equal(hospital.footNote.includes('本校'), false)
})

test('AI 助手示例问句按场景切换：企业不出现 GPA/学院，学生口径换成员工', () => {
  const enterprise = resolveAiCopy({ entityTypes: [{ key: 'employee', graphLabel: 'Employee' }] }, enterpriseModel)
  assert.equal(enterprise.business, 'enterprise')
  const all = enterprise.suggestions.join(' | ')
  for (const w of CAMPUS_WORDS) {
    assert.equal(all.includes(w), false, '企业场景的示例问句里不该出现「' + w + '」：' + all)
  }
  assert.match(all, /员工/)
  assert.match(all, /部门/)
  assert.match(enterprise.footNote, /本单位/)
})

test('校园场景仍给校园口径，不能把校园也一起改掉', () => {
  const campus = resolveAiCopy({ entityTypes: [{ key: 'student', graphLabel: 'Student' }] }, campusModel)
  assert.equal(campus.business, 'campus')
  assert.match(campus.suggestions.join(' | '), /各院系学生人数分布/)
  assert.match(campus.suggestions.join(' | '), /潜力分前 10 的学生/)
  assert.match(campus.footNote, /本校/)
})

test('取不到场景时给中性文案，不冒充校园', () => {
  const neutral = resolveAiCopy(null, null)
  assert.equal(neutral.business, '')
  const all = neutral.suggestions.join(' | ')
  for (const w of CAMPUS_WORDS) {
    assert.equal(all.includes(w), false, '中性文案里不该出现「' + w + '」：' + all)
  }
  assert.match(neutral.footNote, /本机构/)
  assert.equal(neutral.footNote.includes('本校'), false)
  assert.equal(neutral.gpaLabel, '', '中性场景不该有 GPA 口径')
})

test('医院场景的报告指标行不认 GPA，不出现「GPA 3.42」', () => {
  const hospital = resolveAiCopy({ entityTypes: [{ key: 'patient', graphLabel: 'Patient' }] }, hospitalModel)
  assert.equal(hospital.gpaLabel, '', '医院场景不该有 GPA 标签')
  assert.ok(!hospital.gpaLabel.includes('GPA'))
})

test('AI 组件里不再写死校园示例问句与占位', () => {
  notHas(aiChat, '各学院学生人数分布')
  notHas(aiChat, '潜力分前 10 的学生')
  notHas(aiChat, '各专业平均 GPA')
  notHas(aiChat, '例如：各学院学生人数分布')
  // 组件改为接收场景口径
  has(aiChat, 'suggestions: { type: Array, default: () => [] }')
  has(aiChat, 'queryPlaceholder: { type: String, default: ')
  has(aiChat, 'portraitLabel: { type: String, default: ')
  has(aiChat, 'metricsLabels: { type: Object, default: () => ({}) }')
  has(aiChat, 'const suggestions = computed(() => (props.suggestions?.length ? props.suggestions : NEUTRAL_SUGGESTIONS))')
  // 报告里的指标行按场景给的标签渲染
  has(aiChat, 'v-for="row in metricRowsOf(m.data)"')
  notHas(aiChat, '<span>GPA {{ m.data.metricsSnapshot?.gpa }}</span>')
})

test('AI 助手页的页脚与副标题走场景口径，不再写死「本校」', () => {
  notHas(aiView, '推理在本校服务器完成，数据不出校园')
  has(aiView, "import { resolveAiCopy } from '@/utils/sceneScreenProfile'")
  has(aiView, 'const aiCopy = computed(() => resolveAiCopy(sceneCurrent.value, sceneModel.value))')
  has(aiView, '{{ aiCopy.footNote }}')
  has(aiView, ':suggestions="aiCopy.suggestions"')
  has(aiView, ':query-placeholder="aiCopy.queryPlaceholder"')
  has(aiView, ':portrait-label="aiCopy.portraitLabel"')
  // 场景取不到时保持中性，不回退校园
  has(aiView, 'sceneCurrent.value = null')
  has(aiView, 'sceneModel.value = null')
})

test('设置页的权重项按场景生成：企业与医院不展示校园潜力分五项', () => {
  has(settings, "import { resolveWeightHint, resolveSceneBusiness, resolveSceneWeightGroups } from '@/utils/sceneScreenProfile'")
  has(settings, 'const sceneGroups = ref([])')
  has(settings, 'const isCampusScene = computed(() => resolveSceneBusiness(scene, sceneModel.value) === \'campus\')')
  has(settings, 'sceneGroups.value = resolveSceneWeightGroups(mdl)')
  has(settings, '<template v-if="!isCampusScene">')
  has(settings, '<template v-else>')
  // 校园那套可写权重只留在校园分支里
  has(settings, '潜力分构成')
  has(settings, '五项相加必须等于 1.00 才能保存')
})

test('场景评分构成按派生指标的输入分组，合计与校验同时给出', () => {
  const enterprise = resolveSceneWeightGroups(enterpriseModel)
  assert.equal(enterprise.length, 1)
  assert.equal(enterprise[0].label, '综合人才分')
  assert.deepEqual(enterprise[0].items.map((i) => i.label), ['投入度', '稳定性', '网络中心度'])
  assert.equal(Math.abs(enterprise[0].sum - 1) < 0.001, true)
  assert.equal(enterprise[0].sumOk, true)

  const hospital = resolveSceneWeightGroups(hospitalModel)
  assert.equal(hospital[0].label, '患者综合分')
  assert.deepEqual(hospital[0].items.map((i) => i.label), ['诊疗强度', '依从得分', '风险得分'])
  assert.equal(hospital[0].sumOk, true)

  // 合计不等于 1 时 sumOk 为假，页面据此标红
  const broken = resolveSceneWeightGroups({
    metrics: [
      { key: 'a', label: '甲', kind: 'weighted', inputs: ['x'], weight: 0.3, derived: false },
      { key: 'b', label: '乙', kind: 'weighted', inputs: ['y'], weight: 0.3, derived: false },
      { key: 'total', label: '总分', kind: 'expression', inputs: ['a', 'b'], weight: 0, derived: true }
    ]
  })
  assert.equal(broken[0].sumOk, false)
})

test('取不到场景指标时不生成任何权重项，也不硬塞校园五项', () => {
  assert.deepEqual(resolveSceneWeightGroups(null), [])
  assert.deepEqual(resolveSceneWeightGroups({ metrics: [] }), [])
})

test('业务域判定：entityTypes 与 terminology 任一来源都能认出来', () => {
  assert.equal(resolveSceneBusiness({ entityTypes: [{ key: 'patient' }] }, null), 'hospital')
  assert.equal(resolveSceneBusiness(null, { terminology: { employee: '员工' } }), 'enterprise')
  assert.equal(resolveSceneBusiness(null, { terminology: { student: '学生' } }), 'campus')
  assert.equal(resolveSceneBusiness(null, null), '')
})
