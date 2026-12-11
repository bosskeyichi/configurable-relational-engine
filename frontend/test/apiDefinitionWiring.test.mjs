// 接口定义的接线断言：把审计脚本的盲区钉成可执行的判据。
//
// 背景：scripts/check-capability-wiring.mjs 的调用方语料包含 frontend/src/api/index.js，
// 所以只要某个路径在接口定义里写了一次，后端端点就算「已接线」，哪怕没有任何页面调用它。
// 实测：把 api/index.js 从语料里排除后，未接线端点从 27 个涨到 87 个。
// 这条测试不重复审计脚本的工作，只守一件事——api/index.js 里的方法不能「定义了没人用」。
//
// 为什么用 grep 而不是运行审计：审计的判定口径是静态文本包含，这里要判的是
// 「方法名在接口定义之外是否被引用」，两者不是一回事。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const srcRoot = resolve(here, '..', 'src')
const apiFile = join(srcRoot, 'api', 'index.js')

/* 允许零调用方的方法：每一项都必须对应 scripts/capability-wiring-allow.json 里的
 * 登记条目（fileApi 的四个写接口与 dataApi.generate 除外，见下面的说明）。
 * 接上线之后要从这里删掉，否则本测试会放过「已经接好却还挂在缺口清单里」的矛盾。 */
const KNOWN_GAP = new Set([
  'authApi.register', // /api/auth/register
  'userApi.updateMe', // PUT /api/users/me
  'userApi.behavior', // /api/users/behavior
  'userApi.followWarning', // 与 realtimeApi.follow 同义的重复入口
  'dataApi.dict', // /api/data/dict/tables
  'graphApi.reputationRank', // /api/graph/reputation/rank
  'realtimeApi.rank', // /api/realtime/rank/{type}
  'aiApi.weeklyReport', // /api/ai/weekly-report
  'notifyApi.send', // /api/notify/send
  'notifyApi.templates', // /api/admin/notify/templates
  'notifyApi.updateTemplates', // PUT /api/admin/notify/templates
  'fileApi.upload', // /api/files/upload
  'fileApi.url', // /api/files/{fileId}/url
  'fileApi.remove', // DELETE /api/files/{fileId}
  'fileApi.quota', // /api/files/quota

  /* 下面 7 个同样零调用，但对应的后端端点被审计脚本判成「已接线」——
   * 因为接口定义文件本身就在调用方语料里，路径写一次就算接上。
   * 所以它们进不了 capability-wiring-allow.json（登记会被判过期），
   * 缺口只在这里可见。补页面时一并从这里删掉。 */
  'authApi.updateRolePermissions', // PUT /api/admin/roles/{roleCode}/permissions
  'graphApi.sync', // /api/graph/sync，Kafka 同步链路的内部入口
  'orderApi.cancel', // /api/graph/order/cancel
  'aiApi.moderate', // /api/ai/moderate，内容审核只在签名编辑时才有用
  'positionApi.status', // /api/graph/scene/position-source/status
  'positionApi.probe', // /api/graph/scene/position-source/probe
  'analyticsApi.stats', // /api/analytics/stats/{metric}
])

/* 后端没有对应端点的前端入口，不进能力接线清单（清单只登记后端真实存在的路径，
 * 登记不存在的路径会被「例外清单无过期条目」判为 FAIL）：
 *   dataApi.generate  —— 契约 §3.5 的 POST /data/generate，data-service 里没有这个映射
 *   authApi.refresh   —— 由请求拦截器内部调用，页面不直接调
 *   authApi.updateRolePermissions / analyticsApi.stats / aiApi.moderate /
 *   graphApi.sync / orderApi.cancel / positionApi.status / positionApi.probe
 *   —— 这些确实有调用方或属于拦截器内部链路，不在此列 */
const NO_ENDPOINT = new Set(['dataApi.generate', 'authApi.refresh'])

function readSource(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) readSource(full, out)
    else if (/\.(js|vue)$/.test(name) && full !== apiFile) out.push(full)
  }
  return out
}

/** 从接口定义里抽出「组名.方法名」，只看方法名那一层，不看实现。 */
function apiMethods(source) {
  const groups = []
  let cur = null
  for (const line of source.split('\n')) {
    const head = line.match(/^export const (\w+) = \{/)
    if (head) {
      cur = { name: head[1], methods: [] }
      groups.push(cur)
      continue
    }
    if (/^\}/.test(line)) {
      cur = null
      continue
    }
    const method = line.match(/^\s{2}([A-Za-z_$][\w$]*)\s*:/)
    if (cur && method) cur.methods.push(method[1])
  }
  return groups.flatMap((g) => g.methods.map((m) => g.name + '.' + m))
}

const apiSource = readFileSync(apiFile, 'utf8')
const callerText = readSource(srcRoot)
  .map((f) => readFileSync(f, 'utf8'))
  .join('\n')

function callSites(name) {
  const [group, method] = name.split('.')
  const re = new RegExp('\\b' + group + '\\.' + method + '\\s*\\(')
  return re.test(callerText)
}

test('接口定义里的方法要么有调用方，要么登记为已知缺口', () => {
  const unused = apiMethods(apiSource).filter((name) => !callSites(name))
  const unexpected = unused.filter((name) => !KNOWN_GAP.has(name) && !NO_ENDPOINT.has(name))
  assert.deepEqual(unexpected, [], '接口定义了但没有调用方，也没登记：' + unexpected.join(', '))
})

test('已知缺口清单没有过期条目：接上线的方法必须从清单里删掉', () => {
  const stale = [...KNOWN_GAP].filter((name) => callSites(name))
  assert.deepEqual(stale, [], '这些方法已经有调用方，从 KNOWN_GAP 里删掉：' + stale.join(', '))
})

test('文件上传与头像相关的写接口仍是缺口，不是接好又被删', () => {
  // 这四个接口一起构成头像/附件闭环，只接其中一个会让页面处于半可用状态
  for (const name of ['fileApi.upload', 'fileApi.url', 'fileApi.remove', 'fileApi.quota']) {
    assert.equal(callSites(name), false, name + ' 已接上线，同步更新缺口清单与审计登记')
  }
})
