// 场景能力判定：当前场景支持哪些实体类型。
//
// 为什么要有它（第十一轮 D-01）：接单能力属于 service-dispatch 场景包，默认场景是 campus。
// campus 下「供需匹配 / 接单闭环」两个 Tab 查什么都是 40001，界面上却照样显示，
// 用户只会以为接单坏了。判据必须来自后端类型目录，不能在前端写死场景 id：
// 写死就等于把「配置驱动」换成「前端另存一份配置」，换场景时两边必然对不上。
//
// 边界：只有「类型不在当前场景目录」（40001）才算不支持。图数据未就绪（60004）、
// 网络异常都属于「暂时查不到」，不能拿来判定场景能力——否则后端一抖动，
// 接单区块就从界面消失了，用户只会以为功能被删了。
export const TYPE_NOT_IN_SCENE = 40001

/** 从一次探测请求的错误里判断「当前场景是否支持该类型」。成功即支持。 */
export function supportsTypeFromError(error) {
  if (!error) return true
  if (Number(error.code) === TYPE_NOT_IN_SCENE) return false
  return null
}

/**
 * 三个取值：
 *   true  = 后端明确接受该类型
 *   false = 后端明确说类型不在当前场景目录
 *   null  = 判不出来（图未就绪/网络异常），保持默认可见
 */
export function resolveSceneCapability(result) {
  if (result?.ok) return true
  return supportsTypeFromError(result?.error)
}
