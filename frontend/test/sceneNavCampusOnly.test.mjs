// 企业/医院场景的 ui.nav 不含校园专有的两页：预警中心与湖仓数据。
//
// 为什么要有这条断言：两个页面的字段名是校园专有的——湖仓 KPI 读
// studentTotal/courseTotal/teacherTotal/clubTotal，预警表格列名写死「学生」「班级」。
// 挂进企业/医院的导航，用户点进去看到的是别人的口径，比页面不存在更糟。
// 短期从 nav 移除，中期让字段名走场景实体映射（见 docs/通用引擎架构.md 的术语表一节）。
//
// 判据是双向的：企业/医院必须没有，校园必须还在。只断言「没有」时，
// 把三个场景的 nav 全清空也能通过——那不是修好，是把入口一起关掉了。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const repo = resolve(here, '..', '..')
const scenesDir = join(repo, 'config', 'engine', 'scenes')
const scene = (id) => JSON.parse(readFileSync(join(scenesDir, id + '.json'), 'utf8'))

const CAMPUS_ONLY_PAGES = ['warnings', 'lakehouse']

for (const id of ['enterprise', 'hospital']) {
  test(id + ' 场景 nav 不含 warnings 与 lakehouse', () => {
    const nav = scene(id).ui?.nav || []
    for (const page of CAMPUS_ONLY_PAGES) {
      assert.equal(nav.includes(page), false, id + ' 的 ui.nav 仍含 ' + page + '，该页字段是校园口径')
    }
  })
}

test('campus 场景 nav 仍保留 warnings 与 lakehouse', () => {
  const nav = scene('campus').ui?.nav || []
  for (const page of CAMPUS_ONLY_PAGES) {
    assert.equal(nav.includes(page), true, 'campus 的 ui.nav 丢了 ' + page)
  }
})

test('两个场景移除后的 nav 项仍都有中文标签', () => {
  // nav 有键、labels 没有时菜单会退回路由标题；这两个场景本次动过 nav，顺手钉住不留缺口。
  // campus 的 users 是既有缺口（靠路由 meta.title 兜底），不在本次范围，不在这里断言。
  for (const id of ['enterprise', 'hospital']) {
    const cfg = scene(id)
    const nav = cfg.ui?.nav || []
    const labels = cfg.ui?.labels || {}
    const missing = nav.filter((p) => !labels[p])
    assert.deepEqual(missing, [], id + ' 的 nav 项缺少 labels：' + missing.join(','))
  }
})

test('路由里两页仍存在，靠场景 nav 裁剪而不是删页面', () => {
  const router = readFileSync(join(here, '..', 'src/router/index.js'), 'utf8')
  assert.match(router, /page: 'warnings'/, '预警页路由被删了，校园场景也会看不到')
  assert.match(router, /page: 'lakehouse'/, '湖仓页路由被删了，校园场景也会看不到')
})
