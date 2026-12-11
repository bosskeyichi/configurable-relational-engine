#!/usr/bin/env node
// 一键切到接单场景：切场景 → 灌演示图 → 跑 PageRank → 校验可用。
//
// 为什么需要它（第十一轮 D-01）：接单能力属于 service-dispatch 场景包，默认场景是 campus。
// 要演示必须先切场景，而切场景接口要内部令牌；令牌刻意没有默认值（防止进仓库），
// 于是本机没配就只会拿到 30003。手工四步（配令牌→切场景→灌图→跑算法）漏一步就
// 退回「页面能开但一切都是假的」，这个脚本把那四步固化成一条命令。
//
// 两条硬约束：
//   1. 令牌只从环境变量 GRAPH_INTERNAL_TOKEN 读，脚本不提供默认值、不接受命令行明文参数。
//      命令行参数会进 shell 历史与进程列表，比环境变量更容易泄露。
//   2. 跨场景切换被后端判为「不可热切换变更」时，不重试、不绕过，直接给出重启指引。
//      这是配置层的正确行为：实体 key 变了，存量图节点会变成孤儿，必须换库重启。
//
// 用法（仓库根目录）：
//   GRAPH_INTERNAL_TOKEN=*** node frontend/scripts/switch-scene.mjs
//   GRAPH_INTERNAL_TOKEN=*** node frontend/scripts/switch-scene.mjs --scene=service-dispatch --students=200
import { setTimeout as delay } from 'node:timers/promises'

const arg = (name, fallback) => {
  const hit = process.argv.find((a) => a.startsWith('--' + name + '='))
  return hit ? hit.slice(name.length + 3) : fallback
}

const BASE = arg('base', process.env.GRAPH_BASE || 'http://127.0.0.1:8084')
const SCENE = arg('scene', process.env.GRAPH_ENGINE_SCENE || 'service-dispatch')
const STUDENTS = Number(arg('students', '200'))
const TOKEN = process.env.GRAPH_INTERNAL_TOKEN || ''

// 口令/令牌类信息一律不出现在输出里：这里只报「有没有注入」，不报值。
if (!TOKEN) {
  console.error('[接单场景] 缺少内部令牌：请注入环境变量 GRAPH_INTERNAL_TOKEN（仓库不留默认值）')
  console.error('  例：GRAPH_INTERNAL_TOKEN=<本地口令> node frontend/scripts/switch-scene.mjs')
  process.exit(2)
}

const steps = []
const record = (name, ok, detail) => {
  steps.push({ name, ok, detail })
  console.log((ok ? '  OK   ' : '  FAIL ') + name + (detail ? ' :: ' + detail : ''))
}

async function call(method, path, { token = false, timeout = 120000 } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers['X-Internal-Token'] = TOKEN
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), timeout)
  try {
    const res = await fetch(BASE + path, { method, headers, signal: ctrl.signal })
    const text = await res.text()
    let body = null
    try {
      body = JSON.parse(text)
    } catch {
      body = { code: -1, message: text.slice(0, 200) }
    }
    return body
  } finally {
    clearTimeout(timer)
  }
}

// 1) 探活：连不上就别往下走，否则后面每一步的报错都会指向错误的原因
const health = await call('GET', '/actuator/health', { timeout: 5000 })
if (health?.status !== 'UP') {
  console.error('[接单场景] graph-service 未就绪：' + BASE + '/actuator/health 未返回 UP')
  console.error('  先起服务：java -jar backend/graph-service/target/graph-service.jar --spring.profiles.active=lite')
  process.exit(2)
}
record('服务探活', true, 'status=UP')

// 2) 读当前场景：已经是目标场景就跳过切换，避免无谓的切换审计噪音
const before = await call('GET', '/api/graph/scene/current')
record('读取当前场景', before?.code === 0, before?.data?.sceneId || before?.message || '无响应')

let switched = before?.data?.sceneId === SCENE
if (!switched) {
  const res = await call('POST', '/api/graph/scene/switch?sceneId=' + encodeURIComponent(SCENE) +
    '&operator=switch-scene&reason=one-key-demo', { token: true })
  if (res?.code === 0) {
    switched = true
    record('切换场景', true, SCENE + ' @ ' + (res.data?.version || '-'))
  } else if (String(res?.message || '').includes('不可热切换')) {
    // 不重试、不绕过：跨场景换实体 key 必须换库重启，这是配置层的判定而不是本脚本能绕的
    record('切换场景', false, '后端判定不可热切换')
    console.error('')
    console.error('[接单场景] 该切换需要重启服务（存量图节点会失去类型定义，不能原地切）：')
    console.error('  1) 停掉当前 graph-service 进程')
    console.error('  2) GRAPH_ENGINE_SCENE=' + SCENE + ' GRAPH_INTERNAL_TOKEN=<本地口令> \\')
    console.error('       java -jar backend/graph-service/target/graph-service.jar --spring.profiles.active=lite')
    console.error('  3) 重跑本脚本（已是目标场景时会跳过切换，直接灌图与校验）')
    process.exit(3)
  } else {
    record('切换场景', false, 'code=' + res?.code + ' ' + String(res?.message || '').slice(0, 160))
    process.exit(1)
  }
} else {
  record('切换场景', true, '已是目标场景，跳过')
}

// 3) 灌演示图：固定种子，可复现；数量与 README 的 200 对齐
const demo = await call('POST', '/api/graph/admin/demo?studentCount=' + STUDENTS, { token: true })
// nodes 是按类型计数的对象，直接拼进字符串会变成 [object Object]——取总数才有用
const nodeTotal = (() => {
  const n = demo?.data?.nodes
  if (typeof n === 'number') return n
  if (n && typeof n === 'object') return Object.values(n).reduce((a, b) => a + Number(b || 0), 0)
  return 0
})()
record('灌入演示图', demo?.code === 0,
  demo?.code === 0 ? 'nodes=' + nodeTotal + ' edges=' + demo.data?.edges : 'code=' + demo?.code + ' ' + String(demo?.message || ''))

// 4) 跑算法：排行榜与推荐依赖它，不跑就只有图没有结论
const pr = await call('POST', '/api/graph/algo/pagerank', { token: true })
record('PageRank', pr?.code === 0, pr?.code === 0 ? 'engine=' + (pr.data?.engine || '-') : 'code=' + pr?.code + ' ' + String(pr?.message || ''))

// 算法是异步落库的，给它一点时间再读结果；读不到就是失败，不做「大概能行」的判断
await delay(1200)
const rank = await call('GET', '/api/graph/rank/courses?top=3')
record('读取课程榜', rank?.code === 0 && Array.isArray(rank.data) && rank.data.length > 0,
  Array.isArray(rank.data) ? 'top=' + rank.data.length : 'code=' + rank?.code + ' ' + String(rank?.message || ''))

const after = await call('GET', '/api/graph/scene/current')
const sceneOk = after?.data?.sceneId === SCENE
record('确认当前场景', sceneOk, (after?.data?.sceneId || '-') + ' @ ' + (after?.data?.version || '-'))

const failed = steps.filter((s) => !s.ok)
console.log('')
console.log('[接单场景] ' + (steps.length - failed.length) + '/' + steps.length + ' 步通过，场景 ' + (after?.data?.sceneId || '-'))
if (failed.length) {
  failed.forEach((s) => console.error('  FAIL ' + s.name + ' :: ' + (s.detail || '')))
  process.exit(1)
}
console.log('[接单场景] 接单场景已就绪：图谱页的「供需匹配 / 接单闭环」两个 Tab 可打开')
