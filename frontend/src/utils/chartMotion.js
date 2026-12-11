// 图表动效的档位决策。
//
// 为什么单独成模块：ECharts 自带入场动画且不看 prefers-reduced-motion，若不拦一道，
// reduced-motion 用户会看到「页面其余部分都停了、只有图表在动」。判定逻辑放在这里
// 而不是组件内，是为了让降级分支能被单测直接覆盖——降级分支在正常设备上永远看不到，
// 恰恰是最容易写错的部分。
//
// 约束：只做「要不要动画」与「动画多长」两个判断，不碰 option 的其他字段。

// 相对路径而非 @/motion：本模块要能被 node --test 直接 import，别名在单测里不解析
import { getPolicy } from '../motion/runtime.js'

/** 是否允许图表动画：只有 full 档允许。 */
export function chartAnimationEnabled(policy = getPolicy()) {
  return !!policy?.allowContinuous
}

/**
 * 按档位合并 option。
 * minimal/low 档写入 animation: false —— ECharts 会把 animationDuration 等派生项
 * 一并压掉，因此页面自己写的 animationDuration 不需要逐处清理。
 * @param {object} option 页面传入的 ECharts option
 * @param {object} [policy] 策略快照，缺省读运行时单例
 */
export function withChartAnimation(option, policy = getPolicy()) {
  if (!option) return option
  if (chartAnimationEnabled(policy)) return option
  return { ...option, animation: false }
}

/**
 * 图表动画时长：full 档按 durationScale 缩放，其余档返回 0。
 * 返回 0 与 animation:false 是同一件事的两种表达，保留数值形态是因为
 * 部分图表（如带 axisPointer 的折线）仍会读这个字段。
 * @param {number} ms 设计稿时长
 * @param {object} [policy]
 */
export function chartDuration(ms, policy = getPolicy()) {
  if (!chartAnimationEnabled(policy)) return 0
  const scale = Number(policy?.durationScale)
  const base = Number(ms) || 0
  return Math.round(base * (Number.isFinite(scale) && scale > 0 ? scale : 1))
}
