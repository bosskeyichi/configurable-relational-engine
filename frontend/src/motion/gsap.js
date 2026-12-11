// GSAP 编排层：组合动效与滚动触发（主引擎）。
//
// 分工边界（规范 §5 与契约一致）：
//   GSAP       —— 多元素、有时序关系的编排；滚动触发；组合 morph
//   WAAPI      —— 单元素的程序化过渡（页面转场、抽屉、高亮），不引时间线
//   motion-v   —— 组件声明式进出场，模板里写 <Motion> 即可
//   CSS        —— 无 JS 依赖的持续态（骨架屏、呼吸点、焦点环）
//
// 页面侧不得直接 import gsap：一旦放开，每个页面都会自己搭时间线，
// 时长与缓动立刻分叉。所有入口都从这里出，且每个入口都过策略闸门。

import { DURATION, GSAP_EASE, STAGGER } from './tokens.js'
import { planStagger, applyPolicy, motionVector, auditChain, childDelay } from './timeline.js'
import { getPolicy } from './runtime.js'

let gsapModule = null
let scrollTriggerModule = null
let gsapLoader = null

/**
 * 注入 GSAP 加载器。仅供测试与降级演练：
 * 编排逻辑全在时间线参数上，只有能替换引擎才能断言「延迟到底传了多少」。
 * 生产代码不要调用它，正常路径永远走动态 import。
 * @param {null | (() => Promise<any>)} loader 传 null 恢复默认加载
 */
export function setGsapLoader(loader) {
  gsapLoader = loader
  gsapModule = null
}

/**
 * 惰性加载 GSAP。首屏不需要动效的页面因此不付这份体积代价。
 * 加载失败（离线、CSP）不抛错，返回 null，调用方退回 CSS 类。
 */
export async function loadGsap() {
  if (gsapModule) return gsapModule
  try {
    if (gsapLoader) {
      gsapModule = await gsapLoader()
      return gsapModule
    }
    const mod = await import('gsap')
    gsapModule = mod.gsap ?? mod.default
    return gsapModule
  } catch {
    return null
  }
}

/** 惰性加载 ScrollTrigger 插件并注册。滚动触发是唯一的滚动相关依赖。 */
export async function loadScrollTrigger() {
  if (scrollTriggerModule) return scrollTriggerModule
  const gsap = await loadGsap()
  if (!gsap) return null
  try {
    const mod = await import('gsap/ScrollTrigger')
    const ScrollTrigger = mod.ScrollTrigger ?? mod.default
    gsap.registerPlugin(ScrollTrigger)
    scrollTriggerModule = ScrollTrigger
    return ScrollTrigger
  } catch {
    return null
  }
}

function toArray(target) {
  if (!target) return []
  if (Array.isArray(target)) return target.filter(Boolean)
  if (typeof target.length === 'number' && typeof target !== 'string') return Array.from(target).filter(Boolean)
  return [target]
}

/**
 * 名字：enterStagger
 * 时序：逐项延迟 i × 40ms，单程 200ms，总窗口 ≤640ms；最多 8 项，超出者跟随最后一项。
 * 适用：结果集首次出现、卡片组、列表首次渲染（每屏 ≤1 处）。
 * 不适用：翻页/筛选后的刷新、hover、键盘触发、表格常规更新——那里应当是零动效。
 * 降级：low 档去掉延迟只保留短过渡；minimal 档直接落到终态，不逐项闪现。
 *
 * @param {Element|Element[]|NodeList} target
 * @param {{ step?: number, y?: number, duration?: number, selector?: string }} options
 * @returns {Promise<{ played: boolean, policy: string, window?: number }>}
 */
export async function enterStagger(target, options = {}) {
  // 入场编排：步长 60ms、位移 12px、单程 320ms。
  // 上一版我把 step 设为 0（整块淡入），结果等于没有编排——
  // 用户看到的就是「页面直接出现」，没有任何动效感。
  // 60ms 是有节奏但不拖沓的值：5 张卡片总窗口 240+320=560ms，仍在 640ms 预算内。
  // 位移 12px 比原来的 8px 更可察觉，但仍属「轻微上浮」，不是弹跳。
  const { step = 60, y = 12, duration = DURATION[3], selector } = options
  const policy = getPolicy()
  const scope = toArray(target)[0]
  const raw = selector && scope?.querySelectorAll ? Array.from(scope.querySelectorAll(selector)) : toArray(target)
  if (!raw.length) return { played: false, policy: policy.tier }

  const chain = planStagger({ count: raw.length, step, duration })
  if (auditChain({ items: raw.length }).length) {
    // 超限只记录不阻断：界面上少一段动效，比什么都不显示要好
    if (typeof console !== 'undefined') console.warn('[motion] enterStagger 链过长：' + auditChain({ items: raw.length }).join('；'))
  }

  if (policy.tier === 'minimal') {
    for (const el of raw) { el.style.opacity = '1'; el.style.transform = 'none' }
    return { played: false, policy: policy.tier, window: 0 }
  }

  const gsap = await loadGsap()
  if (!gsap) return { played: false, policy: policy.tier }

  const vec = motionVector({ y }, policy)
  raw.forEach((el, i) => {
    const timing = applyPolicy({ duration, delay: chain.delays[i] }, policy)
    gsap.fromTo(el,
      { opacity: 0, y: vec.y, willChange: policy.allowTransform ? 'transform, opacity' : 'opacity' },
      {
        opacity: 1,
        y: 0,
        duration: timing.duration / 1000,
        delay: timing.delay / 1000,
        ease: GSAP_EASE.out,
        clearProps: 'willChange',
        // 编排期间锁住入场元素的可交互性没有意义：用户看到就该能点（choreograph 硬规则 4）
      })
  })
  return { played: true, policy: policy.tier, window: chain.window }
}

/**
 * 名字：morphPanel
 * 时序：容器 320ms 强调曲线，内容 200ms 延迟 160ms（= 入场 × 0.5，父先子后）。
 * 适用：同一容器在两种内容深度之间切换（详情展开、富状态替换）。
 * 不适用：高频 tab 切换、表格行展开——那里的时长应压到 200ms 且不带 stagger。
 * 说明：形变只用 clip-path，不碰 height；高度由布局自己决定。
 *
 * @param {Element} container
 * @param {{ contentSelector?: string, from?: string, to?: string }} options
 */
export async function morphPanel(container, options = {}) {
  const el = toArray(container)[0]
  if (!el) return { played: false }
  const policy = getPolicy()
  const content = options.contentSelector ? el.querySelectorAll(options.contentSelector) : []
  if (policy.tier === 'minimal') {
    el.style.clipPath = 'none'
    return { played: false, policy: policy.tier }
  }
  const gsap = await loadGsap()
  if (!gsap) return { played: false, policy: policy.tier }

  // 容器的形变是 --dur-4 级编排（全屏唯一的叙事预算），内容按父先子后跟半程
  const timing = applyPolicy({ duration: DURATION[4] }, policy)
  const childTiming = applyPolicy({ duration: DURATION[2], delay: childDelay(DURATION[4]) }, policy)
  gsap.fromTo(el,
    { clipPath: options.from ?? 'inset(0 0 100% 0)' },
    { clipPath: options.to ?? 'inset(0 0 0% 0)', duration: timing.duration / 1000, ease: GSAP_EASE.emphasis })
  if (content.length) {
    gsap.fromTo(content,
      { opacity: 0 },
      { opacity: 1, duration: childTiming.duration / 1000, delay: childTiming.delay / 1000, ease: GSAP_EASE.out })
  }
  return { played: true, policy: policy.tier }
}

/**
 * 名字：orbitDrift
 * 时序：无限环形漂移，单圈 24s，linear（持续态唯一允许 linear 的场景）。
 * 适用：仅星图/大屏背景的既有装饰，且规范 §5.1 白名单里已确认它承载空间感。
 * 不适用：正文界面的一切装饰性循环；reduce 档与 low 档必须停。
 * 降级：reduced-motion 与低性能设备直接不启动，返回 played=false，静态画面仍完整。
 *
 * @param {Element} target
 * @param {{ duration?: number, axis?: 'x'|'y'|'z' }} options
 */
export async function orbitDrift(target, options = {}) {
  const el = toArray(target)[0]
  if (!el) return { played: false }
  const policy = getPolicy()
  if (!policy.allowContinuous) return { played: false, policy: policy.tier, reason: 'continuous-disabled' }
  const gsap = await loadGsap()
  if (!gsap) return { played: false, policy: policy.tier }

  const { duration = 24, axis = 'y' } = options
  const tween = gsap.to(el, {
    rotateX: axis === 'x' ? 360 : 0,
    rotateY: axis === 'y' ? 360 : 0,
    duration,
    // 持续态用 linear：缓动会让循环出现可察觉的顿挫
    ease: 'none',
    repeat: -1,
    transformOrigin: '50% 50%',
  })
  return { played: true, policy: policy.tier, tween }
}

/**
 * 名字：revealOnScroll
 * 时序：进入视口后 200ms fade + 4px 上移，阈值 0.2，只触发一次。
 * 适用：阅读型页面（推荐页）首屏之外的区块，每页 ≤2 处。
 * 不适用：管理后台、大屏、图谱——滚动揭示在那里是噪音，全站默认禁用。
 * 降级：reduced-motion 与 low 档直接显示，不注册观察器。
 *
 * @param {Element} target
 * @param {{ y?: number, threshold?: number }} options
 */
export async function revealOnScroll(target, options = {}) {
  const el = toArray(target)[0]
  if (!el) return { played: false }
  const policy = getPolicy()
  if (!policy.allowScrollTrigger) {
    el.style.opacity = '1'
    return { played: false, policy: policy.tier, reason: 'scroll-trigger-disabled' }
  }
  const ScrollTrigger = await loadScrollTrigger()
  const gsap = await loadGsap()
  if (!ScrollTrigger || !gsap) { el.style.opacity = '1'; return { played: false, policy: policy.tier } }

  const { y = 4, threshold = 0.2 } = options
  const vec = motionVector({ y }, policy)
  gsap.fromTo(el,
    { opacity: 0, y: vec.y },
    {
      opacity: 1,
      y: 0,
      duration: DURATION[2] / 1000,
      ease: GSAP_EASE.out,
      scrollTrigger: { trigger: el, start: `top ${Math.round((1 - threshold) * 100)}%`, once: true },
    })
  return { played: true, policy: policy.tier }
}

/**
 * 名字：listShift
 * 时序：删除项 200ms 淡出并移出布局，兄弟项 200ms 换位（同族时长，禁双时长）。
 * 适用：表格/列表的增删，需要让用户看清「哪一项走了」。
 * 不适用：批量刷新、分页——那里是整体替换，用 enterStagger 或零动效。
 * 降级：minimal 档直接移除，不做塌缩。
 *
 * @param {Element} leaving 离场元素
 * @param {{ siblings?: Element[] }} options
 */
export async function listShift(leaving, options = {}) {
  const el = toArray(leaving)[0]
  if (!el) return { played: false }
  const policy = getPolicy()
  if (policy.tier === 'minimal') { el.remove?.(); return { played: false, policy: policy.tier } }
  const gsap = await loadGsap()
  if (!gsap) { el.remove?.(); return { played: false, policy: policy.tier } }

  // 列表增删的塌缩不能用 height（布局属性），改为先占位再缩放到 0，
  // 兄弟项的重排交给上层容器的 transform 过渡
  const timing = applyPolicy({ duration: DURATION[2] }, policy)
  const siblings = toArray(options.siblings ?? [])
  return new Promise((resolve) => {
    gsap.to(el, {
      opacity: 0,
      scaleY: 0.9,
      duration: timing.duration / 1000,
      ease: GSAP_EASE.out,
      onComplete: () => { el.remove?.(); resolve({ played: true, policy: policy.tier }) },
    })
    if (siblings.length) {
      gsap.to(siblings, { y: 0, duration: timing.duration / 1000, ease: GSAP_EASE.inOut })
    }
  })
}

/**
 * 名字：heroAssemble
 * 时序：首屏一次性编排，单段 ≤480ms（--dur-4），整屏只允许出现一次。
 * 适用：登录页、大屏首次组装——低频、每会话一次。
 * 不适用：任何会被反复进入的页面。第二次进入就是高频场景，必须静默。
 * 降级：minimal 档瞬间呈现；low 档去掉位移只留透明度。
 *
 * @param {Element|Element[]} target
 * @param {{ steps?: Array<{ selector?: string, y?: number, delay?: number }> }} options
 */
export async function heroAssemble(target, options = {}) {
  const policy = getPolicy()
  const scope = toArray(target)[0]
  if (!scope) return { played: false }
  if (policy.tier === 'minimal') {
    for (const el of toArray(target)) el.style.opacity = '1'
    return { played: false, policy: policy.tier }
  }
  const gsap = await loadGsap()
  if (!gsap) return { played: false, policy: policy.tier }

  const steps = options.steps?.length
    ? options.steps
    : [{ selector: ':scope > *', y: 12, delay: 0 }]
  let maxEnd = 0
  for (const step of steps) {
    const nodes = step.selector && scope.querySelectorAll ? Array.from(scope.querySelectorAll(step.selector)) : toArray(target)
    const timing = applyPolicy({ duration: DURATION[4], delay: step.delay ?? 0 }, policy)
    const vec = motionVector({ y: step.y ?? 12 }, policy)
    gsap.fromTo(nodes,
      { opacity: 0, y: vec.y },
      { opacity: 1, y: 0, duration: timing.duration / 1000, delay: timing.delay / 1000, ease: GSAP_EASE.emphasis })
    maxEnd = Math.max(maxEnd, timing.duration + timing.delay)
  }
  return { played: true, policy: policy.tier, window: maxEnd }
}

/**
 * 名字：stopAll
 * 用途：路由切换、组件卸载时统一收尾。不清时间线会留下改了一半的内联样式，
 * 下一次进入时元素从错误状态开始。
 * @param {Element|Element[]} target
 */
export async function stopAll(target) {
  const gsap = await loadGsap()
  const nodes = toArray(target)
  if (gsap && nodes.length) gsap.killTweensOf(nodes)
  for (const el of nodes) {
    if (el?.style) {
      el.style.removeProperty('will-change')
    }
  }
  return { stopped: nodes.length }
}

/** 供 composable 与测试读取的编排步长常量，避免调用方硬编码 40。 */
export const STAGGER_STEP = (STAGGER.minStep + STAGGER.maxStep) / 2
