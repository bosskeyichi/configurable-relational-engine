// persona.me 必须有落点：三个场景各自的「本人页」都在 nav 里，且路由用 meta.page 接入场景裁剪。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const frontend = join(dirname(fileURLToPath(import.meta.url)), '..')
const repo = join(frontend, '..')
const read = (p) => readFileSync(join(frontend, p), 'utf8')
const scene = (id) => JSON.parse(readFileSync(join(repo, 'config/engine/scenes/' + id + '.json'), 'utf8'))
const router = read('src/router/index.js')
const layout = read('src/layouts/BasicLayout.vue')
const profileView = read('src/views/enterprise/ProfileView.vue')
const shiftView = read('src/views/hospital/ShiftView.vue')
const rules = { campus: { page: 'portrait', path: 'student/portrait' }, enterprise: { page: 'profile', path: 'enterprise/profile' }, hospital: { page: 'shift', path: 'hospital/shift' } }

for (const [id, rule] of Object.entries(rules)) {
  test(id + ' 场景 nav 含 persona.me 对应页面', () => {
    const cfg = scene(id)
    const me = cfg.ui.persona.me
    const page = rule.page
    assert.equal(cfg.ui.nav.includes(page), true, id + ' ui.nav 缺少 ' + page)
    assert.equal(cfg.ui.labels[page], me, id + ' 的页面标签应与 persona.me 一致')
  })
}

test('两条新路由带 page 键、标题与 persona.me 一致，且按页面键裁剪', () => {
  assert.match(router, /path: 'enterprise\/profile'[\s\S]{0,400}page: 'profile'/)
  assert.match(router, /path: 'hospital\/shift'[\s\S]{0,300}page: 'shift'/)
  assert.match(router, /title: '我的档案'[\s\S]{0,80}page: 'profile'/)
  assert.match(router, /title: '我的排班'[\s\S]{0,80}page: 'shift'/)
  assert.match(router, /scene\.allowsPage\(pageKey\)/)
  assert.match(layout, /pageTitle\(r\.meta\.page, r\.meta\.title\)/)
})

test('本人页靠场景声明裁剪，不写 sceneId 硬判', () => {
  for (const [name, src] of [['ProfileView', profileView], ['ShiftView', shiftView]]) {
    assert.equal(/sceneId\s*[!=]==?\s*['"]/.test(src), false, name + ' 不应比较 sceneId')
    assert.equal(/scene\.sceneId[\s\S]{0,40}[!=]==?/.test(src), false, name + ' 不应判 scene.sceneId')
  }
  assert.match(profileView, /scene\.allowsPage\('profile'\)/)
  assert.match(shiftView, /scene\.allowsPage\('shift'\)/)
})