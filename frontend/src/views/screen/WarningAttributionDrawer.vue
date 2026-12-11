<template>
  <el-drawer
    v-model="visible"
    class="attr-drawer"
    :class="scopeClass"
    :modal-class="'attr-overlay ' + scopeClass"
    direction="rtl"
    size="min(460px, 100%)"
    :with-header="false"
  >
    <div class="attr-body" :class="scopeClass">
      <header class="attr-head">
        <div>
          <h2 class="attr-title">预警数量为什么变</h2>
          <p class="attr-sub">本期对比上期，按维度拆解变化来源</p>
        </div>
        <button class="attr-close" type="button" aria-label="关闭归因抽屉" @click="visible = false">关闭</button>
      </header>

      <!-- 维度切换：三个 tab 各自是一次独立请求，切过来就是那一维的数据 -->
      <div class="attr-tabs" role="tablist" aria-label="归因维度">
        <button
          v-for="d in ATTRIBUTION_DIMENSIONS"
          :key="d.key"
          class="attr-tab"
          :class="{ on: dimension === d.key }"
          type="button"
          role="tab"
          :aria-selected="dimension === d.key"
          @click="switchDimension(d.key)"
        >
          {{ d.label }}
        </button>
      </div>

      <!-- 加载态：骨架与最终内容同形，避免「先闪一块空白再出数」 -->
      <div v-if="loading" class="attr-skeleton" role="status" aria-label="归因数据加载中">
        <span v-for="n in 3" :key="n" class="attr-sk-line"></span>
      </div>

      <!-- 错误态：抽屉内就地说明并重试。归因是区块级失败，
           弹一条 3 秒气泡会被抽屉挡住，读的人只看到抽屉里空着 -->
      <div v-else-if="error" class="attr-state">
        <p class="attr-state-title">归因数据没能取到</p>
        <p class="attr-state-desc">{{ error }}</p>
        <button class="attr-retry" type="button" @click="load">重新请求</button>
      </div>

      <!-- no-data 与 unavailable 是两件事：前者确实没记录，后者是取数失败 -->
      <div v-else-if="!hasData" class="attr-state">
        <p class="attr-state-title">{{ model && model.status === 'no-data' ? '没有可归因的记录' : '归因数据暂时不可用' }}</p>
        <p class="attr-state-desc">{{ headline }}</p>
        <button v-if="!model || model.status !== 'no-data'" class="attr-retry" type="button" @click="load">重新请求</button>
      </div>

      <template v-else>
        <!-- 结论直接展示后端字段，前端不再改写措辞 -->
        <p class="attr-conclusion">{{ headline }}</p>

        <section class="attr-base" aria-label="对比基准">
          <div class="attr-base-item">
            <span class="attr-base-k">本期</span>
            <span class="attr-base-v tnum">{{ model.current }}</span>
            <span class="attr-base-d tnum">{{ model.currentRange }}</span>
          </div>
          <div class="attr-base-item">
            <span class="attr-base-k">上期</span>
            <span class="attr-base-v tnum">{{ model.previous }}</span>
            <span class="attr-base-d tnum">{{ model.previousRange }}</span>
          </div>
          <div class="attr-base-item">
            <span class="attr-base-k">变化</span>
            <span class="attr-base-v tnum" :class="model.delta > 0 ? 'up' : model.delta < 0 ? 'down' : ''">
              {{ formatDelta(model.delta) }}
            </span>
            <span class="attr-base-d">{{ formatChangeRate(model.changeRate) }}</span>
          </div>
        </section>

        <section class="attr-sec" aria-label="各维度变化贡献">
          <div class="attr-sec-head">
            <span class="attr-sec-title">各维度变化贡献</span>
            <span class="attr-sec-note">按变化绝对值排序</span>
          </div>
          <EChartsBase v-if="hasChart" :option="chartOption" :height="chartHeight" :theme="theme" />
          <p v-else class="attr-sec-empty">各维度与上期持平，没有可比较的增减</p>
        </section>

        <section class="attr-sec" aria-label="维度明细">
          <div class="attr-sec-head">
            <span class="attr-sec-title">{{ model.dimensionLabel || '维度' }}明细</span>
            <span class="attr-sec-note">共 {{ rows.length }} 项</span>
          </div>
          <div class="attr-row attr-row-head">
            <span>{{ model.dimensionLabel || '维度' }}</span>
            <span class="num">本期</span>
            <span class="num">上期</span>
            <span class="num">变化</span>
            <span class="num">占比</span>
          </div>
          <div v-for="r in rows" :key="r.name" class="attr-row">
            <span class="attr-name" :title="r.name">{{ r.name }}</span>
            <span class="num tnum">{{ r.current }}</span>
            <span class="num tnum">{{ r.previous }}</span>
            <span class="num tnum" :class="r.delta > 0 ? 'up' : r.delta < 0 ? 'down' : ''">{{ formatDelta(r.delta) }}</span>
            <span class="num tnum">{{ r.share }}%</span>
          </div>
        </section>
      </template>
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import EChartsBase from '@/components/EChartsBase.vue'
import { analyticsApi } from '@/api'
import { CHART_COLOR } from '@/utils/constants'
import {
  ATTRIBUTION_DIMENSIONS,
  attributionHeadline,
  buildDeltaOption,
  formatChangeRate,
  formatDelta,
  normalizeAttribution
} from './attributionModel'

/**
 * 指标异动归因抽屉（「为什么变」）。
 *
 * 只做展示与请求编排：整形、排序、三态文案都在 attributionModel 里，
 * 那边有测试守着，这里不重复判断口径。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  // 对比周期：接口默认 7 天（本周 vs 上周），由调用方给，抽屉不自己编
  days: { type: Number, default: 7 },
  theme: { type: String, default: 'light' }
})
const emit = defineEmits(['update:modelValue'])

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

// 抽屉是 teleport 到 body 的，不在大屏的 .void-scope 里；
// 深色/浅色变量必须由内容自己带，否则深色大屏会滑出一块白底。
const scopeClass = computed(() => (props.theme === 'dark' ? 'void-scope' : 'paper-scope'))

const dimension = ref('rule')
const loading = ref(false)
const error = ref('')
const model = ref(null)

// 快速切 tab 时旧请求可能后到；用序号丢弃过期响应，避免抽屉显示上一个维度的数
let reqSeq = 0

const rows = computed(() => model.value?.rows || [])
const hasData = computed(() => model.value?.status === 'ok' && rows.value.length > 0)
const hasChart = computed(() => rows.value.some((r) => r.delta !== 0))
const headline = computed(() => attributionHeadline(model.value))

const chartColors = computed(() => {
  const dark = props.theme === 'dark'
  return {
    up: dark ? CHART_COLOR.darkPrimary : CHART_COLOR.screenLightPrimary,
    down: dark ? CHART_COLOR.darkContrast : CHART_COLOR.screenLightContrast,
    axis: dark ? CHART_COLOR.darkAxis : CHART_COLOR.screenLightAxis,
    grid: dark ? CHART_COLOR.darkGrid : CHART_COLOR.screenLightGrid
  }
})
const chartOption = computed(() => buildDeltaOption(model.value, chartColors.value))

// 维度多时按行数长高，但不超一屏：条太高会让明细被推到抽屉外面
const chartHeight = computed(() => Math.min(360, Math.max(200, rows.value.length * 26 + 56)) + 'px')

async function load() {
  const seq = ++reqSeq
  loading.value = true
  error.value = ''
  try {
    const raw = await analyticsApi.attributionWarnings({ days: props.days, dimension: dimension.value })
    if (seq !== reqSeq) return
    model.value = normalizeAttribution(raw, props.days)
  } catch (e) {
    if (seq !== reqSeq) return
    model.value = null
    error.value = e?.userMessage || '归因请求没有完成，请稍后重试'
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}

function switchDimension(key) {
  if (dimension.value === key) return
  dimension.value = key
}

// 每次打开都重新拉：归因看的是「现在」的变化，缓存的结论可能已经过期
watch(
  () => props.modelValue,
  (open) => {
    if (open) load()
  }
)

// 切维度即重请求（抽屉关着时只记下选择，打开时由上面那次统一拉）
watch(dimension, () => {
  if (props.modelValue) load()
})
</script>

<style scoped>
.attr-body {
  display: flex;
  flex-direction: column;
  gap: 20px;
  box-sizing: border-box;
  min-height: 100%;
  padding: 20px;
  overflow-y: auto;
  background: var(--screen-panel, var(--card));
  color: var(--screen-text, var(--ink-900));
}
.attr-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.attr-title {
  margin: 0;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--screen-text, var(--ink-900));
}
.attr-sub {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-close,
.attr-retry {
  border: 1px solid var(--screen-border, var(--ink-200));
  background: transparent;
  color: var(--screen-text-dim, var(--ink-500));
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  flex: 0 0 auto;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.attr-close:hover,
.attr-retry:hover {
  border-color: var(--screen-accent, var(--accent));
  color: var(--screen-text, var(--ink-900));
}
.attr-tabs {
  display: flex;
  gap: 8px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--screen-border, var(--ink-200));
}
.attr-tab {
  border: 1px solid transparent;
  background: transparent;
  color: var(--screen-text-dim, var(--ink-500));
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.attr-tab:hover {
  color: var(--screen-text, var(--ink-900));
}
.attr-tab.on {
  border-color: var(--screen-border, var(--ink-200));
  color: var(--screen-text, var(--ink-900));
}
.attr-skeleton {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.attr-sk-line {
  height: 12px;
  border-radius: var(--r-sm);
  background: var(--screen-grid, var(--ink-100));
}
.attr-sk-line:nth-child(2) {
  width: 70%;
}
.attr-state {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 24px 0;
}
.attr-state-title {
  margin: 0;
  font-size: 14px;
  line-height: 22px;
  font-weight: 600;
  color: var(--screen-text, var(--ink-900));
}
.attr-state-desc {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-state .attr-retry {
  margin-top: 8px;
  align-self: flex-start;
}
.attr-conclusion {
  margin: 0;
  padding-left: 12px;
  border-left: 2px solid var(--screen-accent, var(--accent));
  font-size: 14px;
  line-height: 22px;
  color: var(--screen-text, var(--ink-900));
}
.attr-base {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.attr-base-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px;
  border: 1px solid var(--screen-border, var(--ink-200));
  border-radius: var(--r-md);
}
.attr-base-k {
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-base-v {
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  color: var(--screen-text, var(--ink-900));
}
.attr-base-d {
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-sec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
.attr-sec-title {
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
  color: var(--screen-text, var(--ink-900));
}
.attr-sec-note {
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-sec-empty {
  margin: 0;
  padding: 24px 0;
  text-align: center;
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-row {
  display: grid;
  grid-template-columns: minmax(0, 2.4fr) repeat(4, minmax(0, 1fr));
  gap: 8px;
  align-items: center;
  padding: 8px 0;
  font-size: 12px;
  line-height: 18px;
  border-bottom: 1px solid var(--screen-border, var(--ink-200));
  color: var(--screen-text, var(--ink-900));
}
.attr-row-head {
  color: var(--screen-text-dim, var(--ink-500));
}
.attr-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.attr-row .num {
  text-align: right;
}
.up {
  color: var(--warn);
}
.down {
  color: var(--ok);
}
@media (max-width: 767px) {
  .attr-base {
    grid-template-columns: 1fr;
  }
  .attr-row {
    grid-template-columns: minmax(0, 2fr) repeat(4, minmax(0, 1fr));
  }
}
</style>

<style>
/* el-drawer 的壳渲染在 body 下，scoped 选择器命中不了；只用本抽屉的类名前缀限定，
   不影响其它页面已有的抽屉。类名可能落在抽屉壳或外壳容器上，两种都覆盖。 */
.attr-drawer.el-drawer,
.attr-drawer .el-drawer {
  background: var(--screen-panel, var(--card));
  border-left: 1px solid var(--screen-border, var(--ink-200));
}
.attr-drawer .el-drawer__body {
  display: flex;
  flex-direction: column;
  padding: 0;
  overflow: hidden;
}
/* 类名也可能被透传到遮罩层（Element Plus 各版本落点不同），
   这里再按「遮罩内的抽屉」兜一层，保证深色大屏滑出的是深底而不是白板。 */
.attr-overlay .el-drawer {
  background: var(--screen-panel, var(--card));
  border-left: 1px solid var(--screen-border, var(--ink-200));
}
.attr-overlay .el-drawer__body {
  display: flex;
  flex-direction: column;
  padding: 0;
  overflow: hidden;
}
</style>
