// 动效策略的运行时单例。
//
// 页面不该自己判断 reduced-motion——各处自行 matchMedia 就会出现
// 「图表停了、列表还在动」的半降级。这里只维护一份判定结果，
// 系统偏好变化时重算并通知订阅者。

import { probeEnvironment, resolveMotionPolicy } from './env.js'
import { syncMotionClasses } from './css.js'

let policy = resolveMotionPolicy({})
let env = {}
const listeners = new Set()
let media = null

function notify() {
  for (const fn of listeners) {
    // 订阅者抛错不牵连其它订阅者：一次编排失败不该让整页动效失效
    try { fn(policy) } catch { /* ignore */ }
  }
  return policy
}

/**
 * 初始化动效环境：读取真实信号，并监听 prefers-reduced-motion 变化。
 * 幂等，可在应用入口与路由钩子里重复调用。
 * @param {any} scope 通常是 window；node 环境下传空对象即可得到 full 策略
 */
export function initMotion(scope = globalThis) {
  env = probeEnvironment(scope)
  policy = resolveMotionPolicy(env)
  if (typeof scope?.matchMedia === 'function') {
    const nextMedia = scope.matchMedia('(prefers-reduced-motion: reduce)')
    if (media !== nextMedia) {
      media = nextMedia
      // onChange 走完 initMotion 后，档位类仍停在旧值——启动时的 syncMotionClasses
      // 只在 installMotion 里调过一次。这里补齐：档位变了，根节点类必须跟着变，
      // 否则 CSS 层与组件层各按各的档位跑，就是注释开头要避免的「半降级」。
      const onChange = () => {
        const next = initMotion(scope)
        const root = scope?.document?.documentElement
        if (root) syncMotionClasses(root, next.tier)
      }
      // Safari 14 之前只有 addListener；两者都注册，缺失的那个是 undefined
      media.addEventListener?.('change', onChange)
      media.addListener?.(onChange)
    }
  }
  return notify()
}

/** 当前策略。只读快照语义，调用方不要修改返回对象。 */
export function getPolicy() {
  return policy
}

/** 当前环境快照：排查「为什么这台机器是 low 档」时直接打印它。 */
export function getEnvironment() {
  return { ...env }
}

/** 测试与降级演练用：直接替换策略并通知订阅者。 */
export function overrideMotion(nextPolicy) {
  policy = nextPolicy ?? policy
  return notify()
}

/** 订阅策略变化，返回取消订阅函数。 */
export function onPolicyChange(fn) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}

/** 仅测试用：把单例恢复到初始状态。 */
export function resetMotion() {
  policy = resolveMotionPolicy({})
  env = {}
  media = null
  listeners.clear()
}
