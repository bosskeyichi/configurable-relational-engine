// 图谱页节点类型场景化的接线断言：下拉、默认类型、中心 ID 与数据标注都不能再写死校园。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const graph = read('src/views/student/GraphView.vue')
const api = read('src/api/index.js')
const has = (text, needle) => assert.equal(text.includes(needle), true, '缺少：' + needle)

test('下拉来自当前场景实体清单，不再硬编码校园类型', () => {
  has(graph, 'sceneApi.sceneEntityTypes()')
  has(graph, 'v-for="opt in entityOptions"')
  for (const legacy of ['value="STUDENT"', 'value="COURSE"', 'value="CLUB"', 'value="TEACHER"', 'value="DORM"']) {
    assert.equal(graph.includes(legacy), false, '仍有硬编码类型 ' + legacy)
  }
  has(graph, 'allow-create')
})

test('默认类型按配置取第一个可用值，不用 sceneId 硬判', () => {
  assert.equal(graph.includes("const centerType = ref('STUDENT')"), false)
  has(graph, 'centerType.value = entityOptions.value[0].value')
  assert.equal(graph.includes("sceneId === 'campus'"), false)
})

test('中心 ID 默认值随类型变化，读不到配置给明确提示', () => {
  has(graph, 'const centerIdHint = computed')
  has(graph, 'async function onCenterTypeChange')
  has(graph, '节点类型配置读取失败')
  has(graph, 'entityLoadError')
})

test('数据标注来自节点目录 stats.byType，未读到不标注', () => {
  has(graph, "nodeStatsHint(opt.value)")
  has(graph, 'nodeCountOf(catalogStats.value, type)')
  has(graph, 'nodeCatalogStats')
  /* 走普通通道而不是 /graph/admin/*：后者要 ADMIN 角色或内部令牌，
   * 学生/员工/医生打开图谱页会 403（实测每个场景都留一条红色错误）。 */
  has(api, '/graph/node-catalog/stats')
})
