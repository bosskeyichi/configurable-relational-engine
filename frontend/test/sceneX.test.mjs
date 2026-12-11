// 场景口径纯函数的回归：面包屑称谓、403 分类、图谱实体选项与数据标注。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { groupLabel, refusalKind, refusalText, entityOptions, nodeCountOf, typeLabelMap, graphLabelOf } from '../src/utils/sceneX.js'

test('三种端名按当前场景 persona 走，其余分组保持原文', () => {
  assert.equal(groupLabel('学生端', '员工端'), '员工端')
  assert.equal(groupLabel('学生端', '医护端'), '医护端')
  // 员工端/医护端同样要收敛：只认「学生端」时菜单会同时挂着三种端名
  assert.equal(groupLabel('员工端', '医护端'), '医护端')
  assert.equal(groupLabel('医护端', '学生端'), '学生端')
  assert.equal(groupLabel('学生端', ''), '学生端')
  // 行业视图与管理后台是并列的功能分组，不是 persona 别名
  assert.equal(groupLabel('管理后台', '员工端'), '管理后台')
  assert.equal(groupLabel('行业视图', '学生端'), '行业视图')
  assert.equal(groupLabel('行业视图', '医护端'), '行业视图')
  assert.equal(groupLabel('', '员工端'), '总览')
})

test('403 以 need 前缀区分场景拦截与权限拦截', () => {
  assert.equal(refusalKind('场景启用：portrait'), 'scene')
  assert.equal(refusalKind('场景能力：dispatch'), 'scene')
  assert.equal(refusalKind('ADMIN,TEACHER'), 'permission')
  assert.equal(refusalKind('screen:view'), 'permission')
  assert.equal(refusalKind(''), 'permission')
})

test('场景拦截文案引导去场景页，角色编号不出现在界面文案', () => {
  const scene = refusalText('场景能力：dispatch')
  const perm = refusalText('ADMIN,TEACHER')
  assert.match(scene.desc, /场景/)
  assert.match(scene.note, /场景页/)
  assert.match(perm.desc, /权限/)
  const visible = JSON.stringify({ ...scene, ...perm })
  assert.equal(visible.includes('ADMIN'), false)
  assert.equal(visible.includes('TEACHER'), false)
})

test('实体选项从场景模型读取，配置为空时给空数组', () => {
  const options = entityOptions({
    entityTypes: [
      { key: 'employee', label: '员工', graphLabel: 'Employee', sampleId: 'E:1' },
      { key: 'dept', label: '部门', graphLabel: 'Dept' }
    ]
  })
  assert.deepEqual(options, [
    { value: 'Employee', label: '员工', centerId: 'E:1' },
    { value: 'Dept', label: '部门', centerId: '' }
  ])
  assert.deepEqual(entityOptions(null), [])
  assert.deepEqual(entityOptions({ entityTypes: [] }), [])
})

test('节点类型中文名取自当前场景实体清单，静态表只兜底', () => {
  const fromConfig = typeLabelMap(
    [
      { key: 'patient', graphLabel: 'Patient', label: '患者' },
      { key: 'department', graphLabel: 'ClinicDept', label: '科室' }
    ],
    { Student: '学生' }
  )
  assert.equal(fromConfig.Patient, '患者')
  assert.equal(fromConfig.ClinicDept, '科室')
  // 兜底项保留：历史校园标签在切换前的老数据里仍可能出现
  assert.equal(fromConfig.Student, '学生')
  // 下拉选项形状（value/label）同样能出映射，页面只有这一份数据来源
  assert.deepEqual(typeLabelMap([{ value: 'Employee', label: '员工' }]), { Employee: '员工' })
  assert.deepEqual(typeLabelMap(null), {})
})

test('按实体 key 找图标签，不按场景 id 硬判', () => {
  const types = [
    { key: 'student', graphLabel: 'Student', label: '学生' },
    { key: 'course', graphLabel: 'Course', label: '课程' }
  ]
  assert.equal(graphLabelOf(types, 'course'), 'Course')
  assert.equal(graphLabelOf(types, 'COURSE'), 'Course')
  assert.equal(graphLabelOf(types, 'project'), '')
  assert.equal(graphLabelOf(null, 'course'), '')
})

test('节点数据标注按图上的标签聚合，图里没有该类型返回 0', () => {
  const stats = { byType: { Employee: 12, Dept: 3 } }
  assert.equal(nodeCountOf(stats, 'Employee'), 12)
  assert.equal(nodeCountOf(stats, 'Dept'), 3)
  assert.equal(nodeCountOf(stats, 'Doctor'), 0)
  assert.equal(nodeCountOf(null, 'Employee'), null)
})
