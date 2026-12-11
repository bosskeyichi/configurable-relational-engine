// 动效层对外门面。页面只从这里 import，不直接碰 gsap / motion-v / WAAPI。
//
// 这样做的原因：三套运行时各有自己的时长与缓动表达方式（GSAP 用 ease 字符串、
// WAAPI 用毫秒 + cubic-bezier、motion-v 用 transition 对象），页面若各自调用，
// 一次设计调整就要改十几处，且必然漏改。门面把它们收敛成同一组具名接口。
//
// 四条技术分工（规范 §5，也是契约要求）：
//   GSAP     —— 组合编排与滚动触发（主）：多元素、有时序关系、需要 ScrollTrigger
//   WAAPI    —— 程序化过渡：单元素、无时序关系，直接跑在合成器上
//   motion-v —— 声明式进出场：写在模板里的挂载/卸载
//   CSS      —— 无 JS 依赖的持续态：骨架屏、呼吸点，页面空闲时也在跑
//
// 接入方式（应用入口一行）：
//   import { installMotion } from '@/motion'
//   installMotion(app)
// 体积：GSAP 与 motion-v 都在首次调用时动态 import，不进主包；
//      页面不用动效就一分钱不付。

export { initMotion, getPolicy, getEnvironment, overrideMotion, onPolicyChange, resetMotion } from './runtime.js'
export { DURATION, EASING, STAGGER, ANIMATABLE_PROPERTIES, FORBIDDEN_PROPERTIES, PAGE_TRANSITION } from './tokens.js'
export { exitDuration, childDelay, planStagger, auditChain, auditProperties, applyPolicy, motionVector, PAGE_TRANSITION_TIMING } from './timeline.js'
export { easeOut, easeInOut, easeEmphasis, cubicBezierEasing } from './easing.js'

export { enterStagger, morphPanel, orbitDrift, revealOnScroll, listShift, heroAssemble, stopAll, loadGsap, loadScrollTrigger } from './gsap.js'
export { fadeIn, fadeOut, slidePanel, highlightRow, pageTransition, countUp } from './waapi.js'
export { syncMotionClasses, toggleClassOnce, hasMotion, CLASSES } from './css.js'
export { MOTION_PRESETS, MOTION_V_PRESET_NAMES, resolvePreset, loadMotionV } from './motion-v.js'

import { initMotion, getPolicy, onPolicyChange } from './runtime.js'
import { syncMotionClasses } from './css.js'
import * as gsapLayer from './gsap.js'
import * as waapiLayer from './waapi.js'
import * as cssLayer from './css.js'
import { resolvePreset } from './motion-v.js'

/**
 * 按名字调用的分发表。
 * 页面可以在配置里写 { effect: 'enterStagger' } 这种数据驱动的写法，
 * 也可以由场景切换脚本统一切换动效，而不必在模板里逐个 import。
 * 名字与 MOTION_CATALOG 一一对应，新增接口必须两边同时登记。
 */
const REGISTRY = Object.freeze({
  ...gsapLayer,
  ...waapiLayer,
  ...cssLayer,
  resolvePreset,
})

/**
 * 名字：play
 * 时序：取决于被调用的具名接口（本函数自身不引入任何时长）。
 * 适用：数据驱动地与配置/场景脚本协作时按字符串触发动效。
 * 不适用：能从代码直接调用的地方——直接 import 具名函数，类型与顺序更清楚。
 * 降级：完全由被调用接口的策略闸门决定，play 不做二次判断。
 *
 * @param {string} name MOTION_CATALOG 中的名字
 * @param {...any} args 透传给具名接口的参数
 * @returns {Promise<any>}
 */
export async function play(name, ...args) {
  const fn = REGISTRY[name]
  if (typeof fn !== 'function') throw new Error('[motion] 未登记的动效：' + name)
  return fn(...args)
}

/** 是否登记过某个动效名字。给配置校验用，避免拼错后静默不生效。 */
export function hasMotionNamed(name) {
  return typeof REGISTRY[name] === 'function'
}

/**
 * 名字：installMotion
 * 时序：同步完成，零时长；在 app.mount 之前调用。
 * 适用：应用入口一次性接入——读环境、定档位、把档位类写到根节点、跟随系统偏好变化。
 * 不适用：组件内部（用 composables/useMotion.js），也不必在每次路由切换时调用。
 * 降级：reduced-motion 与弱设备在 initMotion 里就已判定，这里只负责把结果落到 DOM。
 *
 * @param {any} app Vue 应用实例（可选，仅用于提供全局属性）
 * @param {{ scope?: any, root?: HTMLElement }} options
 */
export function installMotion(app, options = {}) {
  const scope = options.scope ?? globalThis
  const root = options.root ?? (typeof document !== 'undefined' ? document.documentElement : null)
  const policy = initMotion(scope)
  if (root) syncMotionClasses(root, policy.tier)
  if (app?.config?.globalProperties) {
    // 模板里可以写 v-if="\$motion.full" 决定要不要渲染带动效的版本
    app.config.globalProperties.$motion = {
      tier: policy.tier,
      full: policy.tier === 'full',
      low: policy.tier === 'low',
      minimal: policy.tier === 'minimal',
    }
  }
  return policy
}

/**
 * 具名接口总索引。不是导出函数，而是给页面与评审看的对照表：
 * 名字、引擎、时序、何时该用、何时不该用。
 * 新增动效必须同时在这里登记——否则门面就无法自我说明，评审也无从查起。
 */
export const MOTION_CATALOG = Object.freeze([
  {
    name: 'enterStagger', engine: 'gsap',
    timing: '逐项 40ms 步长 + 200ms 单程，总窗口 ≤640ms，最多 8 项',
    use: '结果集首次出现、卡片组、列表首次渲染（每屏 ≤1 处）',
    avoid: '翻页/筛选后的刷新、hover、键盘触发、表格常规更新（那里应当零动效）',
  },
  {
    name: 'morphPanel', engine: 'gsap',
    timing: '容器 480ms 强调曲线；内容 200ms 延迟 240ms（父先子后）',
    use: '同一容器在两种内容深度之间切换（详情展开、富状态替换）',
    avoid: '高频 tab 切换、表格行展开；也不用于需要动画高度的场景（改 clip-path）',
  },
  {
    name: 'orbitDrift', engine: 'gsap',
    timing: '24s linear 无限循环',
    use: '仅星图/大屏背景的既有装饰（空间感刚需）',
    avoid: '正文界面的一切装饰性循环；reduce 与低性能档必须停',
  },
  {
    name: 'revealOnScroll', engine: 'gsap',
    timing: '200ms fade + 4px 上移，触发阈值 0.2，只触发一次',
    use: '阅读型页面（推荐页）首屏之外的区块，每页 ≤2 处',
    avoid: '管理后台、大屏、图谱——滚动揭示在那里是噪音',
  },
  {
    name: 'listShift', engine: 'gsap',
    timing: '离场 200ms 淡出，兄弟项 200ms 同族换位',
    use: '单条删除/新增，需要让用户看清「哪一项走了」',
    avoid: '批量刷新、分页（整体替换应当是 enterStagger 或零动效）',
  },
  {
    name: 'heroAssemble', engine: 'gsap',
    timing: '单段 ≤480ms（--dur-4），整屏只允许出现一次',
    use: '登录页、大屏首次组装——低频、每会话一次',
    avoid: '任何会被反复进入的页面',
  },
  {
    name: 'fadeIn', engine: 'waapi',
    timing: '200ms ease-out，可带 8px 位移',
    use: '浮层出现、内容替换后的落位、单块内容首次渲染',
    avoid: '列表（用 enterStagger）、页面转场（用 pageTransition）',
  },
  {
    name: 'fadeOut', engine: 'waapi',
    timing: '入场 × 0.75 取整到 20ms 栅格（200ms → 160ms）',
    use: '浮层关闭、内容移除前的一次性淡出',
    avoid: '高频开关（通知条、toggle）——那里用 CSS transition 才能中途改向',
  },
  {
    name: 'slidePanel', engine: 'waapi',
    timing: '入 320ms / 出 240ms，只用 transform',
    use: '抽屉、侧栏、从边缘进入的面板',
    avoid: '居中弹窗（位移方向不明确，用 scale + fade）、高频折叠',
  },
  {
    name: 'highlightRow', engine: 'waapi',
    timing: '立即进入，200ms 淡回，一次性',
    use: '列表新增行、数据更新定位',
    avoid: '持续高亮（那是选中态，用静态样式）、批量刷新（会同时闪一片）',
  },
  {
    name: 'pageTransition', engine: 'waapi',
    timing: '旧页出 150ms → 新页入 200ms，无位移无缩放',
    use: 'router-view 换页（全站唯一转场）',
    avoid: '同页内容切换（用 morphPanel）',
  },
  {
    name: 'countUp', engine: 'waapi',
    timing: '640ms 三次缓出，每帧只改文本',
    use: 'KPI 首次呈现、统计卡片数字落位',
    avoid: '实时刷新的数值、表格单元格（会让数字永远在动）',
  },
  {
    name: 'resolvePreset', engine: 'motion-v',
    timing: '按预设：viewSwap 200ms / listItem 200ms / panelReveal 320ms / toast 200ms',
    use: '<Motion> 的 props 展开：组件挂载与卸载的进出场',
    avoid: '需要多元素时序关系的场景（那是 GSAP 编排的职责）',
  },
  {
    name: 'syncMotionClasses', engine: 'css',
    timing: '无（同步写类名），持续态由 motion.css 的 @keyframes 承担',
    use: '应用初始化与策略变化时同步根节点档位',
    avoid: '每次渲染都调用——策略只在启动与系统偏好变化时变',
  },
  {
    name: 'toggleClassOnce', engine: 'css',
    timing: '进入类由 CSS 决定（默认 200ms），结束自动移除',
    use: '空态首次引导、一次性高亮',
    avoid: '需要中途改向的交互（直接挂类用 CSS transition）',
  },
])
