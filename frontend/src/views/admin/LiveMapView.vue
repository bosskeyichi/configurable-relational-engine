<template>
  <div ref="rootEl" class="map-page page">
    <header class="page-head">
      <div>
        <h1>实时地图</h1>
        <p class="head-note">定位上报的点位与移动轨迹，按设备分色</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sourceNote" />
    </header>

    <div class="tool-row">
      <label class="t-field">
        <span class="t-label">点位数</span>
        <el-input-number v-model="pointCount" :min="6" :max="120" :step="6" size="default" />
      </label>
      <el-button :loading="loading" @click="load">刷新</el-button>
      <span v-if="summary" class="t-summary">{{ summary }}</span>
    </div>

    <div class="map-wrap">
      <LiveMap
        :points="points"
        :center="center"
        :source-kind="sourceKind"
        height="520px"
      />
    </div>

    <div v-if="degradedReason" class="state-block">
      <p class="state-title">当前显示的是演示轨迹</p>
      <p class="state-desc">{{ degradedReason }}。地图上的点位由后端按固定路线生成，
        用来验证渲染与交互链路，不代表真实设备位置。接入真实定位源后这里会自动切换。</p>
    </div>

    <div v-if="deviceRows.length" class="device-block">
      <p class="block-title">设备分布</p>
      <el-table :data="deviceRows" size="small">
        <el-table-column prop="deviceId" label="设备" width="160" />
        <el-table-column prop="count" label="点位数" width="110" align="right" />
        <el-table-column prop="avgSpeed" label="平均速度" width="140" align="right" />
        <el-table-column prop="latest" label="最近上报" />
      </el-table>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import LiveMap from '@/components/LiveMap.vue'
import MetaRow from '@/components/MetaRow.vue'
import { positionApi } from '@/api'
import { enterStagger } from '@/motion'

const rootEl = ref(null)
const loading = ref(false)
const points = ref([])
const center = ref(null)
const sourceKind = ref('demo')
const degradedReason = ref('')
const dataAsOf = ref('')
const pointCount = ref(24)

const sourceNote = computed(() => (sourceKind.value === 'demo' ? '演示数据' : '真实定位'))

const summary = computed(() => {
  if (!points.value.length) return ''
  const devices = new Set(points.value.map((p) => p.deviceId))
  return `${devices.size} 台设备 · ${points.value.length} 个点位`
})

/* 按设备聚合：地图上看到的是彩色点，这张表回答「哪台设备、动了多久」。 */
const deviceRows = computed(() => {
  const map = new Map()
  points.value.forEach((p) => {
    const cur = map.get(p.deviceId) || { deviceId: p.deviceId, count: 0, speedSum: 0, latest: '' }
    cur.count += 1
    cur.speedSum += Number(p.speedKmh) || 0
    if (!cur.latest || String(p.reportedAt) > cur.latest) cur.latest = String(p.reportedAt)
    map.set(p.deviceId, cur)
  })
  return [...map.values()]
    .map((d) => ({
      deviceId: d.deviceId,
      count: d.count,
      avgSpeed: (d.speedSum / d.count).toFixed(1) + ' km/h',
      latest: d.latest.replace('T', ' ').slice(0, 19),
    }))
    .sort((a, b) => b.count - a.count)
})

async function load() {
  loading.value = true
  try {
    const data = await positionApi.trajectory({ count: pointCount.value })
    points.value = data?.points || []
    center.value = data?.center || null
    sourceKind.value = data?.source === 'real' ? 'real' : 'demo'
    degradedReason.value = data?.degradedReason || ''
    dataAsOf.value = points.value.length
      ? String(points.value[points.value.length - 1].reportedAt)
      : ''
  } catch (err) {
    // 整页失败就地说明，不弹 toast
    degradedReason.value = err?.userMessage || '轨迹数据没能加载',
    points.value = []
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  await load()
  if (rootEl.value) enterStagger(rootEl.value, { selector: '.map-wrap, .device-block' })
})
</script>

<style scoped>
.tool-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  margin: 16px 0;
}
.t-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.t-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.t-summary {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.map-wrap {
  border: 1px solid var(--line);
  border-radius: 4px;
  overflow: hidden;
}
.device-block {
  margin-top: 24px;
}
.block-title {
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
  margin-bottom: 8px;
}
</style>
