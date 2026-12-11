// motion-v 层：声明式进出场。
//
// 用它的理由：组件挂载/卸载的进出场写在模板里最直观，而 GSAP 时间线和 WAAPI 手写
// 都要在生命周期钩子里补一堆对齐代码。motion-v 把「进入/退出/布局」交给组件声明，
// 卸载时的退场也不用自己管理。
//
// 边界：这里只提供预设与解析函数，不替页面决定用哪个预设——预设本身是设计决策，
// 集中在一处才能保证同类场景（列表项、面板、模块）全站一致。
//
// 注意：motion-v 是 Vue 组件库，本模块顶层不 import 它，只在 loadMotionV 里动态加载。
// 这样 node 单测可以只测 resolvePreset，不需要 Vue 运行时。

import { DURATION } from './tokens.js'
import { getPolicy } from './runtime.js'

/**
 * 具名预设。每个预设给出 motion-v 的 initial/animate/exit/transition 四件套，
 * 时长与缓动全部取自 tokens，不写裸数字。
 */
export const MOTION_PRESETS = Object.freeze({
  /** 同容器内两个视图互换：旧视图先走、新视图后到（crossfade，不位移）。 */
  viewSwap: {
    initial: { opacity: 0 },
    animate: { opacity: 1 },
    exit: { opacity: 0 },
    transition: { duration: DURATION[2] / 1000, ease: [0.2, 0, 0, 1] },
  },
  /** 列表项：轻微上移 + 淡入；步长交给父级的 staggerChildren。 */
  listItem: {
    initial: { opacity: 0, y: 6 },
    animate: { opacity: 1, y: 0 },
    exit: { opacity: 0, y: -4 },
    transition: { duration: DURATION[2] / 1000, ease: [0.22, 1, 0.36, 1] },
  },
  /** 面板揭示：从 0.97 放大，绝不从 0 开始（没有任何东西凭空出现）。 */
  panelReveal: {
    initial: { opacity: 0, scale: 0.97 },
    animate: { opacity: 1, scale: 1 },
    exit: { opacity: 0, scale: 0.98 },
    transition: { duration: DURATION[3] / 1000, ease: [0.22, 1, 0.36, 1] },
  },
  /** 通知条：从上方 8px 滑入，退出更快（入场 × 0.75）。 */
  toast: {
    initial: { opacity: 0, y: -8 },
    animate: { opacity: 1, y: 0 },
    exit: { opacity: 0, y: -8 },
    transition: { duration: DURATION[2] / 1000, ease: [0.22, 1, 0.36, 1] },
  },
})

/**
 * 名字：resolvePreset
 * 时序：按预设自身时长；降级时把位移/缩放归零，只留透明度。
 * 适用：<Motion> 组件的 props 展开，或在 script 里算好再绑定。
 * 不适用：需要多元素时序关系的场景——那是 GSAP 编排的职责。
 * 降级：minimal 档返回全 0 时长与纯透明度变体；low 档保留时长但去掉 reset 以外的位移。
 *
 * @param {keyof typeof MOTION_PRESETS} name
 * @param {{ policy?: { tier: string, allowTransform: boolean, durationScale: number } }} options
 */
export function resolvePreset(name, options = {}) {
  const preset = MOTION_PRESETS[name]
  if (!preset) throw new Error('[motion] 未登记的预设：' + name)
  const policy = options.policy ?? getPolicy()

  if (policy.tier === 'minimal') {
    return {
      initial: { opacity: 0 },
      animate: { opacity: 1 },
      exit: { opacity: 0 },
      transition: { duration: 0 },
    }
  }
  if (!policy.allowTransform) {
    const strip = (state) => {
      const { y, x, scale, ...rest } = state
      return { ...rest, ...(scale !== undefined ? { scale: 1 } : {}) }
    }
    return {
      initial: strip(preset.initial),
      animate: strip(preset.animate),
      exit: strip(preset.exit),
      transition: { ...preset.transition, duration: preset.transition.duration * policy.durationScale },
    }
  }
  return {
    ...preset,
    transition: { ...preset.transition, duration: preset.transition.duration * (policy.durationScale || 1) },
  }
}

/** 预设清单，给页面与评审当索引（与 MOTION_CATALOG 互补：这里只有声明式那一档）。 */
export const MOTION_V_PRESET_NAMES = Object.freeze(Object.keys(MOTION_PRESETS))

/**
 * 动态加载 motion-v。加载失败返回 null，页面应退回到 CSS 类版本（.motion-fade）。
 * 首屏不引入它：只有真正用到声明式进出场的路由才会付这份体积。
 */
export async function loadMotionV() {
  try {
    const mod = await import('motion-v')
    return mod
  } catch {
    return null
  }
}
