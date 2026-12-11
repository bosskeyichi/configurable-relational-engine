// 动效标尺：与 src/styles/index.css 的 --dur-* / --ease* 一一对应。
// 单独抽成 JS 常量是因为 GSAP 与 WAAPI 读不到 CSS 变量（WAAPI 只接受数字毫秒），
// 两边各自硬编码就会出现「CSS 200ms、JS 180ms」的分叉，评审一眼就能看出来。
// 任何新增时长都必须先进这里，再同步 index.css。

/** 时长四档（毫秒）。4 档是全站唯一的叙事预算，每屏最多出现一次。 */
export const DURATION = Object.freeze({ 1: 120, 2: 200, 3: 320, 4: 480 })

/** 缓动三曲线。语义收窄见规范 §5.2：out 为默认，inOut 只给同层位移，emphasis 每屏 ≤1 处。 */
export const EASING = Object.freeze({
  out: 'cubic-bezier(0.22, 1, 0.36, 1)',
  inOut: 'cubic-bezier(0.65, 0, 0.35, 1)',
  emphasis: 'cubic-bezier(0.2, 0, 0, 1)',
})

/** GSAP 的 ease 字符串版本，与 EASING 同值；写成独立常量避免每次调用重新拼 CustomEase。 */
export const GSAP_EASE = Object.freeze({
  out: 'cubic-bezier(0.22, 1, 0.36, 1)',
  inOut: 'cubic-bezier(0.65, 0, 0.35, 1)',
  emphasis: 'cubic-bezier(0.2, 0, 0, 1)',
})

/** 编排预算：步长 30–80ms、同链 ≤8 项、总窗口 ≤640ms（规范 §5.3）。 */
export const STAGGER = Object.freeze({ minStep: 30, maxStep: 80, maxItems: 8, maxWindow: 640, maxChainNodes: 4 })

/** 退场时长 = 入场 × 0.75，向上取整到 20ms 栅格（规范 §5.2）。退出快于入场是硬规则。 */
export const EXIT_RATIO = 0.75
export const DURATION_GRID = 20

/** 页面转场是全站唯一 fade：旧页出 150ms、新页入 200ms（规范 §5.4 的显式例外，不套 20ms 栅格）。 */
export const PAGE_TRANSITION = Object.freeze({ leave: 150, enter: 200 })

/**
 * 动画属性白名单：只允许这几类，避免触发重排。
 * clip-path 与 filter 是受控例外——filter 仅限 blur ≤8px 且不得高频修改（规范 §5.7）。
 */
export const ANIMATABLE_PROPERTIES = Object.freeze([
  'transform',
  'opacity',
  'clipPath',
  'clip-path',
  'filter',
  'x',
  'y',
  'scale',
  'rotation',
])

/** 明确禁用的布局属性。留成常量是为了报错信息能说清「为什么不行」，而不是只抛一句 illegal property。 */
export const FORBIDDEN_PROPERTIES = Object.freeze([
  'width',
  'height',
  'top',
  'left',
  'right',
  'bottom',
  'margin',
  'marginTop',
  'marginLeft',
  'padding',
  'fontSize',
])
