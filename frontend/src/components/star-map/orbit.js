// 自研相机轨道控制。
//
// 为什么不用 OrbitControls：它把状态存在闭包里，和"数据刷新不重建场景"配合时容易
// 在拖拽结束瞬间被上一帧的阻尼写回，表现为拖完手一松画面回弹——这就是幻影感的来源。
// 这里把状态显式放在对象上，拖拽中只改目标值，衰减统一在 step 里推进，
// 同一时刻只有一个写者，不会出现两个来源抢写相机。
//
// 交互映射：
//   拖拽 → 绕 y 轴 yaw、绕 x 轴 pitch（pitch 限 ±72°）
//   滚轮 → 相机距离（限 [80, 700]）
//   松手 → 惯性自然衰减，无吸附

export const MIN_DISTANCE = 80
export const MAX_DISTANCE = 700
export const MAX_PITCH = (72 * Math.PI) / 180
export const DAMPING = 0.08

export function createOrbit(opts = {}) {
  const state = {
    yaw: opts.yaw ?? 0,
    pitch: opts.pitch ?? 0.32,
    distance: opts.distance ?? 460,
    targetYaw: opts.yaw ?? 0,
    targetPitch: opts.pitch ?? 0.32,
    targetDistance: opts.distance ?? 460,
    // 拖拽释放后的角速度，衰减到阈值以下即停止
    velYaw: 0,
    velPitch: 0
  }

  let dragging = false
  let lastX = 0
  let lastY = 0
  let lastTime = 0

  function begin(x, y, time = 0) {
    dragging = true
    lastX = x
    lastY = y
    lastTime = time
    state.velYaw = 0
    state.velPitch = 0
  }

  function move(x, y, time = 0) {
    if (!dragging) return
    const dx = x - lastX
    const dy = y - lastY
    lastX = x
    lastY = y

    // 灵敏度按视口高度归一：大屏与笔记本拖同样的像素，转角一致
    const k = opts.sensitivity ?? 0.0042
    state.targetYaw -= dx * k
    state.targetPitch = clamp(state.targetPitch + dy * k, -MAX_PITCH, MAX_PITCH)

    // 用最近一次位移估算角速度，松手后按这个速度继续走一段
    const dt = Math.max(1, time - lastTime)
    state.velYaw = (-dx * k) / dt
    state.velPitch = (dy * k) / dt
    lastTime = time
  }

  function end() {
    dragging = false
  }

  function zoom(delta) {
    // 滚轮每格约 100，指数缩放：近处调得细、远处调得粗
    const factor = Math.exp(delta * 0.0012)
    state.targetDistance = clamp(state.targetDistance * factor, MIN_DISTANCE, MAX_DISTANCE)
  }

  function reset(distance) {
    state.targetYaw = opts.yaw ?? 0
    state.targetPitch = opts.pitch ?? 0.32
    state.targetDistance = clamp(distance ?? opts.distance ?? 460, MIN_DISTANCE, MAX_DISTANCE)
    state.velYaw = 0
    state.velPitch = 0
  }

  /**
   * 采用外部算出的视距。星图按 FOV 与环带半径反算距离，
   * 若 orbit 还用自己的默认值，相机会被拉回固定距离，标签与节点就对不上。
   * 同时把当前距离直接对齐，避免开场从默认距离滑过去。
   */
  function adopt(distance) {
    const d = clamp(distance, MIN_DISTANCE, MAX_DISTANCE)
    state.distance = d
    state.targetDistance = d
  }

  function focusOn(position) {
    // 聚焦不改距离与俯仰，只把水平角转到目标点的方位上：
    // 一次性改三轴会让人失去方向感，也不知道自己是怎么转过去的
    state.targetYaw = Math.atan2(position.x, position.z)
  }

  /**
   * 推进一帧。返回 true 表示相机还在动，调用方据此决定是否需要重投影标签。
   */
  function step() {
    // 松手后的惯性：衰减到足够小就停，避免永远微动导致标签不停重排
    if (!dragging && (Math.abs(state.velYaw) > 0.00002 || Math.abs(state.velPitch) > 0.00002)) {
      state.targetYaw += state.velYaw * 16
      state.targetPitch = clamp(state.targetPitch + state.velPitch * 16, -MAX_PITCH, MAX_PITCH)
      state.velYaw *= 1 - DAMPING
      state.velPitch *= 1 - DAMPING
    }

    const before = [state.yaw, state.pitch, state.distance]

    // 拖拽中不阻尼：手指已经移到目标位，相机若还按 8%/帧追，约 28 帧（0.47s）
    // 才到 95%，表现为「拖了但画面慢半拍」。跟手是拖拽的手感底线，
    // 阻尼只保留给松手后的惯性衰减与缩放/程序化转场。
    if (dragging) {
      state.yaw = state.targetYaw
      state.pitch = state.targetPitch
      state.distance = state.targetDistance
    } else {
      state.yaw += (state.targetYaw - state.yaw) * DAMPING
      state.pitch += (state.targetPitch - state.pitch) * DAMPING
      state.distance += (state.targetDistance - state.distance) * DAMPING
    }

    const moved =
      Math.abs(state.yaw - before[0]) > 1e-5 ||
      Math.abs(state.pitch - before[1]) > 1e-5 ||
      Math.abs(state.distance - before[2]) > 0.01
    return moved
  }

  function applyTo(camera) {
    const cp = Math.cos(state.pitch)
    camera.position.set(
      Math.sin(state.yaw) * cp * state.distance,
      Math.sin(state.pitch) * state.distance,
      Math.cos(state.yaw) * cp * state.distance
    )
    camera.lookAt(0, 0, 0)
  }

  function clamp(v, lo, hi) {
    return v < lo ? lo : v > hi ? hi : v
  }

  return { state, begin, move, end, zoom, reset, adopt, focusOn, step, applyTo, isDragging: () => dragging }
}
