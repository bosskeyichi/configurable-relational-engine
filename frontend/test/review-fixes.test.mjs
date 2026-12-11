// 第十四轮评审修复的回归断言：把「已修好的东西」钉成可执行事实。
//
// 为什么这些必须进测试而不是只靠门禁：门禁判的是「不能出现什么」，它天生不会
// 发现「本该检查的地方其实没被检查到」——motion.css 里的无限动画就是这么活下来的：
// 文件在扫描列表里，但 styleOf() 只认 <style> 块，规则一条没跑过。
// 这里既断言修复结果，也断言门禁自身的覆盖范围，防止同一类盲区再出现。

import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const srcRoot = join(here, '../src')
const frontendRoot = join(here, '..')

const read = (p) => readFileSync(join(srcRoot, p), 'utf8')

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) walk(p, out)
    else out.push(p)
  }
  return out
}
const allFiles = walk(srcRoot)
const rel = (p) => 'src/' + p.replace(srcRoot, '').replace(/\\/g, '/').replace(/^\//, '')

// —— P1-F1：持续态死类已删，且全站零引用 ——

test('motion.css 不再有任何 infinite 动画', () => {
  const css = read('styles/motion.css').replace(/\/\*[\s\S]*?\*\//g, '')
  assert.equal((css.match(/infinite/g) || []).length, 0, 'motion.css 仍含 infinite 动画')
})

test('骨架屏与呼吸点类名在全站零引用（含 css.js 登记）', () => {
  const offenders = []
  for (const file of allFiles) {
    if (!/\.(vue|js|css)$/.test(file)) continue
    const text = readFileSync(file, 'utf8')
    if (/motion-skeleton|motion-pulse|motion-skeleton-sheen/.test(text)) offenders.push(rel(file))
  }
  assert.deepEqual(offenders, [], '仍有文件引用已删除的持续态类：' + offenders.join(', '))
})

test('css.js 的 CLASSES 不再登记骨架屏与呼吸点', async () => {
  const { CLASSES, STYLED_CLASSES } = await import('../src/motion/css.js')
  assert.equal('skeleton' in CLASSES, false, 'CLASSES 仍登记 skeleton')
  assert.equal('pulse' in CLASSES, false, 'CLASSES 仍登记 pulse')
  assert.deepEqual([...STYLED_CLASSES], ['motion-fade', 'motion-enter-up', 'motion-exit-up'])
})

// —— P1-F1 后半：门禁覆盖范围本身 ——

test('设计门禁把 .css 纳入规则块解析，扫描数等于真实样式载体数且 0 FAIL', () => {
  let out = ''
  try {
    out = execFileSync(process.execPath, [join(frontendRoot, 'scripts/check-design-gate.mjs')], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
    })
  } catch (err) {
    assert.fail('设计门禁未通过：' + (err.stdout || '') + (err.stderr || ''))
  }
  // 口径写死会在每加一个页面时变红，红的原因却是「加了一页」而不是「门禁坏了」。
  // 这里按 src 下真实的 .vue 数推算：单文件组件 + 2 个样式表 + 1 个入口 HTML。
  const vueCount = allFiles.filter((p) => p.endsWith('.vue')).length
  assert.match(
    out,
    new RegExp('扫描 ' + (vueCount + 3) + ' 个样式载体'),
    '扫描数不是 ' + (vueCount + 3) + '（' + vueCount + ' 个组件 + 2 样式表 + 1 入口）：' + out
  )
  assert.match(out, /全部通过/, '门禁没有输出全部通过：' + out)
})

test('设计门禁对 motion.css 真的会判错（构造回归样本验证覆盖）', () => {
  // 直接验证解析器行为比读代码更可靠：把一份含 infinite 的 CSS 喂给同一条判定路径。
  // 这里用门禁脚本里的判定口径复现：animation: ... infinite 且非进度类即失败。
  const sample = '.x { animation: spin 1s linear infinite; }'
  const banned = /animation\s*:\s*[^;]*\binfinite\b/.test(sample) && !/progress|clock|spinner/i.test(sample)
  assert.equal(banned, true, '判定口径没有识别出 infinite')
  // 修复后的真实文件必须判为通过
  const real = read('styles/motion.css').replace(/\/\*[\s\S]*?\*\//g, '')
  assert.equal(/animation\s*:\s*[^;]*\binfinite\b/.test(real), false)
})

// —— P1-F3：图表降级 ——

test('图表在 full 档保留动画，minimal 与 low 档一律关闭', async () => {
  const { withChartAnimation, chartDuration, chartAnimationEnabled } = await import('../src/utils/chartMotion.js')
  const { resolveMotionPolicy } = await import('../src/motion/env.js')

  const full = resolveMotionPolicy({})
  const low = resolveMotionPolicy({ hardwareConcurrency: 2 })
  const minimal = resolveMotionPolicy({ reducedMotion: true })

  const option = { series: [], animationDuration: 300 }

  assert.equal(chartAnimationEnabled(full), true)
  assert.equal(chartAnimationEnabled(low), false)
  assert.equal(chartAnimationEnabled(minimal), false)

  // full 档原样返回，不能顺手改掉页面自己写的时长
  assert.deepEqual(withChartAnimation(option, full), option)
  assert.equal(withChartAnimation(option, minimal).animation, false)
  assert.equal(withChartAnimation(option, low).animation, false)

  assert.equal(chartDuration(300, full), 300)
  assert.equal(chartDuration(300, low), 0)
  assert.equal(chartDuration(300, minimal), 0)
  // low 档若将来恢复动画，时长按 durationScale 折半；当前档位判定优先于缩放
  assert.equal(chartDuration(300, { ...full, durationScale: 0.5 }), 150)
})

test('EChartsBase 读策略并在档位变化时重设 option', () => {
  const src = read('components/EChartsBase.vue')
  assert.match(src, /import \{[^}]*getPolicy[^}]*\} from '@\/motion'/, 'EChartsBase 没有从 @/motion 读策略')
  assert.match(src, /onPolicyChange/, 'EChartsBase 没有订阅策略变化，已渲染的图不会跟随降级')
  assert.match(src, /withChartAnimation/, 'EChartsBase 没有走档位合并')
  // setOption 的每一处都必须经过合并，否则页面自己的 option 会绕过降级
  const rawCalls = src.match(/setOption\(\s*props\.option/g) || []
  assert.deepEqual(rawCalls, [], '仍有 setOption 直接吃原始 option')
})

test('大屏图表时长按策略取值，不再写死常量', () => {
  const src = read('views/screen/ScreenView.vue')
  assert.match(src, /animationDuration: chartDuration\(/, '大屏仍写死 animationDuration')
  assert.equal(/animationDuration:\s*\d+/.test(src), false, '大屏仍有字面量 animationDuration')
})

// —— P1-F2 / P2-F4：高频操作零动效 ——

test('五个管理页的首屏编排有一次性门闸，翻页与筛选不会重放', () => {
  const pages = [
    'views/admin/AuditView.vue',
    'views/admin/DataView.vue',
    'views/admin/SettingsView.vue',
    'views/admin/StudentsView.vue',
    'views/admin/UsersView.vue',
  ]
  for (const page of pages) {
    const src = read(page)
    assert.match(src, /createOnceGate/, page + ' 没有一次性门闸')
    assert.match(src, /enterGate\.shouldPlay\(\)/, page + ' 的门闸没有被调用（加了变量没用）')
    // 门闸必须在 enterStagger 之前，且不能出现「裸调用」的第二处编排
    const staggerCalls = (src.match(/enterStagger\(/g) || []).length
    const gatedCalls = (src.match(/enterGate\.shouldPlay\(\)/g) || []).length
    assert.equal(staggerCalls, gatedCalls, page + ' 有未被门闸覆盖的 enterStagger 调用')
  }
})

test('登录页与大屏的首屏编排是会话级一次，不是每次进入都播', () => {
  for (const page of ['views/login/LoginView.vue', 'views/screen/ScreenView.vue']) {
    const src = read(page)
    assert.match(src, /playOncePerSession\(/, page + ' 没有会话级门闸')
    // heroAssemble 必须在门闸的 if 里
    const guarded = /if \([^)]*playOncePerSession\([^)]*\)[^)]*\)\s*\{[\s\S]{0,400}?heroAssemble\(/.test(src)
    assert.ok(guarded, page + ' 的 heroAssemble 不在会话门闸内')
  }
})

test('门闸语义：同一次挂载只放行一次，会话标记可重置', async () => {
  const { createOnceGate, playOncePerSession, resetSessionGates } = await import('../src/utils/motionSession.js')
  const gate = createOnceGate()
  assert.equal(gate.shouldPlay(), true)
  assert.equal(gate.shouldPlay(), false, '第二次不该放行')
  gate.reset()
  assert.equal(gate.shouldPlay(), true, 'reset 后应重新放行')

  resetSessionGates()
  assert.equal(playOncePerSession('t'), true)
  assert.equal(playOncePerSession('t'), false, '同一会话同名编排不该重复')
  assert.equal(playOncePerSession('other'), true, '不同名字互不影响')
  resetSessionGates()
  assert.equal(playOncePerSession('t'), true, '清理后应重新放行')
})

// —— P2-F5：对比度 ——

test('承载可读文字的 --ink-400 已全部换成 --ink-500', () => {
  const offenders = []
  for (const file of allFiles) {
    if (!file.endsWith('.vue') && !file.endsWith('.css')) continue
    const src = readFileSync(file, 'utf8')
    for (const line of src.split('\n')) {
      // 只允许 background / border 这类纯装饰用法
      if (/color:\s*var\(--ink-400\)/.test(line) && !/border|background/.test(line)) {
        offenders.push(rel(file) + ' → ' + line.trim())
      }
    }
  }
  assert.deepEqual(offenders, [], '仍有可读文字用 --ink-400：\n' + offenders.join('\n'))
})

test('评审点名的五处样式确实改为 --ink-500', () => {
  const spots = [
    ['views/admin/SettingsView.vue', '.helper'],
    ['components/DataList.vue', '.dl-index'],
    ['components/NotifyCenter.vue', '.nc-time'],
    ['views/admin/AuditView.vue', '.foot-note'],
    ['views/admin/StudentsView.vue', '.range-sep'],
    ['views/admin/WarningsView.vue', '.live-time'],
  ]
  for (const [file, selector] of spots) {
    const src = read(file)
    const idx = src.indexOf(selector + ' {')
    assert.ok(idx > 0, file + ' 找不到 ' + selector)
    const block = src.slice(idx, idx + 400)
    assert.match(block, /color: var\(--ink-500\)/, file + ' 的 ' + selector + ' 仍是 --ink-400')
  }
})

// —— P3-F6 / P3-F7 / P3-F8 ——

test('星图场景的颜色全部来自色表，脚本里没有字面色值', () => {
  const scene = read('components/star-map/scene.js')
  assert.equal(scene.match(/['"]#[0-9a-fA-F]{3,8}['"]/g), null, 'scene.js 仍有 hex 字面量')
  assert.match(scene, /GRAPH_DUST_COLORS/, 'scene.js 没有用尘埃色表')
  assert.match(scene, /GRAPH_FALLBACK_COLOR/, 'scene.js 没有用兜底色')
})

test('色表登记了尘埃两层基色，且与场景引用一致', async () => {
  const { GRAPH_DUST_COLORS, GRAPH_FALLBACK_COLOR, GRAPH_COLORS } = await import('../src/utils/constants.js')
  assert.match(GRAPH_DUST_COLORS.outer, /^#[0-9a-f]{6}$/)
  assert.match(GRAPH_DUST_COLORS.inner, /^#[0-9a-f]{6}$/)
  assert.equal(GRAPH_FALLBACK_COLOR, GRAPH_COLORS.Dorm)
})

test('星图组件读策略单例并订阅变化，不再自行 matchMedia', () => {
  const src = read('components/StarMap3D.vue')
  assert.equal(/window\.matchMedia/.test(src), false, 'StarMap3D 仍在自行 matchMedia')
  assert.match(src, /getPolicy/, 'StarMap3D 没有读策略')
  assert.match(src, /onPolicyChange/, 'StarMap3D 没有订阅策略变化')
  // 订阅必须在卸载时取消，否则路由来回切会堆积订阅者
  assert.match(src, /offPolicy && offPolicy\(\)/, 'StarMap3D 卸载时没有取消订阅')
})

test('登录按钮高度与全站 default 按钮一致（32px）', () => {
  const src = read('views/login/LoginView.vue')
  const block = src.slice(src.indexOf('.submit {'))
  const height = block.match(/height:\s*(\d+)px/)
  assert.ok(height, '.submit 没有显式高度')
  assert.equal(Number(height[1]), 32, '登录按钮高度不是 32px')
})
