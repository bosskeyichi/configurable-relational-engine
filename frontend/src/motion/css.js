// CSS 层的程序化开关。
//
// 一次性入场类与降级档位不该由页面各自判断：各处自行写类名就会出现
// 「图表停了、列表还在动」的半降级。这里只做一件事——按策略给根节点加类名，
// 具体动画交给 motion.css 的 @keyframes，页面拿到的仍是「按名字调用」的接口。

import { getPolicy } from './runtime.js'

/** 类名常量。改名字就要同步改 motion.css，两处是同一份契约。 */
export const CLASSES = Object.freeze({
  root: 'motion-root',
  tierFull: 'motion-full',
  tierLow: 'motion-low',
  tierMinimal: 'motion-minimal',
  fade: 'motion-fade',
  enterUp: 'motion-enter-up',
  exitUp: 'motion-exit-up',
})

/**
 * 真正在 motion.css 里带样式的类名（根节点标记类与档位类不算，它们只做选择器前缀）。
 * 单独导出一份是为了让静态校验能区分「有样式的类」与「只是标记的类」。
 */
export const STYLED_CLASSES = Object.freeze([
  CLASSES.fade, CLASSES.enterUp, CLASSES.exitUp,
])

/**
 * 名字：syncMotionClasses
 * 时序：无（同步写类名，零时长）。
 * 适用：应用初始化、策略变化时同步根节点档位。
 * 不适用：每次渲染都调用——策略只在启动与系统偏好变化时变。
 * 降级：类名本身就是降级载体，minimal 档下 motion.css 会把持续动画停掉。
 *
 * @param {HTMLElement} root 通常是 document.documentElement
 * @param {string} [tier]
 */
export function syncMotionClasses(root, tier) {
  if (!root?.classList) return { applied: false }
  const current = tier ?? getPolicy().tier
  root.classList.add(CLASSES.root)
  root.classList.remove(CLASSES.tierFull, CLASSES.tierLow, CLASSES.tierMinimal)
  root.classList.add(current === 'minimal' ? CLASSES.tierMinimal : current === 'low' ? CLASSES.tierLow : CLASSES.tierFull)
  return { applied: true, tier: current }
}

/**
 * 名字：toggleClassOnce
 * 时序：由 CSS 决定（进入类默认 200ms），本函数只负责加类与在结束时移除。
 * 适用：空态首次引导、一次性高亮——需要 CSS 参与但又不想写 inline style 的场合。
 * 不适用：需要中途改向的交互（用 CSS transition 直接挂类）。
 * 降级：minimal 档不加类，元素直接以终态呈现。
 *
 * @param {HTMLElement} el
 * @param {string} className
 * @param {{ timeout?: number }} options
 */
export function toggleClassOnce(el, className, options = {}) {
  if (!el?.classList) return { applied: false }
  if (getPolicy().tier === 'minimal') {
    el.classList.remove(className)
    return { applied: false }
  }
  el.classList.add(className)
  const timeout = options.timeout ?? 600
  setTimeout(() => el.classList.remove(className), timeout)
  return { applied: true }
}

/**
 * 名字：hasMotion
 * 用途：页面在挂载前判断「要不要渲染带动效的版本」。
 * 例如骨架屏在 minimal 档下应换成静态占位，而不是保留一个不动的动画元素。
 */
export function hasMotion() {
  const policy = getPolicy()
  return { full: policy.tier === 'full', low: policy.tier === 'low', minimal: policy.tier === 'minimal' }
}
