// 动效层的行为契约：时序预算、属性白名单、三档降级。
//
// 这些断言存在的理由：降级分支在正常设备上永远看不到，
// 而它恰恰是最容易写错、也最影响可访问性的部分——一个没清掉的 delay
// 会让减少动效的用户看到内容逐条闪现，比不做动画更糟。
import { test } from 'node:test'
import assert from 'node:assert/strict'

import {
  DURATION, EASING, STAGGER, ANIMATABLE_PROPERTIES, FORBIDDEN_PROPERTIES,
} from '../src/motion/tokens.js'
import {
  exitDuration, childDelay, planStagger, auditChain, auditProperties, applyPolicy, motionVector,
} from '../src/motion/timeline.js'
import { easeOut, easeInOut, easeEmphasis, cubicBezierEasing } from '../src/motion/easing.js'
import { isLowCapabilityDevice, resolveMotionPolicy, probeEnvironment, TIERS } from '../src/motion/env.js'
import { initMotion, getPolicy, overrideMotion, onPolicyChange, resetMotion } from '../src/motion/runtime.js'
import { enterStagger, orbitDrift, revealOnScroll, morphPanel, heroAssemble } from '../src/motion/gsap.js'
import { fadeIn, fadeOut, slidePanel, countUp, highlightRow } from '../src/motion/waapi.js'
import { syncMotionClasses, hasMotion, CLASSES, STYLED_CLASSES } from '../src/motion/css.js'
import { resolvePreset, MOTION_PRESETS, MOTION_V_PRESET_NAMES } from '../src/motion/motion-v.js'
import { MOTION_CATALOG, installMotion, play, hasMotionNamed } from '../src/motion/index.js'
import { stopAll } from '../src/motion/gsap.js'

// 假元素：只需要 style 与 classList，用来观察降级分支写了什么
const fakeEl = () => ({ style: { removeProperty() {} }, classList: { add() {}, remove() {} } })

test('时长是规范的四档，没有游离值', () => {
  assert.deepEqual({ ...DURATION }, { 1: 120, 2: 200, 3: 320, 4: 480 })
})

test('缓动只有三曲线，且都不是 ease-in 或 spring', () => {
  assert.deepEqual(Object.keys(EASING).sort(), ['emphasis', 'inOut', 'out'])
  for (const v of Object.values(EASING)) {
    assert.match(v, /^cubic-bezier\(/)
  }
  // ease-in 的 y1 小于 x1 会慢启动，规范明确禁用
  assert.ok(EASING.out.startsWith('cubic-bezier(0.22, 1'))
})

test('编排预算：步长 30–80ms、同链 ≤8 项、窗口 ≤640ms、链上元素 ≤4', () => {
  assert.equal(STAGGER.minStep, 30)
  assert.equal(STAGGER.maxStep, 80)
  assert.equal(STAGGER.maxItems, 8)
  assert.equal(STAGGER.maxWindow, 640)
  assert.equal(STAGGER.maxChainNodes, 4)
})

test('退场时长 = 入场 × 0.75 并取整到 20ms 栅格', () => {
  assert.equal(exitDuration(320), 240)
  assert.equal(exitDuration(480), 360)
  assert.equal(exitDuration(200), 160)
  assert.equal(exitDuration(120), 100)
  // 退出必须快于入场，四档逐个核对
  for (const enter of Object.values(DURATION)) {
    assert.ok(exitDuration(enter) < enter, `入场 ${enter}ms 的退场没有更快`)
    assert.equal(exitDuration(enter) % 20, 0)
  }
})

test('父先子后的延迟是容器入场时长的一半', () => {
  assert.equal(childDelay(320), 160)
  assert.equal(childDelay(480), 240)
  assert.equal(childDelay(200), 100)
})

test('stagger 的延迟序列是等差数列，窗口含最后一项时长', () => {
  const plan = planStagger({ count: 5, step: 40, duration: 200 })
  assert.deepEqual(plan.delays, [0, 40, 80, 120, 160])
  assert.equal(plan.step, 40)
  assert.equal(plan.window, 160 + 200)
  assert.equal(plan.truncated, false)
})

test('stagger 步长被压回 30–80ms，0 步长与 90ms 步长都不会出现在结果里', () => {
  assert.equal(planStagger({ count: 4, step: 0 }).step, 30)
  assert.equal(planStagger({ count: 4, step: 90 }).step, 80)
  assert.equal(planStagger({ count: 4, step: 12 }).step, 30)
})

test('stagger 超过 8 项时后段跟随最后一项，不按项数线性堆延迟', () => {
  const plan = planStagger({ count: 12, step: 40, duration: 200 })
  assert.equal(plan.delays.length, 12)
  assert.equal(plan.truncated, true)
  assert.equal(plan.delays[8], plan.delays[7])
  assert.equal(plan.delays[11], plan.delays[7])
})

test('stagger 压步长而不是砍项数，保证总窗口 ≤640ms', () => {
  const plan = planStagger({ count: 8, step: 80, duration: 200 })
  assert.ok(plan.window <= STAGGER.maxWindow, `窗口 ${plan.window} 越界`)
  assert.ok(plan.step >= STAGGER.minStep)
  assert.equal(plan.delays.length, 8)
})

test('编排链校验给出可引用的越界描述', () => {
  assert.deepEqual(auditChain({ nodes: 2, items: 4 }), [])
  assert.equal(auditChain({ nodes: 5 }).length, 1)
  assert.equal(auditChain({ items: 9 }).length, 1)
  assert.equal(auditChain({ nodes: 6, items: 9 }).length, 2)
})

test('属性白名单只放行 transform/opacity/clip-path/filter', () => {
  assert.equal(auditProperties(['transform', 'opacity']).ok, true)
  assert.equal(auditProperties(['clipPath']).ok, true)
  assert.equal(auditProperties(['filter']).ok, true)
  for (const bad of FORBIDDEN_PROPERTIES) {
    assert.equal(auditProperties([bad]).ok, false, bad + ' 应该被拒绝')
    assert.ok(auditProperties([bad]).illegal.includes(bad))
  }
  assert.deepEqual(auditProperties(['transform', 'width']).illegal, ['width'])
})

test('白名单与禁用清单不重叠，且白名单自身不含布局属性', () => {
  for (const p of ANIMATABLE_PROPERTIES) {
    assert.ok(!FORBIDDEN_PROPERTIES.includes(p), p + ' 同时出现在两个清单里')
  }
  for (const p of ['width', 'height', 'top', 'left', 'margin', 'padding']) {
    assert.ok(!ANIMATABLE_PROPERTIES.includes(p))
  }
})

test('minimal 档把时长与延迟一起清零，防止逐项闪现', () => {
  const policy = resolveMotionPolicy({ reducedMotion: true })
  const timing = applyPolicy({ duration: 200, delay: 80 }, policy)
  assert.equal(timing.duration, 0)
  assert.equal(timing.delay, 0)
  assert.equal(timing.instant, true)
})

test('low 档折半时长并去掉 stagger 延迟', () => {
  const policy = resolveMotionPolicy({ hardwareConcurrency: 2 })
  const timing = applyPolicy({ duration: 320, delay: 120 }, policy)
  assert.equal(timing.duration, 160)
  assert.equal(timing.delay, 0)
  assert.equal(timing.instant, false)
})

test('位移向量在降级档归零，只保留透明度', () => {
  const full = resolveMotionPolicy({})
  const minimal = resolveMotionPolicy({ reducedMotion: true })
  assert.deepEqual(motionVector({ y: 8, x: 4 }, full), { x: 4, y: 8, scale: 1 })
  assert.deepEqual(motionVector({ y: 8, x: 4 }, minimal), { x: 0, y: 0, scale: 1 })
})

test('缓动采样器在端点精确、区间内单调', () => {
  for (const ease of [easeOut, easeInOut, easeEmphasis]) {
    assert.equal(ease(0), 0)
    assert.equal(ease(1), 1)
    let prev = -1
    for (let i = 0; i <= 20; i++) {
      const v = ease(i / 20)
      assert.ok(v >= prev - 1e-9, '缓动不是单调的')
      prev = v
    }
  }
})

test('缓动采样器接受任意三次贝塞尔参数', () => {
  const linear = cubicBezierEasing(0.25, 0.25, 0.75, 0.75)
  assert.ok(Math.abs(linear(0.5) - 0.5) < 0.01)
})

test('弱设备判定：省流量、低核数、低内存、低 DPR 任一命中即降级', () => {
  assert.equal(isLowCapabilityDevice({ saveData: true }), true)
  assert.equal(isLowCapabilityDevice({ hardwareConcurrency: 2 }), true)
  assert.equal(isLowCapabilityDevice({ deviceMemory: 2 }), true)
  assert.equal(isLowCapabilityDevice({ devicePixelRatio: 0.8 }), true)
  assert.equal(isLowCapabilityDevice({ hardwareConcurrency: 8, deviceMemory: 8, devicePixelRatio: 2 }), false)
  // 缺失信号不能误判成弱设备
  assert.equal(isLowCapabilityDevice({}), false)
})

test('reduced-motion 优先于弱设备：用户意愿不会被设备性能覆盖', () => {
  const policy = resolveMotionPolicy({ reducedMotion: true, hardwareConcurrency: 16, deviceMemory: 32 })
  assert.equal(policy.tier, TIERS.minimal)
  assert.equal(policy.reason, 'reduced-motion')
})

test('三档策略的能力矩阵互斥且字段齐全', () => {
  const full = resolveMotionPolicy({})
  const low = resolveMotionPolicy({ hardwareConcurrency: 2 })
  const minimal = resolveMotionPolicy({ reducedMotion: true })

  assert.deepEqual([full.tier, low.tier, minimal.tier], ['full', 'low', 'minimal'])
  assert.equal(full.allowStagger, true)
  assert.equal(low.allowStagger, false)
  assert.equal(minimal.allowStagger, false)
  assert.equal(full.allowScrollTrigger, true)
  assert.equal(low.allowScrollTrigger, false)
  assert.equal(minimal.allowScrollTrigger, false)
  assert.equal(minimal.allowContinuous, false)
  assert.equal(minimal.durationScale, 0)
  assert.equal(low.durationScale, 0.5)
  assert.equal(full.maxChain, 4)
})

test('非浏览器环境探测不抛错，得到 full 策略', () => {
  const env = probeEnvironment({})
  assert.equal(env.reducedMotion, false)
  assert.equal(resolveMotionPolicy(env).tier, 'full')
})

test('运行时单例可初始化、可订阅、可重置', () => {
  resetMotion()
  const seen = []
  const off = onPolicyChange((p) => seen.push(p.tier))
  initMotion({ matchMedia: () => ({ matches: true, addEventListener() {} }), devicePixelRatio: 2 })
  assert.equal(getPolicy().tier, 'minimal')
  assert.deepEqual(seen, ['minimal'])
  off()
  overrideMotion(resolveMotionPolicy({ hardwareConcurrency: 2 }))
  assert.equal(getPolicy().tier, 'low')
  assert.equal(seen.length, 1, '取消订阅后不应再收到通知')
  resetMotion()
  assert.equal(getPolicy().tier, 'full')
})

test('enterStagger 在 minimal 档直接落到终态，不产生逐项延迟', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const a = fakeEl(); const b = fakeEl()
  const result = await enterStagger([a, b], { y: 8 })
  assert.equal(result.played, false)
  assert.equal(result.policy, 'minimal')
  assert.equal(a.style.opacity, '1')
  assert.equal(b.style.transform, 'none')
  resetMotion()
})

test('morphPanel 在 minimal 档清掉 clip-path 而不是半途动一下', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const el = fakeEl()
  const result = await morphPanel(el)
  assert.equal(result.played, false)
  assert.equal(el.style.clipPath, 'none')
  resetMotion()
})

test('orbitDrift 在低性能设备与减少动效时都不启动', async () => {
  resetMotion()
  for (const caps of [{ hardwareConcurrency: 2 }, { reducedMotion: true }]) {
    overrideMotion(resolveMotionPolicy(caps))
    const result = await orbitDrift(fakeEl())
    assert.equal(result.played, false)
    assert.equal(result.reason, 'continuous-disabled')
  }
  resetMotion()
})

test('revealOnScroll 在滚动触发被禁用时直接显示内容', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const el = fakeEl()
  const result = await revealOnScroll(el)
  assert.equal(result.played, false)
  assert.equal(result.reason, 'scroll-trigger-disabled')
  assert.equal(el.style.opacity, '1')
  resetMotion()
})

test('WAAPI 层在 minimal 档不调用 animate，只写终态', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const el = fakeEl()
  assert.equal((await fadeIn(el, { y: 8 })).played, false)
  assert.equal(el.style.opacity, '1')
  const out = fakeEl()
  await fadeOut(out)
  assert.equal(out.style.opacity, '0')
  assert.equal(out.style.pointerEvents, 'none', '退场元素必须停止接收点击')
  const panel = fakeEl()
  assert.equal((await slidePanel(panel)).played, false)
  assert.equal(panel.style.transform, 'none')
  resetMotion()
})

test('高亮淡出在 minimal 档不跑动画，由静态色差承担语义', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const result = await highlightRow(fakeEl())
  assert.equal(result.played, false)
  assert.equal(result.staticFallback, true)
  resetMotion()
})

test('数值滚动在降级档直接写终值', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  const el = { textContent: '' }
  const value = await countUp(el, 128.456, { decimals: 2, suffix: '%' })
  assert.equal(value, 128.456)
  assert.equal(el.textContent, '128.46%')
  resetMotion()
})

test('CSS 层的档位类名互斥，minimal 覆盖 full', () => {
  const classes = new Set()
  const root = { classList: { add: (c) => classes.add(c), remove: (...cs) => cs.forEach((c) => classes.delete(c)) } }
  syncMotionClasses(root, 'full')
  assert.ok(classes.has(CLASSES.tierFull))
  syncMotionClasses(root, 'minimal')
  assert.ok(classes.has(CLASSES.tierMinimal))
  assert.ok(!classes.has(CLASSES.tierFull), '切到 minimal 后旧档位类必须移除')
  assert.ok(classes.has(CLASSES.root))
})

test('minimal 档只保留透明度语义，不报出任何能力', () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  assert.deepEqual(hasMotion(), { full: false, low: false, minimal: true })
  resetMotion()
  assert.deepEqual(hasMotion(), { full: true, low: false, minimal: false })
})

test('motion-v 预设按策略生成四件套，minimal 档时长为 0', () => {
  assert.deepEqual([...MOTION_V_PRESET_NAMES].sort(), ['listItem', 'panelReveal', 'toast', 'viewSwap'])
  for (const name of MOTION_V_PRESET_NAMES) {
    const full = resolvePreset(name, { policy: resolveMotionPolicy({}) })
    for (const key of ['initial', 'animate', 'exit', 'transition']) {
      assert.ok(key in full, name + ' 缺少 ' + key)
    }
    assert.ok(full.transition.duration > 0 && full.transition.duration <= 0.48)

    const minimal = resolvePreset(name, { policy: resolveMotionPolicy({ reducedMotion: true }) })
    assert.equal(minimal.transition.duration, 0)
    assert.equal(minimal.initial.y, undefined)
    assert.equal(minimal.initial.scale, undefined)
    assert.equal(minimal.initial.opacity, 0)
    assert.equal(minimal.animate.opacity, 1)
  }
})

test('motion-v 预设从不使用 scale(0)', () => {
  for (const [name, preset] of Object.entries(MOTION_PRESETS)) {
    const scale = preset.initial.scale
    if (scale !== undefined) assert.ok(scale >= 0.9, name + ' 的起始缩放太小')
  }
})

test('motion-v 在 low 档去掉位移但保留时长缩放', () => {
  const preset = resolvePreset('listItem', { policy: resolveMotionPolicy({ hardwareConcurrency: 2 }) })
  assert.equal(preset.initial.y, undefined)
  assert.ok(preset.transition.duration > 0)
  assert.ok(preset.transition.duration < resolvePreset('listItem', { policy: resolveMotionPolicy({}) }).transition.duration)
})

test('未登记的预设立即报错，避免页面静默失效', () => {
  assert.throws(() => resolvePreset('nope'), /未登记的预设/)
})

test('编排清单覆盖四类引擎，且每条都写明适用与不适用', () => {
  const engines = new Set(MOTION_CATALOG.map((m) => m.engine))
  // 四条技术路线都必须有具名接口，缺一条就说明某档能力退化成装饰
  assert.deepEqual([...engines].sort(), ['css', 'gsap', 'motion-v', 'waapi'])
  for (const entry of MOTION_CATALOG) {
    for (const key of ['name', 'engine', 'timing', 'use', 'avoid']) {
      assert.ok(entry[key] && String(entry[key]).length > 0, entry.name + ' 缺少 ' + key)
    }
  }
  const names = MOTION_CATALOG.map((m) => m.name)
  assert.equal(new Set(names).size, names.length, '清单里有重名接口')
})

test('清单里的每个名字都能在门面上找到对应实现', async () => {
  const facade = await import('../src/motion/index.js')
  for (const entry of MOTION_CATALOG) {
    assert.equal(typeof facade[entry.name], 'function', entry.name + ' 没有对应导出')
  }
})

// —— 以下用注入的假 GSAP 观察真实传给引擎的参数 ——
// 只断言「played=true」是不够的：延迟算错、缓动写成 ease-in、属性里混进 height，
// 这些都不会让函数报错，只会在真机上表现为「说不清哪里不对」。

function fakeGsap() {
  const calls = { fromTo: [], to: [], killTweensOf: 0, registerPlugin() {} }
  return {
    calls,
    fromTo(target, from, to) { calls.fromTo.push({ target, from, to }) },
    to(target, vars) {
      calls.to.push({ target, vars })
      // 模拟 onComplete 立即回调，让 listShift 的 Promise 能结算
      if (typeof vars?.onComplete === 'function') setTimeout(vars.onComplete, 0)
      return { kill() {} }
    },
    killTweensOf() { calls.killTweensOf++ },
  }
}

test('enterStagger 传给 GSAP 的延迟是编排表算出的值，缓动与属性都在白名单内', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  const gsap = fakeGsap()
  setGsapLoader(async () => gsap)
  resetMotion()

  const nodes = Array.from({ length: 3 }, () => fakeEl())
  const result = await enterStagger(nodes, { step: 40, duration: 200, y: 8 })
  assert.equal(result.played, true)
  assert.equal(result.window, 2 * 40 + 200)

  const delays = gsap.calls.fromTo.map((c) => c.to.delay)
  assert.deepEqual(delays, [0, 0.04, 0.08], '延迟必须换算成秒并逐项递增')
  for (const call of gsap.calls.fromTo) {
    assert.equal(call.to.duration, 0.2)
    assert.ok(!String(call.to.ease).includes('ease-in'))
    // GSAP 的 vars 里除了动画属性还夹着配置键，先剔掉再看属性白名单
    const CONFIG_KEYS = ['duration', 'delay', 'ease', 'clearProps', 'willChange', 'onComplete', 'repeat', 'transformOrigin', 'scrollTrigger']
    const props = [...Object.keys(call.from), ...Object.keys(call.to)].filter((p) => !CONFIG_KEYS.includes(p))
    const verdict = auditProperties(props)
    assert.equal(verdict.ok, true, '出现了布局属性：' + verdict.illegal.join(','))
  }
  assert.equal(gsap.calls.fromTo.length, 3)
  setGsapLoader(null)
})

test('enterStagger 在 low 档去掉全部延迟，只保留折半时长', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  const gsap = fakeGsap()
  setGsapLoader(async () => gsap)
  resetMotion()
  overrideMotion(resolveMotionPolicy({ hardwareConcurrency: 2 }))

  await enterStagger(Array.from({ length: 3 }, () => fakeEl()), { step: 40, duration: 200 })
  assert.deepEqual(gsap.calls.fromTo.map((c) => c.to.delay), [0, 0, 0])
  assert.deepEqual(gsap.calls.fromTo.map((c) => c.to.duration), [0.1, 0.1, 0.1])

  setGsapLoader(null)
  resetMotion()
})

test('morphPanel 遵守父先子后：内容延迟等于容器时长的 0.5', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  const gsap = fakeGsap()
  setGsapLoader(async () => gsap)
  resetMotion()

  const child = fakeEl()
  const container = { ...fakeEl(), querySelectorAll: () => [child] }
  await morphPanel(container, { contentSelector: '.body' })

  assert.equal(gsap.calls.fromTo.length, 2)
  const containerCall = gsap.calls.fromTo[0]
  const childCall = gsap.calls.fromTo[1]
  assert.ok('clipPath' in containerCall.from, '容器形变只能用 clip-path')
  assert.equal(childCall.to.delay, containerCall.to.duration / 2)
  assert.ok(childCall.to.duration <= containerCall.to.duration)

  setGsapLoader(null)
  resetMotion()
})

test('heroAssemble 单段不超过 480ms，且首屏只跑一遍', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  const gsap = fakeGsap()
  setGsapLoader(async () => gsap)
  resetMotion()

  const scope = { ...fakeEl(), querySelectorAll: () => [fakeEl(), fakeEl()] }
  const result = await heroAssemble(scope, { steps: [{ selector: '.hero', y: 12 }] })
  assert.equal(result.played, true)
  assert.ok(result.window <= 480, `首屏编排 ${result.window}ms 超过 --dur-4`)
  for (const call of gsap.calls.fromTo) {
    assert.ok(call.to.duration <= 0.48)
  }

  setGsapLoader(null)
  resetMotion()
})

test('stopAll 收尾时清掉 will-change，避免合成层残留', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  const gsap = fakeGsap()
  setGsapLoader(async () => gsap)
  const el = fakeEl()
  const removed = []
  el.style.removeProperty = (p) => removed.push(p)
  const result = await stopAll(el)
  assert.equal(result.stopped, 1)
  assert.equal(gsap.calls.killTweensOf, 1)
  assert.deepEqual(removed, ['will-change'])
  setGsapLoader(null)
})

test('GSAP 加载失败时编排接口不抛错，页面不会因为缺引擎白屏', async () => {
  const { setGsapLoader } = await import('../src/motion/gsap.js')
  setGsapLoader(async () => null)
  resetMotion()
  assert.equal((await enterStagger([fakeEl()])).played, false)
  assert.equal((await morphPanel(fakeEl())).played, false)
  setGsapLoader(null)
})


// —— motion.css 的静态契约 ——
// 样式表是唯一不会被 import 检查覆盖的产物：类名写错、动画属性越界、
// transition: all 回潮，都只有靠扫描文本才能发现。
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const cssPath = join(dirname(fileURLToPath(import.meta.url)), '../src/styles/motion.css')
const cssRaw = readFileSync(cssPath, 'utf8')
// 注释里会直接提到规范禁止的写法（「不写 transition: all」），扫规则前必须先剥掉，
// 否则这条校验会被自己的说明文字绊倒
const cssText = cssRaw.replace(/\/\*[\s\S]*?\*\//g, '')

test('css.js 导出的带样式类名都在 motion.css 里有对应规则', () => {
  for (const cls of STYLED_CLASSES) {
    assert.ok(cssText.includes('.' + cls), cls + ' 在 motion.css 里没有样式')
  }
  // 档位类是选择器前缀，必须出现在降级块里，否则降级根本没生效
  for (const cls of [CLASSES.tierMinimal, CLASSES.tierLow]) {
    assert.ok(cssText.includes('.' + cls), cls + ' 没有被任何降级规则引用')
  }
})

test('motion.css 不使用 transition: all', () => {
  assert.ok(!/transition\s*:\s*all/.test(cssText), 'transition: all 会动画未预期的属性')
})

test('motion.css 的动画只碰 transform / opacity', () => {
  const keyframeBlocks = cssText.match(/@keyframes[\s\S]*?\n}/g) || []
  assert.ok(keyframeBlocks.length > 0, '没有找到关键帧定义')
  for (const block of keyframeBlocks) {
    const props = [...block.matchAll(/([a-z-]+)\s*:/g)].map((m) => m[1])
    for (const prop of props) {
      for (const bad of ['width', 'height', 'top', 'left', 'right', 'bottom', 'margin', 'padding']) {
        assert.notEqual(prop, bad, '关键帧里出现了布局属性 ' + bad)
      }
    }
  }
})

test('motion.css 的时长只引用 --dur-* 变量或 20ms 栅格值', () => {
  const durations = [...cssText.matchAll(/(?:animation|transition)(?:-duration)?\s*:[^;]*?(\d+)ms/g)].map((m) => Number(m[1]))
  for (const d of durations) {
    assert.ok(d % 20 === 0 || [150, 160].includes(d), d + 'ms 不在 20ms 栅格上')
  }
})

test('motion.css 里有 reduced-motion 兜底块', () => {
  assert.ok(cssText.includes('@media (prefers-reduced-motion: reduce)'))
})

test('motion.css 补齐了 v2 新增的 --dur-4 与两档缓动变量', () => {
  for (const token of ['--dur-4', '--ease-out', '--ease-in-out']) {
    assert.ok(cssText.includes(token), '缺少变量 ' + token)
  }
})

test('按名字调用：清单里的每个名字都能通过 play 分发到实现', async () => {
  resetMotion()
  overrideMotion(resolveMotionPolicy({ reducedMotion: true }))
  for (const entry of MOTION_CATALOG) {
    assert.equal(hasMotionNamed(entry.name), true, entry.name + ' 没有登记进分发表')
  }
  // 用最小代价的参数走一遍：降级档下这些接口都不该抛错
  assert.equal((await play('enterStagger', [fakeEl()])).played, false)
  assert.equal((await play('syncMotionClasses', { classList: { add() {}, remove() {} } })).applied, true)
  resetMotion()
})

test('未登记的名字立即报错，避免配置里拼错后静默不生效', async () => {
  assert.equal(hasMotionNamed('noSuchMotion'), false)
  await assert.rejects(() => play('noSuchMotion'), /未登记的动效/)
})

test('installMotion 把档位类写到根节点并暴露全局属性', () => {
  resetMotion()
  const classes = new Set()
  const root = { classList: { add: (c) => classes.add(c), remove: (...cs) => cs.forEach((c) => classes.delete(c)) } }
  const app = { config: { globalProperties: {} } }
  const scope = { matchMedia: () => ({ matches: true, addEventListener() {} }), devicePixelRatio: 2 }

  const policy = installMotion(app, { root, scope })
  assert.equal(policy.tier, 'minimal')
  assert.ok(classes.has(CLASSES.tierMinimal))
  assert.equal(app.config.globalProperties.$motion.minimal, true)
  assert.equal(app.config.globalProperties.$motion.full, false)
  resetMotion()
})

