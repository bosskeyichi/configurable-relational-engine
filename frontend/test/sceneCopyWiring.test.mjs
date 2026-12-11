// 面包屑与 403 页的接线断言：口径必须走共享函数，场景拦截要给场景页出口。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const layout = read('src/layouts/BasicLayout.vue')
const forbidden = read('src/views/ForbiddenView.vue')
const router = read('src/router/index.js')
const has = (text, needle) => assert.equal(text.includes(needle), true, '缺少：' + needle)

test('面包屑与菜单共用 groupLabel，不再直接读静态 group 原文', () => {
  has(layout, "import { groupLabel } from '@/utils/sceneX'")
  has(layout, 'groupLabel(route.meta?.group, scene.persona.value.label)')
  has(layout, 'groupLabel(r.meta.group, scene.persona.value.label)')
  assert.equal(layout.includes("route.meta?.group || '总览'"), false)
})

test('403 页区分场景拦截与权限拦截，并给场景页出口', () => {
  has(forbidden, 'refusalKind(route.query.need)')
  has(forbidden, 'refusalText(route.query.need)')
  // 「去场景页」只在当前账号真能进场景页时给出：学生被场景拦下后再点一次只会撞到第二个 403
  has(forbidden, 'v-if="isScene && canSwitchScene"')
  has(forbidden, 'goScenes')
  has(forbidden, '/admin/scenes')
  assert.equal(forbidden.includes('当前账号没有这个页面的权限。权限由管理员按角色与数据范围分配'), false)
})

test('场景拦截文案不说账号没权限，也不展示角色编号', () => {
  const visible = forbidden.slice(forbidden.indexOf('<template>'), forbidden.indexOf('</template>'))
  assert.equal(visible.includes('账号没有权限'), false)
  assert.equal(visible.includes('needRoles'), false)
  has(forbidden, '角色编号/权限点只进控制台')
})

test('路由守卫的场景拦截 need 前缀与页面判定一致', () => {
  has(router, '场景启用：')
  has(router, '场景能力：')
  has(router, 'pageKey')
  has(router, 'needAbility')
})
