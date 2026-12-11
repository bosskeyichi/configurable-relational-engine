<template>
  <div class="live-map">
    <div ref="host" class="map-host" />

    <!-- 加载中 / 失败态都有明确文案，不显示一块空白让人以为坏了 -->
    <div v-if="state === 'loading'" class="map-mask">
      <p class="mask-text">地图加载中…</p>
    </div>
    <div v-else-if="state === 'error'" class="map-mask">
      <p class="mask-title">地图没能加载</p>
      <p class="mask-text">{{ errorText }}</p>
      <el-button size="small" @click="init">重试</el-button>
    </div>

    <!-- 数据性质必须标明：演示坐标被当成真实位置，会让人高估系统能力 -->
    <div class="map-badge" :class="{ demo: sourceKind !== 'real' }">
      {{ badgeText }}
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { loadAmap } from '@/utils/amap'
import { MAP_MARKER_COLORS, GRAPH_DUST_COLORS, CHART_COLOR } from '@/utils/constants'

// 标记描边：用星图内圈尘埃色，浅底上仍能拉开对比，且不新增字面色值
const MARKER_STROKE = GRAPH_DUST_COLORS.inner

const props = defineProps({
  points: { type: Array, default: () => [] },
  center: { type: Object, default: null },
  /* real=设备真实上报，demo=后端固定种子生成的演示轨迹，
   * derived=按订单状态推算的位置。三者必须区分：
   * 把推算或演示说成「真实定位」，会让看的人高估系统的实际能力。 */
  sourceKind: { type: String, default: 'demo' },
  height: { type: String, default: '360px' },
  /* 配送路径：给了就画折线 + 起终点标记 + 当前跑腿者位置。
   * 与散点模式互斥——一单的路径上再叠一堆无关移动点，反而看不出这条线。 */
  route: { type: Array, default: () => [] },
  courier: { type: Object, default: null },
})

const host = ref(null)
const state = ref('loading')
const errorText = ref('')
/* 三种来源三种说法。只有 real 才配叫真实定位；
 * derived 是按订单状态推算的，demo 是固定种子生成的演示轨迹。 */
const badgeText = computed(() => {
  if (props.sourceKind === 'real') return '真实定位'
  if (props.sourceKind === 'derived') return '按状态推算'
  return '演示轨迹'
})

let map = null
let markers = []
let overlays = []

function clearMarkers() {
  markers.forEach((m) => m.setMap(null))
  markers = []
  overlays.forEach((o) => o.setMap && o.setMap(null))
  overlays = []
}

/** 画配送路径：一条折线、起终点标记、当前跑腿者位置。 */
function renderRoute() {
  if (!map || !window.AMap) return
  const path = props.route || []
  if (!path.length) return
  const AMapLib = window.AMap

  const line = new AMapLib.Polyline({
    path: path.map((p) => [p.lng, p.lat]),
    strokeColor: MAP_MARKER_COLORS[0],
    strokeWeight: 4,
    strokeOpacity: 0.85,
    // 直线看着像示意图，虚线更像「预计路线」
    strokeStyle: 'dashed',
    lineJoin: 'round',
  })
  line.setMap(map)
  overlays.push(line)

  const ends = [
    { p: path[0], label: '取件点', color: MAP_MARKER_COLORS[1] },
    { p: path[path.length - 1], label: '送达点', color: MAP_MARKER_COLORS[4] },
  ]
  ends.forEach((e) => {
    if (!e.p) return
    const m = new AMapLib.CircleMarker({
      center: [e.p.lng, e.p.lat],
      radius: 8,
      strokeColor: MARKER_STROKE,
      strokeWeight: 2,
      fillColor: e.color,
      fillOpacity: 1,
      zIndex: 120,
    })
    m.setMap(map)
    markers.push(m)
    const text = new AMapLib.Text({
      text: e.label,
      position: [e.p.lng, e.p.lat],
      offset: new AMapLib.Pixel(10, -10),
      style: { color: CHART_COLOR.axis, fontSize: '12px' },
    })
    text.setMap(map)
    overlays.push(text)
  })

  // 当前跑腿者：单独一个更大的点，与起终点区分
  if (props.courier && props.courier.lng != null) {
    const m = new AMapLib.CircleMarker({
      center: [props.courier.lng, props.courier.lat],
      radius: 9,
      strokeColor: MARKER_STROKE,
      strokeWeight: 3,
      fillColor: MAP_MARKER_COLORS[2],
      fillOpacity: 1,
      zIndex: 200,
    })
    m.setMap(map)
    markers.push(m)
  }

  map.setFitView([line], false, [40, 40, 40, 40])
}

function render() {
  if (!map || !window.AMap) return
  clearMarkers()
  if (props.route && props.route.length) {
    renderRoute()
    return
  }
  const list = props.points || []
  if (!list.length) return

  const AMapLib = window.AMap
  list.forEach((p, i) => {
    // 每台设备一种颜色，同一台设备的移动点连起来才看得出轨迹。
    // 色值只从色板取（设计规范 §6.3：脚本里不允许出现字面色值）。
    const idx = (Number(String(p.deviceId).replace(/\D/g, '')) || i) % MAP_MARKER_COLORS.length
    const color = MAP_MARKER_COLORS[idx]
    const marker = new AMapLib.CircleMarker({
      center: [p.lng, p.lat],
      radius: 6,
      // 描边用色板里的内圈尘埃白，不写字面色值
      strokeColor: MARKER_STROKE,
      strokeWeight: 2,
      fillColor: color,
      fillOpacity: 0.95,
      zIndex: 100 + i,
    })
    marker.setMap(map)
    markers.push(marker)
  })

  // 首个点定位视野：全部点都在画面里，用户不用手动找
  if (list.length > 1) {
    map.setFitView(markers, false, [40, 40, 40, 40])
  } else if (list.length === 1) {
    map.setZoomAndCenter(15, [list[0].lng, list[0].lat])
  }
}

async function init() {
  state.value = 'loading'
  errorText.value = ''
  try {
    const AMapLib = await loadAmap()
    if (!host.value) return
    const c = props.center || { lng: 116.3975, lat: 39.9087 }
    map = new AMapLib.Map(host.value, {
      zoom: 14,
      center: [c.lng, c.lat],
      viewMode: '2D',
      // 校园/园区级场景用不上卫星图，关掉减少无关控件
      mapStyle: 'amap://styles/whitesmoke',
    })
    state.value = 'ready'
    render()
  } catch (err) {
    state.value = 'error'
    errorText.value = err?.message || '未知错误'
  }
}

watch(() => props.points, render, { deep: true })
watch(() => props.route, render, { deep: true })
onMounted(init)
onBeforeUnmount(() => {
  clearMarkers()
  if (map) map.destroy()
  map = null
})
</script>

<style scoped>
.live-map {
  position: relative;
  width: 100%;
  height: v-bind(height);
  border-radius: 4px;
  overflow: hidden;
  background: var(--surface-sunken);
}
.map-host {
  width: 100%;
  height: 100%;
}
.map-mask {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: var(--surface);
}
.mask-title {
  color: var(--ink-900);
  font-size: 14px;
  font-weight: 600;
}
.mask-text {
  color: var(--ink-500);
  font-size: 12px;
  max-width: 70%;
  text-align: center;
  line-height: 18px;
}
.map-badge {
  position: absolute;
  top: 12px;
  left: 12px;
  padding: 4px 12px;
  border-radius: 999px;
  background: var(--ink-900);
  color: var(--surface);
  font-size: 12px;
  line-height: 18px;
  z-index: 10;
}
.map-badge.demo {
  background: var(--warn);
  color: var(--surface);
}
</style>
