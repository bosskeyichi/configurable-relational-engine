// 编排原语：把规范 §5.2/§5.3 的时序规则写成纯函数。
//
// 为什么单独成文件而不是塞进 GSAP 封装里：这些规则必须在没有浏览器、
// 没有 GSAP 的环境里也能断言。渲染层的 bug 肉眼可见，时序预算的越界不是——
// 一个 90ms 的 stagger 看起来完全正常，只有对照规则表才能发现它违规。

import { DURATION, EXIT_RATIO, DURATION_GRID, STAGGER, ANIMATABLE_PROPERTIES, FORBIDDEN_PROPERTIES } from './tokens.js'

/**
 * 退场时长：入场 × 0.75，向上取整到 20ms 栅格。
 * 退出快于入场是硬规则——用户已经决定离开，界面不该让他等。
 * @param {number} enterMs 入场时长
 * @returns {number}
 */
export function exitDuration(enterMs) {
  const raw = enterMs * EXIT_RATIO
  return Math.ceil(raw / DURATION_GRID) * DURATION_GRID
}

/**
 * 父先子后：内容延迟 = 容器入场时长 × 0.5。
 * 低于 0.5 会看成「一起动」，高于 0.5 用户会察觉到等待。
 * @param {number} containerMs
 * @returns {number}
 */
export function childDelay(containerMs) {
  return Math.round(containerMs * 0.5)
}

/**
 * 规划 stagger 链。
 *
 * 时序：第 i 项延迟 = i × step，每项持续 duration，总窗口 = (n-1) × step + duration。
 * 适用：列表首次加载、结果集替换、≤8 项的同层内容入场。
 * 不适用：高频交互（翻页、筛选、hover）、键盘触发、表格常规刷新——那里一条链都不该有。
 *
 * 越界不抛错，而是压回合法区间：调用方通常在一次交互里无法回头改数据量，
 * 抛错会把界面留在半途。压缩策略见下。
 *
 * @param {{ count: number, step?: number, duration?: number, maxItems?: number }} spec
 * @returns {{ delays: number[], step: number, duration: number, window: number, truncated: boolean }}
 */
export function planStagger({ count, step = 40, duration = DURATION[2], maxItems = STAGGER.maxItems } = {}) {
  const n = Math.max(0, Math.floor(count ?? 0))
  // 步长压到 30–80ms：0 会让整组同时闪现，>80 会读成队列而不是一波
  const safeStep = Math.min(STAGGER.maxStep, Math.max(STAGGER.minStep, Math.round(step)))
  const items = Math.min(n, maxItems)

  // 总窗口硬顶 640ms：超了就把步长按比例压缩，而不是砍项数——
  // 砍项会让后几项突然同帧出现，视觉上比整体稍快更突兀
  const overflow = (items - 1) * safeStep + duration
  const effectiveStep = overflow > STAGGER.maxWindow && items > 1
    ? Math.max(STAGGER.minStep, Math.floor((STAGGER.maxWindow - duration) / (items - 1)))
    : safeStep

  const delays = Array.from({ length: items }, (_, i) => i * effectiveStep)
  // 超出 maxItems 的项跟随最后一项，不等 20 × 步长
  const lastDelay = items > 0 ? delays[items - 1] : 0
  while (delays.length < n) delays.push(lastDelay)

  return {
    delays,
    step: effectiveStep,
    duration,
    window: (items > 0 ? (items - 1) * effectiveStep : 0) + duration,
    truncated: n > maxItems,
  }
}

/**
 * 编排链的规模校验：同链 ≤4 元素（含容器）、≤8 项 stagger。
 * 返回问题清单而不是布尔值，评审要能直接引用具体越界项。
 * @param {{ nodes?: number, items?: number }} chain
 * @returns {string[]}
 */
export function auditChain({ nodes = 0, items = 0 } = {}) {
  const issues = []
  if (nodes > STAGGER.maxChainNodes) issues.push(`链上元素 ${nodes} 个，超过上限 ${STAGGER.maxChainNodes}`)
  if (items > STAGGER.maxItems) issues.push(`stagger 项数 ${items}，超过上限 ${STAGGER.maxItems}`)
  return issues
}

/**
 * 校验将被动画的属性集合。
 *
 * 只允许 transform/opacity/clip-path/filter：其余属性会触发布局或绘制，
 * 一帧内改写它们就是掉帧的来源（规范 §5.7 动画属性白名单）。
 * width/height/top/left 这类布局属性单独给出更明确的报错文案。
 *
 * @param {string[]} props
 * @returns {{ ok: boolean, illegal: string[] }}
 */
export function auditProperties(props = []) {
  const illegal = []
  for (const p of props) {
    const key = String(p)
    if (FORBIDDEN_PROPERTIES.includes(key)) { illegal.push(key); continue }
    if (!ANIMATABLE_PROPERTIES.includes(key)) illegal.push(key)
  }
  return { ok: illegal.length === 0, illegal }
}

/**
 * 按策略裁剪一次编排。
 *
 * 降级不是「把时长乘个系数」这么简单：reduced-motion 下必须连延迟一起清零，
 * 否则各项仍按顺序出现，用户看到的是「内容在闪现」，比直接出现更难受（规范 §5.6）。
 *
 * @param {{ duration: number, delay?: number }} spec
 * @param {{ durationScale: number, allowStagger: boolean, allowTransform: boolean }} policy
 * @returns {{ duration: number, delay: number, instant: boolean }}
 */
export function applyPolicy(spec, policy) {
  const instant = !policy || policy.durationScale === 0
  if (instant) return { duration: 0, delay: 0, instant: true }
  const duration = Math.round((spec.duration ?? 0) * policy.durationScale)
  const delay = policy.allowStagger ? (spec.delay ?? 0) : 0
  return { duration, delay, instant: false }
}

/**
 * 把位移归零：降级档只保留透明度，去掉一切位移与缩放。
 * 位移是前庭不适的主要来源，透明度不会。
 * @param {{ y?: number, x?: number, scale?: number }} from
 * @param {{ allowTransform: boolean }} policy
 */
export function motionVector(from = {}, policy) {
  const allow = policy?.allowTransform !== false
  return {
    x: allow ? (from.x ?? 0) : 0,
    y: allow ? (from.y ?? 0) : 0,
    scale: allow ? (from.scale ?? 1) : 1,
  }
}

/** 页面转场的时序预算：旧页出 → 新页入，mode="out-in"（规范 §5.4）。 */
export const PAGE_TRANSITION_TIMING = Object.freeze({ leave: 150, enter: DURATION[2] })
