// 站内消息页的接线断言：页面存在不是交付标准，入口、文案口径与 WS 分支都要能静态验证。
//
// 为什么钉这几条：这一页同时出现在三个业务域，最容易复发的是
// 「对端称呼写死成同学」和「私信帧混进系统通知的未读计数」。
// 两者编译都不会报错，只有切到企业/医院场景或收到私信时才会露出来。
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
const view = read('src/views/common/MessageView.vue')
const ws = read('src/utils/websocket.js')
const api = read('src/api/index.js')

test('三个场景都把站内消息挂进导航，标签统一', () => {
  for (const id of ['campus', 'enterprise', 'hospital']) {
    const cfg = scene(id)
    assert.equal(cfg.ui.nav.includes('messages'), true, id + ' 的 ui.nav 缺少 messages，菜单不会出现该页')
    assert.equal(cfg.ui.labels.messages, '站内消息', id + ' 的 labels 缺少 messages')
  }
})

test('路由注册 messages 并接入场景裁剪', () => {
  assert.match(router, /path: 'messages'/)
  assert.match(router, /name: 'messages'/)
  assert.match(router, /@\/views\/common\/MessageView\.vue/)
  assert.match(router, /title: '站内消息'[\s\S]{0,80}page: 'messages'/)
})

test('对端称呼由 sceneUi persona 驱动，不写死某一种叫法', () => {
  assert.match(view, /scene\.persona\.value\.peer/)
  assert.equal(/['"]同学['"]/.test(view), false, '页面写死了「同学」，员工端与医护端会说错')
  assert.match(view, /scene\.pageTitle\('messages'/)
  // 页面不按场景 id 分支：一份界面服务三个业务域
  assert.equal(/scene\.sceneId[\s\S]{0,40}[!=]==?/.test(view), false, '页面按 sceneId 硬判了场景')
})

test('打开对话即标记已读，并刷新总未读', () => {
  assert.match(view, /dmApi\.read\(peerId\)/)
  assert.match(view, /dmApi\.unread\(\)/)
  assert.match(view, /markRead\(t\.peerId\)/)
})

test('当前对话只追加不重拉，其余情况刷新列表与角标', () => {
  assert.match(view, /onWsDm\(handleDm\)/)
  assert.match(view, /fromId === activePeerId\.value/)
  // 会话全文只在 openPeer 里拉一次；WS 追加若也拉全文，会打断阅读位置
  assert.equal((view.match(/dmApi\.conversation\(/g) || []).length, 1, 'WS 分支里又重拉了当前对话')
})

test('私信帧走独立分发，不污染通知未读计数', () => {
  assert.match(ws, /export function onWsDm/)
  assert.match(ws, /if \(msg\.type === 'DM'\)/)
  const dmAt = ws.indexOf("msg.type === 'DM'")
  const notifAt = ws.indexOf('if (msg.msgType)')
  assert.ok(dmAt > 0, 'websocket.js 没有私信分发分支')
  assert.ok(notifAt > 0 && dmAt < notifAt, '私信分支必须在通知分发之前返回')
})

test('dmApi 五个方法定义完整且都被页面调用', () => {
  const start = api.indexOf('export const dmApi')
  assert.ok(start > 0, 'api/index.js 没有 dmApi')
  const block = api.slice(start, api.indexOf('\n}', start))
  for (const method of ['send', 'conversation', 'conversations', 'read', 'unread']) {
    assert.match(block, new RegExp('\\b' + method + ':'), 'dmApi 缺少 ' + method)
    assert.match(view, new RegExp('dmApi\\.' + method + '\\('), '页面没有调用 dmApi.' + method)
  }
  assert.match(api, /dm: dmApi/, '默认导出的 api 对象里没有挂 dm')
})
