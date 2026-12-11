// 专属页与图谱的场景数据接线：员工/医护属性、中心 ID 示例都必须来自真实来源。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const frontend = join(dirname(fileURLToPath(import.meta.url)), '..')
const repo = join(frontend, '..')
const read = (p) => readFileSync(join(frontend, p), 'utf8')
const profileView = read('src/views/enterprise/ProfileView.vue')
const shiftView = read('src/views/hospital/ShiftView.vue')
const graphView = read('src/views/student/GraphView.vue')
const mock = read('src/utils/mock.js')
const sceneX = read('src/utils/sceneX.js')
const demo = (id) => JSON.parse(readFileSync(join(repo, 'config/engine/demo/' + id + '.demo.json'), 'utf8'))

test('企业/医院各有演示数据集，且员工与医护带业务属性', () => {
  const ent = demo('enterprise')
  const hos = demo('hospital')
  assert.equal(ent.sceneId, 'enterprise')
  assert.equal(hos.sceneId, 'hospital')

  const employee = ent.entities.find((e) => e.type === 'employee')
  for (const key of ['tenureMonths', 'projectCount', 'collabCount', 'performanceScore']) {
    assert.equal(typeof employee.attributes[key], 'number', '员工缺属性 ' + key)
  }
  const doctor = hos.entities.find((e) => e.type === 'doctor')
  for (const key of ['caseCount', 'avgSatisfaction', 'specialtyLevel']) {
    assert.equal(typeof doctor.attributes[key], 'number', '医生缺属性 ' + key)
  }
})

test('演示数据集的属性都在场景属性字典里且归属正确', () => {
  for (const id of ['enterprise', 'hospital']) {
    const cfg = JSON.parse(readFileSync(join(repo, 'config/engine/scenes/' + id + '.json'), 'utf8'))
    const owner = new Map(cfg.attributes.map((a) => [a.key, a.owner]))
    for (const e of demo(id).entities) {
      for (const key of Object.keys(e.attributes ?? {})) {
        assert.equal(owner.get(key), e.type, id + ' 属性 ' + e.type + '.' + key + ' 未声明或归属不符')
      }
    }
  }
})

test('专属页从图节点与场景配置取数据，不再写死中心编号', () => {
  for (const [name, src, entityKey, label] of [
    ['ProfileView', profileView, 'employee', 'employeeId'],
    ['ShiftView', shiftView, 'doctor', 'doctorId'],
  ]) {
    assert.equal(/centerId: '\d{4}'/.test(src), false, name + ' 仍在写死中心编号')
    assert.equal(src.includes("centerType: 'EMPLOYEE'"), false, name + ' 仍在写死图标签')
    assert.equal(src.includes("centerType: 'DOCTOR'"), false, name + ' 仍在写死图标签')
    assert.match(src, new RegExp("loadCenter\\(\\)"), name + ' 应解析场景中心节点')
    assert.equal(src.includes("'" + entityKey + "'"), true, name + ' 应声明自己读的实体 key')
    assert.equal(src.includes(label), true, name + ' 应读业务主键字段 ' + label)
    assert.equal(src.includes('sampleId'), true, name + ' 应使用配置下发的示例编号')
  }
  // 属性合并顺序：图节点属性先于档案字段，两处都有值时以档案为准
  assert.match(profileView, /\{\s*\.\.\.nodeProps\.value,\s*\.\.\.\(profile\.value/)
  assert.match(shiftView, /\{\s*\.\.\.nodeProps\.value,\s*\.\.\.\(profile\.value/)
})

test('图谱中心 ID 示例只认配置下发，不拿标签冒充', () => {
  assert.match(sceneX, /centerId: String\(e\?\.sampleId \|\| e\?\.exampleId \|\| e\?\.businessExample \|\| ''\)\.trim\(\)/)
  assert.match(graphView, /opt\?\.centerId/)
  assert.equal(graphView.includes("'中心 ID（必填）'"), false, '提示不应一律写必填')
  assert.match(graphView, /当前类型图上还没有节点/)
})

test('演示态下企业/医院档案不再返回空标识', () => {
  assert.match(mock, /const DEMO_STAFF = \{/)
  assert.match(mock, /employeeId: '1001'/)
  assert.match(mock, /doctorId: '7001'/)
  assert.match(mock, /if \(DEMO_STAFF\[scene\]\)/)
  // 场景档案里企业/医院都要有实体清单与 sampleId，否则切过去下拉退成校园口径
  for (const scene of ['enterprise', 'hospital']) {
    assert.match(mock, new RegExp(scene + ': \\{'))
  }
  assert.match(mock, /sampleId: e\.sampleId/)
  assert.match(mock, /capabilities:/)
})
