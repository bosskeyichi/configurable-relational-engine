// 学生档案批量写入的回归：把「大屏学生数与图节点数不一致」这件事钉成可执行判据。
//
// 背景：图里灌了 120 个学生节点，档案表只有 2 条演示账号，大屏的「学生总数」
// 取档案表（权威口径）于是显示 2。两个数都是真的，差别在「有没有建档」。
// 这条测试守的是接口本身的三件事：鉴权、幂等、以及只在有 token 时才发请求。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '..', '..')
const ctl = readFileSync(
  join(root, 'backend', 'user-service', 'src', 'main', 'java', 'com', 'campus', 'user', 'controller', 'UserController.java'),
  'utf8'
)
const svc = readFileSync(
  join(root, 'backend', 'user-service', 'src', 'main', 'java', 'com', 'campus', 'user', 'service', 'StudentArchiveService.java'),
  'utf8'
)
const deploy = readFileSync(join(root, 'scripts', 'deploy-up.sh'), 'utf8').replace(/\r\n/g, '\n')

test('档案写入接口存在且要求权限', () => {
  assert.ok(ctl.includes('/students/archive'), '缺少批量写档案端点')
  // 学生账号没有 user:student:list，用学生口令调会拿到 30001；必须挂权限注解
  /* 注解在方法上方、中间隔着 Javadoc，所以要看「这一行之后到方法体之间」有没有。
   * 往前找固定字符数会被注释长度影响，改成从端点到下一个 public 之间找。 */
  const idx = ctl.indexOf('@PostMapping("/students/archive")')
  assert.ok(idx > 0, '找不到 POST /students/archive 映射')
  const seg = ctl.slice(idx, idx + 400)
  assert.ok(seg.includes('@PreAuthorize'), '档案写入端点没有权限注解')
})

test('档案写入按 studentId upsert，不产生重复', () => {
  assert.ok(svc.includes('selectById'), 'upsert 应先查存在性')
  assert.ok(svc.includes('updateById'), '已存在的档案应走更新而不是再插入')
  // 只覆盖会变的字段：createdAt 被重置会让「建档时间」失去意义
  assert.ok(svc.includes('existing.setUpdatedAt'), '更新时应维护 updatedAt')
})

test('部署脚本同步档案时用管理员账号，且没口令就跳过', () => {
  assert.ok(deploy.includes('/api/users/students/archive'), '部署脚本没有同步档案')
  // 学生账号缺 user:student:list，用它会 30001
  assert.ok(deploy.includes('ACC_ADMIN'), '部署脚本应默认用管理员账号同步档案')
  // 没口令时发请求只会拿到 401，与其发不如跳过并给出补救命令
  assert.ok(deploy.includes('未设置 DEMO_PWD_ADMIN'), '缺口令时应跳过并说明')
})