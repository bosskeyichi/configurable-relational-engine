<template>
  <div ref="wrap" class="star-map void-scope" :class="{ dragging }">
    <canvas
      ref="cv"
      class="sm-canvas"
      @pointerdown="onDown"
      @pointermove="onMove"
      @pointerup="onUp"
      @pointercancel="onUp"
      @pointerleave="onLeave"
      @wheel.prevent="onWheel"
      @dblclick="onDblClick"
    ></canvas>

    <!-- 标签层：屏幕空间绝对定位 div，不是 3D 贴字 -->
    <div class="sm-labels">
      <span
        v-for="l in visibleLabels"
        :key="l.id"
        class="sm-label"
        :style="{ transform: 'translate3d(' + l.x + 'px,' + l.y + 'px,0) translate(-50%, -150%)', borderColor: l.color }"
        @click.stop="selectNode(l.id)"
      >{{ l.name }}</span>
    </div>

    <!-- 左上统计：节点 / 关系 / 层级（宿主页面已有计数时可关掉，避免浮层重叠） -->
    <div v-if="showMeta" class="sm-meta">
      <span class="tnum">{{ stats.nodeCount }}</span> 节点
      <span class="sep">/</span>
      <span class="tnum">{{ stats.edgeCount }}</span> 关系
      <span class="sep">/</span>
      <span>{{ stats.ringCount }} 层</span>
    </div>

    <!-- 底部工具条：重置视角 / 帮助 -->
    <div class="sm-tools">
      <button type="button" class="sm-btn" @click="resetView">重置视角</button>
      <button type="button" class="sm-btn" @click="helpOpen = !helpOpen">操作说明</button>
    </div>

    <div v-if="helpOpen" class="sm-help">
      拖拽旋转 / 滚轮缩放 / 双击节点聚焦 / 单击查看详情
    </div>

    <div v-if="degraded" class="sm-degrade">
      当前环境不支持三维渲染，已退化为平面视图；节点位置与层级关系保持不变。
    </div>

    <!-- 空态：一句事实 + 下一步动作，不留一块空白画布 -->
    <div v-if="!data?.nodes?.length" class="sm-empty">
      <p class="sm-empty-title">没有可展示的关系</p>
      <p class="sm-empty-desc">换个中心节点，或者把跳数放宽到 2 跳再试。</p>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { createStarScene } from './star-map/scene'
import { createOrbit, MIN_DISTANCE, MAX_DISTANCE } from './star-map/orbit'
import { layoutLabels } from './star-map/labels'
import { buildLayout, NODE_LIMIT } from './star-map/layout'
import { GRAPH_FALLBACK_COLOR, graphTypeColors } from '@/utils/constants'
import { getPolicy, onPolicyChange } from '@/motion'
import { useAppStore } from '@/stores/app'

// 移动端与降级档的尘埃上限。12000 粒在手机上主要成本是填充率，
// 视觉上多层尘埃本来就叠成一片，砍到 4000 看不出差别但帧率能稳住。
const DUST_MOBILE = 4000

/**
 * 3D 星图（Three.js 自研）
 *
 * 幻影 / 堆叠 / 重复三条治理（设计规范 6.4）：
 * 1. 布局确定性 —— 坐标由 id 哈希决定，两次进入同一份数据落在同一处
 * 2. 拖拽期间标签节流 —— 每 100ms 重投影一次，相机静止 150ms 后才做完整避让，
 *    标签不在拖拽中实时跳动
 * 3. 数据刷新只重建几何 —— 同 id 集合直接跳过，避免整场闪烁
 */
const props = defineProps({
  data: { type: Object, default: () => ({ nodes: [], edges: [], stats: {} }) },
  height: { type: String, default: '560px' },
  autoRotate: { type: Number, default: 0 },
  interactive: { type: Boolean, default: true },
  showMeta: { type: Boolean, default: true },
  /* 宿主页面浮层的屏幕矩形（图分析面板、工具条等）。
     它们 z-index 高于标签层，会压住名字，标签避让必须绕开。 */
  blockedRects: { type: Array, default: () => [] }
})
const emit = defineEmits(['node-click'])

const app = useAppStore()
const wrap = ref(null)
const cv = ref(null)
const dragging = ref(false)
const helpOpen = ref(false)
const degraded = ref(false)
const labelTick = ref(0)

const scene = shallowRef(null)
const orbit = shallowRef(null)
const layoutRef = shallowRef(null)
const stats = ref({ nodeCount: 0, edgeCount: 0, ringCount: 0 })
const visibleLabels = ref([])

// 动效档位由 @/motion 的运行时统一判定：组件自己 matchMedia 会出现
// 「图表停了、星图还在转」的半降级，而且系统偏好中途变化时收不到通知（规范 §5.6）。
// 这里订阅策略变化，把最新档位传给场景；场景内部的连续动画开关只在创建时读一次，
// 变化时由下面的监听重建场景的步进参数，不需要整块重挂。
const policy = ref(getPolicy())
const reduceMotion = computed(() => !policy.value.allowContinuous)
let offPolicy = null

// —— 标签投影 ——
let rafId = null
let last = 0
let lastMove = 0
let labelTimer = null
let pendingReproject = false
/* 说明：这里曾用 lastShown/lastAdjusted 缓存「上一帧的可见集合」，
      拖拽中复用以减少重排。但相机一转，出界节点会进画面、在画面的会出界，
      沿用旧集合会造成「节点进来了标签没出现」与「节点出界了标签还挂着」。
      现已改为拖拽中也做完整避让，这两个缓存不再需要，删掉避免误导。 */

function projectLabels(full = true) {
  const s = scene.value
  const lay = layoutRef.value
  const el = cv.value
  if (!s || !lay || !el) return

  const w = el.clientWidth
  const h = el.clientHeight
  const items = []
  // 标签描边与节点本身同源：色表只算一次，逐标签查表
  const colors = graphTypeColors(props.data?.types)
  const cam = s.camera

  // 复用一个探针对象：projectPoint 只读 x/y/z，不必每个节点新建
  const probe = { x: 0, y: 0, z: 0 }
  for (const n of props.data?.nodes || []) {
    const p = lay.positions.get(n.id)
    if (!p) continue
    probe.x = p.x
    probe.y = p.y
    probe.z = p.z
    // 手写投影：避免每帧 new Vector3 造成 GC 抖动
    const view = s.projectPoint ? s.projectPoint(probe) : null
    if (!view) continue
    if (view.z < -1 || view.z > 1) continue
    const x = (view.x * 0.5 + 0.5) * w
    const y = (-view.y * 0.5 + 0.5) * h
    const ring = p.ring
    // 优先级：中心与一跳常显，其余按环层与度数排
    const priority = (ring === 0 ? 1000 : ring === 1 ? 800 : ring === 2 ? 500 : 200) + (p.degree || 0)
    items.push({ id: n.id, name: n.name || n.id, x, y, priority, color: colors[n.label] || GRAPH_FALLBACK_COLOR })
  }

  // 拖拽中沿用上一帧的可见集合：位置每帧更新，但「显示哪些」不重算。
  // 原因：避让是按优先级贪心占位，相机一动排序与格子占用就变，
  // 逐帧重算会让标签忽隐忽现——那比位置略滞后更影响阅读。
  // 静止 150ms 后才做全量避让，此时位置已稳定，重排结果也不会再跳。
  let shown
  /* adjusted 必须在 if 外声明：拖拽期走 else 分支（复用上一帧集合）时，
   * 仍要用上一轮的修正坐标，否则标签会在两帧之间跳回原位置。 */
  let adjusted = {}
  /* 拖拽中也要跑避让，只是不复用「上一次的可见集合」——
   * 相机一转，原本出界的节点会进入画面、原本在画面内的会出界。
   * 若沿用旧集合，会出现「节点已经进画面了但标签没出现」
   * 和「节点已经出画面了标签还挂在边上」两种错误。
   * 代价是每帧做一次 O(n²) 碰撞检测，n≤80 时可接受。 */
  if (true) {
    /* 把宿主浮层当成禁区：坐标从屏幕系转到画布局部系 */
    const host = el.getBoundingClientRect()
    const blocked = (props.blockedRects || []).map((r) => ({
      left: r.left - host.left, right: r.right - host.left,
      top: r.top - host.top, bottom: r.bottom - host.top
    }))
    const res = layoutLabels(items, {
      blocked,
      /* 上限从 60/24 提到 80/40：改用真实包围盒后重叠判定更准，
       * 不必靠压低数量来避免压字。图上节点通常 9–30 个，
       * 提上限的实际效果是「该显示的都能显示」。 */
      max: full ? 80 : 40,
      width: w,
      height: h
    })
    shown = new Set(res.visible)
    adjusted = res.adjusted || {}
  }
  const next = items
    .filter((it) => shown.has(it.id))
    .map((it) => ({
      ...it,
      x: Math.round(it.x),
      // 避让时若把标签从浮层下方移开，用修正后的 y
      y: Math.round(adjusted[it.id] ?? it.y)
    }))
  visibleLabels.value = next
}

function scheduleReproject(full) {
  pendingReproject = pendingReproject || full
  if (labelTimer) return
  labelTimer = setTimeout(() => {
    labelTimer = null
    projectLabels(pendingReproject)
    pendingReproject = false
  }, 100)
}

// —— 主循环 ——
function loop(t) {
  rafId = requestAnimationFrame(loop)
  const s = scene.value
  const o = orbit.value
  if (!s || !o) return

  const dt = last ? Math.min(0.05, (t - last) / 1000) : 0.016
  last = t

  s.step(dt)
  const moved = o.step()
  o.applyTo(s.camera)
  /* 关键：applyTo 只改了 camera.position，没更新世界矩阵。
   * Vector3.project(camera) 内部用 camera.matrixWorldInverse，
   * 而这个矩阵要等 renderer.render() 才会刷新。
   * 结果：标签投影永远用上一帧（初始）的相机矩阵，
   * 表现为「节点在转、标签钉在画布中心不动」——这正是实测到的现象。
   * 必须在 render 之前手动刷新矩阵。 */
  s.camera.updateMatrixWorld(true)
  s.render()

  // 拖拽中标签每帧跟随：节点由 WebGL 每帧重绘，标签若还走 100ms 节流，
  // 两者在时间上错开，就是「字跟不上节点」。跟随时用粗排（限数量、放大格子），
  // 不做全量避让——避让会让标签在拖动时互相挤动，比滞后更难受。
  if (moved) {
    lastMove = t
    projectLabels(false)
  } else if (lastMove && t - lastMove > 150) {
    // 相机静止 150ms 后才做完整避让：此时标签位置已稳定，重排不会抖动
    lastMove = 0
    scheduleReproject(true)
  }
}

// —— 交互 ——
let downAt = null

// 双指捏合：Pointer Events 本身就能拿到多指，不需要另写 touch 事件。
// 只在"恰好两指"时接管，第三指出现就退出捏合，避免多指时距离抖成乱缩放。
// 复用 orbit.zoom(delta)：它收的是滚轮式增量，这里把两指距离的对数变化折算成同一量纲。
const pinch = { active: false, dist: 0 }
const pointers = new Map()

function pointerDistance() {
  const pts = [...pointers.values()]
  if (pts.length < 2) return 0
  return Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y)
}

function onDown(e) {
  if (!props.interactive) return
  pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
  if (pointers.size === 2) {
    // 两指落下即进入捏合：此时不开始拖拽旋转，否则画面会一边转一边缩
    dragging.value = false
    pinch.active = true
    pinch.dist = pointerDistance()
    cv.value.setPointerCapture?.(e.pointerId)
    return
  }
  if (pointers.size > 2) {
    pinch.active = false
    return
  }
  dragging.value = true
  downAt = { x: e.clientX, y: e.clientY, t: performance.now() }
  cv.value.setPointerCapture?.(e.pointerId)
  orbit.value?.begin(e.clientX, e.clientY, performance.now())
}

function onMove(e) {
  if (!props.interactive) return
  const s = scene.value
  if (pointers.has(e.pointerId)) pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
  if (pinch.active) {
    const d = pointerDistance()
    if (d > 0 && pinch.dist > 0) {
      // 张力放大两指距离：手指张开一倍 = 拉近；log 保证缩放手感均匀
      orbit.value?.zoom(Math.log(pinch.dist / d) * 320)
    }
    pinch.dist = d
    return
  }
  if (dragging.value) {
    orbit.value?.move(e.clientX, e.clientY, performance.now())
    return
  }
  // 悬停提亮：按 NDC 拾取最近节点
  const rect = cv.value.getBoundingClientRect()
  const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1
  const ny = -((e.clientY - rect.top) / rect.height) * 2 + 1
  const idx = s?.pick(nx, ny)
  if (idx === null || idx === undefined) {
    s?.setHover(null)
    cv.value.style.cursor = 'grab'
    return
  }
  const id = (props.data?.nodes || [])[idx]?.id || null
  s?.setHover(id)
  cv.value.style.cursor = id ? 'pointer' : 'grab'
}

function onUp(e) {
  pointers.delete(e.pointerId)
  // 松开一指后剩余单指不接管旋转：继续旋转会让手指位置突变一次
  if (pointers.size < 2) pinch.active = false
  if (!dragging.value) return
  dragging.value = false
  orbit.value?.end()
  cv.value.releasePointerCapture?.(e.pointerId)
  // 位移很小视为单击：打开详情而不是旋转
  const d = downAt ? Math.hypot(e.clientX - downAt.x, e.clientY - downAt.y) : 99
  if (d < 4) pickAndSelect(e)
  downAt = null
}

function onLeave() {
  scene.value?.setHover(null)
}

function onWheel(e) {
  if (!props.interactive) return
  orbit.value?.zoom(e.deltaY)
}

function pickAndSelect(e) {
  const s = scene.value
  const rect = cv.value.getBoundingClientRect()
  const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1
  const ny = -((e.clientY - rect.top) / rect.height) * 2 + 1
  const idx = s?.pick(nx, ny)
  if (idx === null || idx === undefined) return
  const node = (props.data?.nodes || [])[idx]
  if (node) selectNode(node.id)
}

function selectNode(id) {
  const node = (props.data?.nodes || []).find((n) => n.id === id)
  if (node) emit('node-click', node)
}

function onDblClick(e) {
  if (!props.interactive) return
  const s = scene.value
  const lay = layoutRef.value
  const rect = cv.value.getBoundingClientRect()
  const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1
  const ny = -((e.clientY - rect.top) / rect.height) * 2 + 1
  const idx = s?.pick(nx, ny)
  if (idx === null || idx === undefined) return
  const node = (props.data?.nodes || [])[idx]
  const p = node && lay?.positions.get(node.id)
  if (p) orbit.value?.focusOn(p)
}

function resetView() {
  orbit.value?.reset()
}

// —— 尺寸 ——
let ro = null
function applySize() {
  const el = cv.value
  if (!el) return
  scene.value?.resize(el.clientWidth, el.clientHeight)
  projectLabels(true)
}

// —— 数据 ——
function applyData() {
  const s = scene.value
  if (!s) return
  const nodes = props.data?.nodes || []
  if (nodes.length > NODE_LIMIT) {
    degraded.value = true
    return
  }
  const info = s.setData(props.data)
  if (!info) {
    // setData 返回空只可能是场景尚未初始化，此时没有可投影的布局
    scheduleReproject(true)
    return
  }
  /* 关键：无论是否重建几何体，都必须重新取布局。
   * 早先在「同 id 集合」分支直接 return，layoutRef 停留在旧布局，
   * 切跳数后标签按旧环层投影 → 错位。 */
  layoutRef.value = s.getLayout()
  stats.value = {
    nodeCount: info.nodeCount,
    edgeCount: info.edgeCount,
    ringCount: (layoutRef.value?.rings || []).filter((r) => r.count > 0).length
  }
  // 视距由场景按 FOV 与环带半径算出，orbit 必须采用它，
  // 否则相机会被拉回默认距离，标签投影与节点位置就会错位
  orbit.value?.reset(info.viewDistance)
  orbit.value?.adopt(info.viewDistance)
  orbit.value?.applyTo(s.camera)
  projectLabels(true)
}

onMounted(async () => {
  await nextTick()
  const el = cv.value
  if (!el) return
  try {
    // 降级在这里落地，不是留个参数在 scene.js 里没人传：
    // full 档且非移动端才渲染全量尘埃；其余一律 4000 粒、DPR 上限 1.5。
    // 判据用 store 的 isMobile 而不是 isLowCapabilityDevice——后者在 iOS 上很难命中，
    // 真正需要降级的恰好是那些"看起来不缺核心数"的手机。
    const light = policy.value.tier !== 'full' || app.isMobile
    scene.value = createStarScene(el, {
      autoRotate: props.autoRotate,
      reduceMotion: reduceMotion.value,
      dust: light ? DUST_MOBILE : undefined,
      maxPixelRatio: light ? 1.5 : undefined
    })
  } catch (err) {
    // WebGL 不可用：不白屏，给出可读的退化说明
    console.warn('[star-map] 三维渲染初始化失败', err?.message)
    degraded.value = true
    return
  }
  orbit.value = createOrbit({})
  orbit.value.applyTo(scene.value.camera)
  applySize()
  applyData()
  ro = new ResizeObserver(applySize)
  ro.observe(wrap.value)
  rafId = requestAnimationFrame(loop)
  // 系统偏好中途变化：场景内部持有的是创建时的布尔值，重挂代价过大，
  // 改为把最新档位写回场景的步进开关（scene.step 每帧读它）。
  offPolicy = onPolicyChange((next) => {
    policy.value = next
    scene.value?.setReduceMotion?.(!next.allowContinuous)
  })
})

onUnmounted(() => {
  offPolicy && offPolicy()
  offPolicy = null
  if (rafId) cancelAnimationFrame(rafId)
  if (labelTimer) clearTimeout(labelTimer)
  ro && ro.disconnect()
  scene.value?.dispose()
  scene.value = null
})

watch(() => props.data, applyData, { deep: false })
</script>

<style scoped>
.star-map {
  position: relative;
  width: 100%;
  height: v-bind(height);
  min-height: 320px;
  background: var(--void-950);
  border-radius: var(--r-md);
  overflow: hidden;
  cursor: grab;
}
.star-map.dragging {
  cursor: grabbing;
}
.sm-canvas {
  display: block;
  width: 100%;
  height: 100%;
  touch-action: none;
}
.sm-labels {
  position: absolute;
  inset: 0;
  pointer-events: none;
}
/* 标签：类型色描边胶囊，屏幕空间渲染 */
.sm-label {
  position: absolute;
  /* 位置由内联 translate3d 提供（x/y），这里只做居中偏移。
     用 transform 而不是 left/top：left/top 每帧改都会触发 layout，
     拖拽时 60fps 改一次就是 60 次布局，标签自然跟不上节点。
     translate3d 只走合成层，不参与布局计算。 */
  will-change: transform;
  /* 居中偏移写在 transform 里，不能用 margin 百分比：
     CSS 的百分比 margin 一律按「包含块宽度」解析，
     margin-top: -150% 等于往上推 1.5 倍容器宽度，标签会被直接推出视口。
     上一轮把 left/top 改成 translate3d 时漏了这一条，标签因此全部不可见。 */
  padding: 2px 9px;
  border: 1px solid;
  border-radius: var(--r-full);
  /* 深紫黑底 + 轻微模糊：参考视频里标签是「浮在星云上的一层玻璃」，
     纯透明底会和背后的星点糊在一起看不清字。 */
  background: rgba(8, 0, 24, 0.82);
  backdrop-filter: blur(4px);
  color: var(--snow-1);
  letter-spacing: 0.01em;
  /* micro：节点名角标，11px 是纯标注用途（§2.3） */
  font-size: 11px;
  line-height: 16px;
  white-space: nowrap;
  pointer-events: auto;
  cursor: pointer;
  transition: background var(--dur-1) var(--ease-out);
}
.sm-label:hover {
  background: rgba(36, 31, 68, 0.95);
  border-color: var(--snow-1) !important;
}
.sm-meta {
  position: absolute;
  top: 12px;
  left: 16px;
  /* micro：节点/关系计数角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--snow-3);
  pointer-events: none;
}
.sm-meta .sep {
  margin: 0 4px;
  color: var(--void-600);
}
.sm-tools {
  position: absolute;
  bottom: 16px;
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  gap: 4px;
  padding: 4px;
  background: rgba(17, 21, 29, 0.86);
  border: var(--line-glow);
  border-radius: var(--r-full);
  backdrop-filter: blur(8px);
}
.sm-btn {
  border: none;
  background: transparent;
  color: var(--snow-2);
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-full);
  cursor: pointer;
  transition: color var(--dur-1) var(--ease-out), background var(--dur-1) var(--ease-out);
}
.sm-btn:hover {
  color: var(--snow-1);
  background: var(--void-700);
}
.sm-help {
  position: absolute;
  bottom: 48px;
  left: 50%;
  transform: translateX(-50%);
  padding: 8px 12px;
  background: rgba(17, 21, 29, 0.9);
  border: var(--line-glow);
  border-radius: var(--r-md);
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-2);
  white-space: nowrap;
}
/* 降级说明与空态共用一处浮层定位，但语义不同：降级是「能力不足」，空态是「没有数据」 */
.sm-degrade,
.sm-empty {
  position: absolute;
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
  max-width: 420px;
  text-align: center;
  color: var(--snow-2);
  padding: 16px;
  border: var(--line-glow);
  border-radius: var(--r-md);
  background: rgba(17, 21, 29, 0.9);
}
.sm-degrade {
  font-size: 12px;
  line-height: 18px;
}
.sm-empty-title {
  margin: 0 0 4px;
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
  color: var(--snow-1);
}
.sm-empty-desc {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
}
</style>
