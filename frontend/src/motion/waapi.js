// Web Animations API 层：单元素的程序化过渡。
//
// 为什么用它而不是 GSAP：只有一两个元素、没有时序关系时，WAAPI 直接跑在合成器上，
// 不需要时间线对象，也不会和 React/Vue 的渲染循环抢帧。GSAP 留给多元素编排。
// WAAPI 的时长单位是毫秒，正好与 tokens.js 对齐，不用做秒/毫秒换算。

import { DURATION, EASING } from './tokens.js'
import { exitDuration, applyPolicy, motionVector } from './timeline.js'
import { getPolicy } from './runtime.js'

function toArray(target) {
  if (!target) return []
  if (Array.isArray(target)) return target.filter(Boolean)
  if (typeof target.animate !== 'function' && typeof target.length === 'number') return Array.from(target).filter(Boolean)
  return [target]
}

function supports(scope) {
  return typeof scope?.animate === 'function'
}

/**
 * 名字：fadeIn
 * 时序：单程 200ms ease-out；有位移时 8px。
 * 适用：浮层出现、内容替换后的落位、单块内容首次渲染。
 * 不适用：列表（用 enterStagger）、页面转场（用 pageTransition）。
 * 降级：minimal 档直接置终态，不产生动画对象。
 *
 * @param {Element|Element[]} target
 * @param {{ duration?: number, y?: number, delay?: number }} options
 * @returns {Promise<{ played: boolean, policy: string }>}
 */
export async function fadeIn(target, options = {}) {
  const policy = getPolicy()
  const nodes = toArray(target)
  if (!nodes.length) return { played: false, policy: policy.tier }
  const vec = motionVector({ y: options.y ?? 0 }, policy)
  const timing = applyPolicy({ duration: options.duration ?? DURATION[2], delay: options.delay ?? 0 }, policy)

  const animations = []
  for (const el of nodes) {
    if (!supports(el)) { el.style.opacity = '1'; continue }
    if (timing.instant) { el.style.opacity = '1'; el.style.transform = 'none'; continue }
    animations.push(el.animate(
      [{ opacity: 0, transform: vec.y ? `translateY(${vec.y}px)` : 'none' }, { opacity: 1, transform: 'none' }],
      { duration: timing.duration, delay: timing.delay, easing: EASING.out, fill: 'both' },
    ))
  }
  await Promise.all(animations.map((a) => a.finished.catch(() => {})))
  return { played: animations.length > 0, policy: policy.tier }
}

/**
 * 名字：fadeOut
 * 时序：入场 × 0.75 并向上取整到 20ms 栅格（200ms 入场 → 160ms 退场）。
 * 适用：浮层关闭、内容移除前的一次性淡出。
 * 不适用：高频开关（通知条、toggle）——那里用 CSS transition 以便中途改向。
 * 说明：退场期间置 pointer-events:none，元素视觉在场但逻辑已离场（规范 §5.3）。
 *
 * @param {Element|Element[]} target
 * @param {{ duration?: number, y?: number }} options
 */
export async function fadeOut(target, options = {}) {
  const policy = getPolicy()
  const nodes = toArray(target)
  if (!nodes.length) return { played: false, policy: policy.tier }
  const enter = options.duration ?? DURATION[2]
  const vec = motionVector({ y: options.y ?? 0 }, policy)
  const timing = applyPolicy({ duration: exitDuration(enter) }, policy)

  const animations = []
  for (const el of nodes) {
    if (el.style) el.style.pointerEvents = 'none'
    if (!supports(el) || timing.instant) { if (el.style) el.style.opacity = '0'; continue }
    animations.push(el.animate(
      [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: vec.y ? `translateY(${vec.y}px)` : 'none' }],
      { duration: timing.duration, easing: EASING.out, fill: 'both' },
    ))
  }
  await Promise.all(animations.map((a) => a.finished.catch(() => {})))
  return { played: animations.length > 0, policy: policy.tier }
}

/**
 * 名字：slidePanel
 * 时序：入 320ms ease-out 位移，出 240ms（320 × 0.75）；只用 transform。
 * 适用：抽屉、侧栏、从边缘进入的面板。
 * 不适用：居中弹窗（用 scale + fade，位移方向不明确）、高频折叠。
 * 降级：minimal 档瞬间切换位置，无过渡。
 *
 * @param {Element} target
 * @param {{ axis?: 'x'|'y', from?: number, duration?: number }} options
 */
export async function slidePanel(target, options = {}) {
  const [el] = toArray(target)
  if (!el) return { played: false }
  const policy = getPolicy()
  const { axis = 'x', from = -100, duration = DURATION[3] } = options
  const timing = applyPolicy({ duration }, policy)
  const prop = axis === 'x' ? 'translateX' : 'translateY'
  if (!supports(el) || timing.instant) {
    el.style.transform = 'none'
    return { played: false, policy: policy.tier }
  }
  // 低性能设备不做位移：位移每帧都要重新合成，掉帧感比「面板淡入」更明显。
  // 这里退化成纯透明度，而不是留一段从 0 到 0 的空动画。
  const frames = policy.allowTransform
    ? [{ transform: `${prop}(${from}%)` }, { transform: 'none' }]
    : [{ opacity: 0 }, { opacity: 1 }]
  const animation = el.animate(frames, { duration: timing.duration, easing: EASING.out, fill: 'both' })
  await animation.finished.catch(() => {})
  return { played: true, policy: policy.tier }
}

/**
 * 名字：highlightRow
 * 时序：进入 0ms（立即变色），退出 200ms 淡回；一次性，不循环。
 * 适用：列表新增行、数据更新定位——告诉用户「这一行变了」。
 * 不适用：持续高亮（那是选中态，用静态样式）、批量刷新（会同时闪一片）。
 * 降级：minimal 档只保留静态色差，不留动画（规范 §5.6 状态表达要求）。
 *
 * @param {Element} row
 * @param {{ color?: string, duration?: number }} options
 */
export async function highlightRow(row, options = {}) {
  const [el] = toArray(row)
  if (!el) return { played: false }
  const policy = getPolicy()
  const { color = 'color-mix(in srgb, var(--accent) 12%, transparent)', duration = DURATION[2] } = options
  if (policy.tier === 'minimal') return { played: false, policy: policy.tier, staticFallback: true }
  if (!supports(el)) { el.classList?.add('is-new-row'); return { played: false, policy: policy.tier } }
  const animation = el.animate(
    [{ backgroundColor: color }, { backgroundColor: 'transparent' }],
    { duration: applyPolicy({ duration }, policy).duration, easing: EASING.out, fill: 'none' },
  )
  await animation.finished.catch(() => {})
  return { played: true, policy: policy.tier }
}

/**
 * 名字：pageTransition
 * 时序：旧页出 150ms → 新页入 200ms（mode="out-in"）；全站唯一转场，无位移无缩放。
 * 适用：router-view 换页。
 * 不适用：同页内容切换（用 morphPanel）、共享元素过渡（那是 --dur-4 级编排）。
 * 降级：minimal 档直接切换，不做交叉淡入。
 *
 * @param {{ leaving?: Element, entering?: Element }} pair
 */
export async function pageTransition({ leaving, entering } = {}) {
  const policy = getPolicy()
  const timing = applyPolicy({ duration: DURATION[2] }, policy)
  if (policy.tier === 'minimal') {
    const out = toArray(leaving)
    const into = toArray(entering)
    for (const el of out) if (el.style) el.style.opacity = '0'
    for (const el of into) if (el.style) el.style.opacity = '1'
    return { played: false, policy: policy.tier }
  }
  const outNodes = toArray(leaving).filter((el) => supports(el))
  const inNodes = toArray(entering).filter((el) => supports(el))

  await Promise.all(outNodes.map((el) => el.animate(
    [{ opacity: 1 }, { opacity: 0 }],
    { duration: Math.round(timing.duration * 0.75), easing: EASING.emphasis, fill: 'both' },
  ).finished.catch(() => {})))

  await Promise.all(inNodes.map((el) => el.animate(
    [{ opacity: 0 }, { opacity: 1 }],
    { duration: timing.duration, easing: EASING.emphasis, fill: 'both' },
  ).finished.catch(() => {})))
  return { played: true, policy: policy.tier }
}

/**
 * 名字：countUp
 * 时序：数值从 0 到目标，默认 640ms，强调曲线；每帧只改文本，不改布局属性。
 * 适用：KPI 首次呈现、统计卡片的数字落位。
 * 不适用：实时刷新的数值（每次跳都跑一遍会让数字永远在动）、表格里的单元格。
 * 降级：reduced-motion 与 low 档直接写终值——数字滚动是典型的「用动效掩盖延迟」。
 *
 * @param {HTMLElement} el
 * @param {number} value 目标值
 * @param {{ duration?: number, decimals?: number, suffix?: string }} options
 * @returns {Promise<number>} 最终写入的值
 */
export async function countUp(el, value, options = {}) {
  const policy = getPolicy()
  const { duration = 640, decimals = 0, suffix = '' } = options
  const target = Number(value) || 0
  const format = (n) => n.toFixed(decimals) + suffix
  if (!el) return target
  if (policy.tier !== 'full' || typeof requestAnimationFrame !== 'function') {
    el.textContent = format(target)
    return target
  }
  const start = performance.now()
  return new Promise((resolve) => {
    const step = (now) => {
      const t = Math.min(1, (now - start) / duration)
      // 数字用 ease-out：前段快、后段慢，读数在末尾稳定下来才好读
      el.textContent = format(target * (1 - Math.pow(1 - t, 3)))
      if (t < 1) requestAnimationFrame(step)
      else { el.textContent = format(target); resolve(target) }
    }
    requestAnimationFrame(step)
  })
}
