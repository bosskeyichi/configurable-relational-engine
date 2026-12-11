// 动效的「只播一次」门闸。
//
// 为什么需要单独一处：规范 §5.1 按频率给动效预算——翻页、筛选、批量操作属于
// 每天上百次的高频操作，零动效；而首屏编排是低频的，每屏只播一次。两者在代码里
// 表现为同一个 load() 函数：数据回来时既可能是首屏，也可能是翻页。没有门闸时
// 每次请求结束都会重放一遍入场编排，用户翻到第 5 页还在看元素逐块落位。
//
// 两级粒度，语义不同，不要混用：
//   createOnceGate —— 组件级：同一次挂载内只放行一次，切走再回来重新计。
//   playOncePerSession —— 会话级：同一标签页会话内只放行一次，刷新后重置。
// sessionStorage 缺失（隐私模式、node 单测）时退化为内存标记，不抛错。

const SESSION_PREFIX = 'motion:played:'

/** 已播过的会话标记（sessionStorage 不可用时的退路）。 */
const playedInMemory = new Set()

function sessionStore() {
  try {
    const s = globalThis.sessionStorage
    // 只用它做标记，读写失败一律当作「没有存储」，不阻断页面
    return s && typeof s.getItem === 'function' ? s : null
  } catch {
    return null
  }
}

/**
 * 组件级门闸：同一次挂载内只返回一次 true。
 * 用法：在 load() 的 finally 里写 if (gate.shouldPlay()) enterStagger(...)
 */
export function createOnceGate() {
  let played = false
  return {
    shouldPlay() {
      if (played) return false
      played = true
      return true
    },
    /** 测试与调试用：把门闸复位。 */
    reset() {
      played = false
    }
  }
}

/**
 * 会话级门闸：同一标签页会话内同名编排只返回一次 true。
 * @param {string} name 编排名，不同页面各用各的
 */
export function playOncePerSession(name) {
  const key = SESSION_PREFIX + name
  const store = sessionStore()
  if (store) {
    try {
      if (store.getItem(key)) return false
      store.setItem(key, '1')
      return true
    } catch {
      // 配额满或被禁用：落到内存标记，语义退化为「本次页面生命周期内一次」
    }
  }
  if (playedInMemory.has(name)) return false
  playedInMemory.add(name)
  return true
}

/** 测试用：清掉会话标记，让下一次调用重新放行。 */
export function resetSessionGates() {
  playedInMemory.clear()
  const store = sessionStore()
  if (!store) return
  try {
    // 倒序遍历：removeItem 会改变 length，正序会漏掉一半
    for (let i = store.length - 1; i >= 0; i--) {
      const key = store.key(i)
      if (key && key.startsWith(SESSION_PREFIX)) store.removeItem(key)
    }
  } catch {
    /* 存储不可用时无需清理 */
  }
}
