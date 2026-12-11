// 运行环境判定：决定这一台设备拿到完整动效、短过渡还是即时切换。
// 单独成模块且不碰 DOM 的直接引用（全部从参数读），这样单测不需要浏览器，
// 也就不会出现「降级分支没测过」的情况——降级恰恰是最容易写错又最难肉眼发现的部分。

/** 三档能力。minimal 对应系统级 reduced-motion，low 对应弱设备，full 是默认。 */
export const TIERS = Object.freeze({ full: 'full', low: 'low', minimal: 'minimal' })

/**
 * 弱设备阈值。
 * 取值偏保守：宁可少降级，也不要把普通台式机误判成低配（那样用户会觉得界面变木了）。
 * deviceMemory 是 Chrome 上报的近似值（0.25/0.5/1/2/4/8），Safari 不提供。
 */
export const LOW_CAPABILITY = Object.freeze({
  maxCores: 2,
  maxMemoryGb: 2,
  minDevicePixelRatio: 1,
})

/**
 * 判定是否弱设备。
 * 命中任意一条即降级：省流量模式、核数 ≤2、内存 ≤2GB、DPR <1（低分辨率面板或系统缩放）。
 * @param {{ hardwareConcurrency?: number, deviceMemory?: number, devicePixelRatio?: number, saveData?: boolean }} caps
 * @returns {boolean}
 */
export function isLowCapabilityDevice(caps = {}) {
  const { hardwareConcurrency, deviceMemory, devicePixelRatio, saveData } = caps
  if (saveData === true) return true
  if (typeof hardwareConcurrency === 'number' && hardwareConcurrency > 0 && hardwareConcurrency <= LOW_CAPABILITY.maxCores) return true
  if (typeof deviceMemory === 'number' && deviceMemory > 0 && deviceMemory <= LOW_CAPABILITY.maxMemoryGb) return true
  if (typeof devicePixelRatio === 'number' && devicePixelRatio > 0 && devicePixelRatio < LOW_CAPABILITY.minDevicePixelRatio) return true
  return false
}

/**
 * 由环境信号得出动效策略。纯函数，同参数必得同结果，便于快照式断言。
 * reduced-motion 优先于弱设备：系统级偏好是用户的明确意愿，不能因为设备强就恢复动效。
 * @param {{ reducedMotion?: boolean, hardwareConcurrency?: number, deviceMemory?: number, devicePixelRatio?: number, saveData?: boolean }} caps
 * @returns {{ tier: string, reason: string, durationScale: number, allowTransform: boolean, allowStagger: boolean, allowScrollTrigger: boolean, allowContinuous: boolean, maxChain: number, keepOpacity: boolean }}
 */
export function resolveMotionPolicy(caps = {}) {
  if (caps.reducedMotion === true) {
    return {
      tier: TIERS.minimal,
      reason: 'reduced-motion',
      durationScale: 0,
      allowTransform: false,
      allowStagger: false,
      allowScrollTrigger: false,
      allowContinuous: false,
      maxChain: 0,
      // 保留 opacity 的即时切换：信息层次还在，只是不再有位移与延迟（规范 §5.6）
      keepOpacity: true,
    }
  }
  if (isLowCapabilityDevice(caps)) {
    return {
      tier: TIERS.low,
      reason: 'low-capability',
      durationScale: 0.5,
      // 低性能设备只保留透明度短过渡：位移每帧都要重新合成，是这类设备掉帧的主因
      allowTransform: false,
      allowStagger: false,
      allowScrollTrigger: false,
      allowContinuous: false,
      maxChain: 1,
      keepOpacity: true,
    }
  }
  return {
    tier: TIERS.full,
    reason: 'ok',
    durationScale: 1,
    allowTransform: true,
    allowStagger: true,
    allowScrollTrigger: true,
    allowContinuous: true,
    maxChain: 4,
    keepOpacity: true,
  }
}

/**
 * 从 window/navigator 读取真实信号。非浏览器环境（node 单测、SSR）返回空对象，
 * 由 resolveMotionPolicy 得出 full 策略，不抛错。
 * @param {any} scope 通常是 globalThis
 */
export function probeEnvironment(scope = globalThis) {
  const nav = scope?.navigator ?? {}
  const win = scope ?? {}
  return {
    reducedMotion: typeof win.matchMedia === 'function' ? win.matchMedia('(prefers-reduced-motion: reduce)').matches : false,
    hardwareConcurrency: nav.hardwareConcurrency,
    deviceMemory: nav.deviceMemory,
    devicePixelRatio: win.devicePixelRatio,
    saveData: nav.connection?.saveData === true,
  }
}
