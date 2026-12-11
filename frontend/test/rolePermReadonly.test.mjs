// 角色权限点区只读：没有「角色已有权限」查询接口之前，不能摆可保存的复选框。
//
// 曾经的实现按角色编造回显（ADMIN 全选、其它角色选第一个），保存时把这份编造结果
// PUT 到 /admin/roles/{roleCode}/permissions，管理员点一次就把该角色裁剪成编造的集合。
// 这里把「不发写请求、不编造回显、按钮禁用、页面说清原因」四件事钉住。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')

const view = read('src/views/admin/UsersView.vue')
// 面板里有 <template #meta> 插槽，取第一个 </template> 会切在插槽中间；
// 这里直接在整个 SFC 文本上断言，被断言的字面量本来就只该出现在模板里。
const template = view

test('页面不调用角色权限写入接口', () => {
  assert.equal(view.includes('updateRolePermissions'), false, '只读区不能留写入口')
  assert.equal(view.includes('savePerms'), false)
})

test('不再按角色编造权限回显', () => {
  assert.equal(view.includes('selectedPerms'), false, '没有真实数据就不该有「已选」状态')
  assert.equal(view.includes('loadRolePerms'), false)
  assert.equal(view.includes('ALL_PERMS[0]'), false, '按角色挑第一个权限点就是编造')
})

test('保存按钮禁用，复选框不再可勾选', () => {
  assert.equal(template.includes('<el-button type="primary" disabled>保存权限</el-button>'), true)
  assert.equal(template.includes('el-checkbox'), false, '没有真实回显就不摆复选框')
})

test('页面写清只读的现状与原因，不用「暂未实现」这类含糊说法', () => {
  assert.equal(template.includes('权限点编辑需要后端提供角色已有权限查询接口，当前只读'), true)
  assert.equal(view.includes('暂未实现'), false)
  assert.equal(view.includes('暂不支持'), false)
})
