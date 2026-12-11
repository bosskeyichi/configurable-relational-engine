import { test } from 'node:test'
import assert from 'node:assert/strict'
import { resolveSceneProfile, resolveWeightHint, buildSceneKpis } from '../src/utils/sceneScreenProfile.js'

// 三场景的实体定义取自 config/engine/scenes/*.json 的关键实体。
const current = { sceneId: 'campus', name: '校园关系画像' }
const models = {
  campus: { entityTypes: [{ key: 'student', graphLabel: 'Student' }, { key: 'course', graphLabel: 'Course' }], terminology: { student: '学生', course: '课程', dept: '院系' } },
  enterprise: { entityTypes: [{ key: 'employee', graphLabel: 'Employee' }, { key: 'project', graphLabel: 'Project' }], terminology: { employee: '员工', project: '项目', dept: '部门' } },
  hospital: { entityTypes: [{ key: 'patient', graphLabel: 'Patient' }, { key: 'doctor', graphLabel: 'Doctor' }], terminology: { patient: '患者', doctor: '医生', dept: '科室' } }
}

test('场景口径由实体类型驱动，三业务域给出各自的 KPI 与图表标题', () => {
  const campus = resolveSceneProfile(current, models.campus)
  assert.equal(campus.kpiMember, '学生')
  assert.match(campus.rankTitle, /课程/)

  const enterprise = resolveSceneProfile(current, models.enterprise)
  assert.equal(enterprise.kpiMember, '员工')
  assert.match(enterprise.rankTitle, /项目/)

  const hospital = resolveSceneProfile(current, models.hospital)
  assert.equal(hospital.kpiMember, '患者')
  assert.match(hospital.rankTitle, /医生/)
  assert.notEqual(enterprise.rankTitle, hospital.rankTitle)
})

test('scene/model 只给术语表时也要认出业务域（entityTypes 不在该接口里）', () => {
  // /scene/model 的实际出参只有 metrics / rules / terminology，
  // 早先只按 entityTypes 判域，三业务域全部落到中性兜底，大屏标题一行「暂无该指标」
  const model = { terminology: { employee: '员工', department: '部门', project: '项目', attrition: '人员流失' } }
  const p = resolveSceneProfile({ sceneId: 'enterprise', name: '企业组织关系' }, model)
  assert.equal(p.business, 'enterprise')
  assert.equal(p.kpiMember, '员工')
  assert.equal(p.rankTitle, '项目热度排行')

  const hosp = resolveSceneProfile({ sceneId: 'hospital', name: '医院诊疗关系' }, {
    terminology: { patient: '患者', doctor: '医生', department: '科室', visit: '就诊' }
  })
  assert.equal(hosp.business, 'hospital')
  assert.equal(hosp.kpiMember, '患者')

  const campus = resolveSceneProfile({ sceneId: 'campus', name: '校园关系画像' }, {
    terminology: { student: '学生', course: '课程', dept: '院系' }
  })
  assert.equal(campus.business, 'campus')
  assert.equal(campus.kpiMember, '学生')
  assert.match(campus.seriesName, /入馆/)
})

test('企业场景的「部门」不能被当成医院：术语表里没有患者/医生就不算医疗域', () => {
  const p = resolveSceneProfile({ sceneId: 'enterprise', name: '企业组织关系' }, {
    terminology: { employee: '员工', department: '部门' }
  })
  assert.notEqual(p.business, 'hospital')
  assert.equal(p.business, 'enterprise')
})

test('场景接口取不到时给中性兜底，不冒充校园口径', () => {
  const p = resolveSceneProfile(null, null)
  assert.equal(p.business, '')
  assert.equal(p.kpiMember, '成员总数')
  assert.equal(p.emptyHint, '当前场景暂无该指标')
  assert.equal(p.growthTitle, '')
})

test('权重文案优先使用 scene/model 的 metrics 名称与权重', () => {
  const model = { metrics: [
    { key: 'engagementScore', label: '投入度', weight: 0.4 },
    { key: 'stabilityScore', label: '稳定性', weight: 0.35 },
    { key: 'networkScore', label: '网络中心度', weight: 0.25 }
  ] }
  const hint = resolveWeightHint(model, '企业组织关系')
  assert.match(hint, /0\.40×投入度/)
  assert.match(hint, /0\.35×稳定性/)
  assert.match(hint, /权重合计 1\.00/)
  assert.equal(resolveWeightHint(null, ''), '')
  assert.equal(resolveWeightHint({ metrics: [] }, ''), '')
})

test('大屏三个 KPI 的标签按业务域给：活跃与预警各有场景口径', () => {
  const campus = resolveSceneProfile(current, models.campus)
  assert.equal(campus.activeTitle, '今日活跃学生')
  assert.equal(campus.warningTitle, '学业预警')

  const enterprise = resolveSceneProfile(current, models.enterprise)
  assert.equal(enterprise.activeTitle, '今日活跃员工')
  assert.equal(enterprise.warningTitle, '离职风险预警')

  // 医院的活跃对象是医护，不是患者：患者是服务对象，不是出勤主体
  const hospital = resolveSceneProfile(current, models.hospital)
  assert.equal(hospital.activeTitle, '今日活跃医护')
  assert.equal(hospital.warningTitle, '高危患者预警')
  // 患者口径与活跃口径必须分开：把患者数当活跃数会让大屏读成「今天来了多少病人」
  assert.ok(!hospital.activeTitle.includes('患者'), '医院活跃口径里不该出现患者')

  const kpis = buildSceneKpis({ studentTotal: 120, activeToday: 80, warningToday: 3 }, hospital, (v) => String(v))
  /* 第一个 KPI 的标签带口径后缀：这个数字来自档案表，不是图节点数。
   * 演示环境里两者会差很多（档案 2 条、图里 120 个学生），
   * 不标来源会让人以为大屏算错了。断言用 startsWith，不锁死后缀措辞。 */
  assert.ok(kpis[0].label.startsWith('患者'), 'KPI 首项应是患者口径，实际：' + kpis[0].label)
  /* 标签不带口径后缀：来源是运行期数据（sources.memberTotalSource），
   * 由 ScreenView 动态加。写死在这里会让档案口径下出现两次、图口径下错标成档案。 */
  assert.ok(!kpis[0].label.includes('档案'), 'KPI 标签不应硬编码口径后缀，实际：' + kpis[0].label)
  assert.deepEqual(kpis.slice(1).map((k) => k.label), ['今日活跃医护', '高危患者预警'])
})

test('场景没声明医护术语时不把活跃对象写成医生，也不写死患者', () => {
  const noDoctor = resolveSceneProfile({ sceneId: 'hospital', name: '诊疗' }, {
    terminology: { patient: '患者', department: '科室' }
  })
  assert.equal(noDoctor.business, 'hospital')
  assert.equal(noDoctor.activeTitle, '今日活跃医护')
  assert.equal(noDoctor.warningTitle, '高危患者预警')
})

test('KPI 缺字段时显示场景缺数提示，不摆 0', () => {
  const p = resolveSceneProfile(current, models.hospital)
  const kpis = buildSceneKpis({ studentTotal: null, activeToday: 5, warningToday: 0 }, p, (v) => String(v))
  assert.equal(kpis[0].value, p.emptyHint)
  assert.equal(kpis[1].value, '5')
  assert.equal(kpis[2].value, '0')
  assert.ok(kpis[0].label.startsWith('患者'), 'KPI 首项应是患者口径，实际：' + kpis[0].label)
})
