// 三次贝塞尔采样器。
//
// 为什么自己实现：缓动值要能在 node 单测里断言，浏览器不提供反查 API；
// 而 GSAP 与 WAAPI 各自持有一份曲线实现，页面侧拿不到中间值。
// 这里只做一件事——给定 t ∈ [0,1] 求曲线上的值，牛顿迭代 + 二分兜底。

/**
 * @param {number} x1 @param {number} y1 @param {number} x2 @param {number} y2
 * @returns {(t: number) => number}
 */
export function cubicBezierEasing(x1, y1, x2, y2) {
  const A = (a1, a2) => 1 - 3 * a2 + 3 * a1
  const B = (a1, a2) => 3 * a2 - 6 * a1
  const C = (a1) => 3 * a1
  const calc = (t, a1, a2) => ((A(a1, a2) * t + B(a1, a2)) * t + C(a1)) * t
  const slope = (t, a1, a2) => 3 * A(a1, a2) * t * t + 2 * B(a1, a2) * t + C(a1)

  return function ease(t) {
    if (t <= 0) return 0
    if (t >= 1) return 1
    let x = t
    for (let i = 0; i < 8; i++) {
      const dx = calc(x, x1, x2) - t
      if (Math.abs(dx) < 1e-5) break
      const d = slope(x, x1, x2)
      if (Math.abs(d) < 1e-6) break
      x -= dx / d
    }
    // 牛顿法不收敛时退回二分：只要保证单调，视觉上就没错
    if (x < 0) x = 0
    if (x > 1) x = 1
    for (let i = 0; i < 12; i++) {
      const v = calc(x, x1, x2)
      if (Math.abs(v - t) < 1e-5) break
      x = v < t ? x + (1 - x) / 2 : x / 2
    }
    return calc(x, y1, y2)
  }
}

/** --ease-out：一切入场、hover、色彩过渡的默认曲线。 */
export const easeOut = cubicBezierEasing(0.22, 1, 0.36, 1)
/** --ease-in-out：同层位移（折叠展开、元素换位）。 */
export const easeInOut = cubicBezierEasing(0.65, 0, 0.35, 1)
/** --ease：语义收窄为强调曲线，每屏 ≤1 个编排主元素。 */
export const easeEmphasis = cubicBezierEasing(0.2, 0, 0, 1)
