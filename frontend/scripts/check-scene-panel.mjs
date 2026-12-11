#!/usr/bin/env node
// 场景面板自检（R5）：演示数据必须与 config/engine 的真实配置对齐，
// 否则后端未启动时设置页展示的位置源/隐私口径与线上不一致，比直接报错更误导。
import { readFileSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const repoRoot = root + '/..'
const errors = []
const ok = (name) => console.log('PASS ' + name)
const fail = (name, detail) => { errors.push(name + ' :: ' + detail); console.error('FAIL ' + name + ' :: ' + detail) }

const mockSrc = readFileSync(join(root, 'src/utils/mock.js'), 'utf8')
const runtime = JSON.parse(readFileSync(join(repoRoot, 'config/engine/runtime.json'), 'utf8'))

// 1) 演示数据里的位置源必须和 runtime.json 一致
const kind = runtime.positionSource?.kind
if (mockSrc.includes("positionSourceKind: '" + kind + "'")) ok('位置源类型与 runtime.json 一致（' + kind + '）')
else fail('位置源类型与 runtime.json 一致', 'mock 里的 positionSourceKind 不等于 ' + kind)

const keyEnv = runtime.positionSource?.amapKeyEnv
if (mockSrc.includes("positionSourceKeyEnv: '" + keyEnv + "'")) ok('密钥变量名与 runtime.json 一致（' + keyEnv + '）')
else fail('密钥变量名与 runtime.json 一致', 'mock 里的 positionSourceKeyEnv 不等于 ' + keyEnv)

// 2) 每个场景的 privacy 段必须与配置一致：PII 属性、脱敏方式、共享开关
const scenes = ['campus', 'service-dispatch', 'location-service']
for (const id of scenes) {
  const cfg = JSON.parse(readFileSync(join(repoRoot, 'config/engine/scenes/' + id + '.json'), 'utf8'))
  const p = cfg.privacy || {}
  const pii = (p.piiAttributes || []).join(',')
  const mask = p.mask || 'none'
  const share = p.crossSceneSharing === true
  // 演示数据是按场景整体登记的，逐条比对 JSON 片段。
  // 复杂场景的 SCENE_PROFILE 是多行对象：只取登记起始行会把 privacy 落在后续行上，
  // 比对永远失败。这里按场景键切出整块再比对。
  const snippet = "piiAttributes: [" + (p.piiAttributes || []).map((a) => "'" + a + "'").join(', ') + "]"
  const srcLines = mockSrc.split(String.fromCharCode(10))
  const startIdx = srcLines.findIndex((l) => l.includes("'" + id + "':") || l.trim().startsWith(id + ":"))
  if (startIdx < 0) { fail('场景 ' + id + ' 演示数据存在', 'SCENE_PROFILE 缺少该场景'); continue }
  let endIdx = srcLines.length
  for (let j = startIdx + 1; j < srcLines.length; j++) {
    const t = srcLines[j]
    // 下一个场景登记项或对象结束：块到此为止
    if (/^  ('[^']+'|[A-Za-z][\w-]*):\s*\{/.test(t) || t.startsWith('}')) { endIdx = j; break }
  }
  const block = srcLines.slice(startIdx, endIdx).join(String.fromCharCode(10))
  if (block.includes(snippet) && block.includes("mask: '" + mask + "'") && block.includes('crossSceneSharing: ' + share)) {
    ok('场景 ' + id + ' 隐私口径与配置一致')
  } else {
    fail('场景 ' + id + ' 隐私口径与配置一致', '期望 ' + snippet + ' / mask=' + mask + ' / share=' + share + '，实际块首行 ' + (srcLines[startIdx] || '').trim())
  }
  if (block.includes("name: '" + cfg.scene.name + "'")) ok('场景 ' + id + ' 名称与配置一致')
  else fail('场景 ' + id + ' 名称与配置一致', '期望 ' + cfg.scene.name)
}

// 3) 设置页必须走 sceneApi，且不得出现越界写入口
const settings = readFileSync(join(root, 'src/views/admin/SettingsView.vue'), 'utf8')
if (settings.includes('sceneApi.current()') && settings.includes('sceneApi.list()')) ok('设置页调用 sceneApi 只读接口')
else fail('设置页调用 sceneApi 只读接口', '缺少 current/list 调用')

for (const bad of ['sceneApi.switch', 'sceneApi.rollback']) {
  if (settings.includes(bad)) fail('设置页不得调用运维接口', bad)
  else ok('设置页未调用运维接口：' + bad)
}

// 4) 跨场景共享在前端只能是只读开关
if (/el-switch[^>]*crossSceneSharing[^>]*disabled/.test(settings.replace(/\s+/g, ' ')) || settings.includes('crossSceneSharing) && disabled') || settings.includes(':model-value="!!scene.privacy?.crossSceneSharing" disabled')) {
  ok('跨场景共享开关为只读')
} else {
  fail('跨场景共享开关为只读', '未找到 disabled 绑定')
}

// 5) 接单一键切换脚本（D-01）：必须存在、必须只从环境变量取令牌、且不内嵌任何默认值
import { existsSync } from 'node:fs'
const switchScript = join(root, 'scripts/switch-scene.mjs')
if (existsSync(switchScript)) {
  ok('存在接单一键切换脚本')
  const src = readFileSync(switchScript, 'utf8')
  if (src.includes('process.env.GRAPH_INTERNAL_TOKEN')) ok('脚本从环境变量取内部令牌')
  else fail('脚本从环境变量取内部令牌', '未读取 GRAPH_INTERNAL_TOKEN')
  // 令牌有默认值就等于把口令写进仓库，这是 AGENTS.md 第 4 条的硬边界
  if (/GRAPH_INTERNAL_TOKEN\s*\|\|\s*'[^']+'/.test(src)) fail('脚本不得内嵌令牌默认值', '发现非空默认值')
  else ok('脚本未内嵌令牌默认值')
  if (src.includes('不可热切换')) ok('脚本处理不可热切换分支并给重启指引')
  else fail('脚本处理不可热切换分支并给重启指引', '未识别该错误')
} else {
  fail('存在接单一键切换脚本', '缺少 scripts/switch-scene.mjs')
}

// 6) 图谱页接单区块必须按场景能力显示，不能无条件展示（D-01 的界面侧结论）
const graph = readFileSync(join(root, 'src/views/student/GraphView.vue'), 'utf8')
if (graph.includes('sceneTaskCapable')) ok('图谱页按场景能力控制接单区块')
else fail('图谱页按场景能力控制接单区块', '未找到 sceneTaskCapable')
if (graph.includes('resolveSceneCapability')) ok('图谱页复用场景能力判定工具')
else fail('图谱页复用场景能力判定工具', '未调用 resolveSceneCapability')

// 7) 接单闭环四段（发布/候选/闭环/评价）必须在，且状态用语走映射表（规范 8.6/8.7）
for (const label of ["'发布'", "'候选'", "'闭环'", "'评价'"]) {
  if (graph.includes(label)) ok('图谱浮层四段包含 ' + label)
  else fail('图谱浮层四段包含 ' + label, 'GraphView 的 TABS 缺少该段')
}
const orderLib = readFileSync(join(root, 'src/utils/orderStory.js'), 'utf8')
for (const raw of ['published', 'accepted', 'completed', 'cancelled']) {
  if (!orderLib.includes(raw + ':')) fail('状态映射表覆盖 ' + raw, 'orderStory 的 STATUS_TEXT 缺该取值')
}
if (orderLib.includes('STATUS_TEXT')) ok('状态用语集中在一处映射表')
else fail('状态用语集中在一处映射表', '未找到 STATUS_TEXT')

// 写接口必须真调，不能落 mock：写操作降级成演示数据等于演一遍"发布成功了"
const apiSrc = readFileSync(join(root, 'src/api/index.js'), 'utf8')
for (const path of ['/graph/order/publish', '/graph/order/accept', '/graph/order/complete', '/graph/order/review']) {
  if (apiSrc.includes(path)) ok('api 层已接入 ' + path)
  else fail('api 层已接入 ' + path, '缺少该写接口')
}

console.log(errors.length ? 'FAILED ' + errors.length : 'ALL PASS')
process.exit(errors.length ? 1 : 0)
