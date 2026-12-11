<template>
  <div class="echarts-wrap" :style="{ height }">
    <!-- 加载态：300ms 之后才出现骨架，快速响应时闪一下比不闪更糟（§4.6） -->
    <div v-if="showSkeleton" class="echarts-skeleton" role="status" aria-label="图表加载中">
      <span class="sk-bar"></span>
      <span class="sk-bar short"></span>
      <span class="sk-bar"></span>
    </div>
    <!-- 空态：一句事实 + 下一步，不留一块白 -->
    <div v-else-if="empty" class="echarts-state">
      <p class="state-title">{{ emptyText }}</p>
      <p class="state-desc">{{ emptyHint }}</p>
    </div>
    <!-- 错误态：发生了什么 + 现在能做什么 -->
    <div v-else-if="error" class="echarts-state">
      <p class="state-title">图表没能加载出来</p>
      <p class="state-desc">{{ error }}</p>
      <button class="state-retry" type="button" @click="retry">重新加载</button>
    </div>
    <div v-show="!showSkeleton && !empty && !error" ref="el" class="echarts-base"></div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import * as echarts from 'echarts'
import { getPolicy, onPolicyChange } from '@/motion'
import { withChartAnimation } from '@/utils/chartMotion'

/**
 * ECharts 基础封装。
 *
 * 四态齐全（设计规范 §4.5–4.7）：加载、空、错误、正常各有一处明确视觉，
 * 不允许把「没有数据」渲染成一张空白画布——空白画布读起来像坏了。
 *
 * 骨架延迟 300ms：快接口不该先闪一下骨架再消失，那是纯粹的视觉噪音。
 * 主题：深色大屏与浅色后台由 theme 属性切换，色值全部来自 utils/constants 的 CHART_COLOR。
 * 动效：ECharts 自带入场动画，且不看 prefers-reduced-motion——不在这里拦一道，
 * reduced-motion 用户会看到「页面其余部分都停了、只有图表在动」。minimal/low 档
 * 在合并 option 时关掉 animation，页面传入的 animationDuration 一并被覆盖。
 */
const props = defineProps({
  option: { type: Object, required: true },
  height: { type: String, default: '320px' },
  theme: { type: String, default: 'light' }, // light | dark
  autoResize: { type: Boolean, default: true },
  loading: { type: Boolean, default: false },
  empty: { type: Boolean, default: false },
  emptyText: { type: String, default: '暂无数据' },
  emptyHint: { type: String, default: '' },
  error: { type: String, default: '' }
})
const emit = defineEmits(['chart-click', 'retry'])

const el = ref(null)
const delayedLoading = ref(false)
const policy = ref(getPolicy())
let chart = null
let offPolicy = null
let ro = null
let loadingTimer = null

const showSkeleton = computed(() => props.loading && delayedLoading.value)

function startLoadingTimer() {
  clearTimeout(loadingTimer)
  if (!props.loading) {
    delayedLoading.value = false
    return
  }
  loadingTimer = setTimeout(() => {
    delayedLoading.value = true
  }, 300)
}

watch(
  () => props.loading,
  () => {
    startLoadingTimer()
    if (!props.loading) nextTick(init)
  }
)

/** 按当前档位合并 option：minimal 与 low 档一律关闭 ECharts 入场动画。 */
function withPolicy(option) {
  return withChartAnimation(option, policy.value)
}

function init() {
  if (!el.value || props.empty || props.error) return
  if (chart) {
    chart.setOption(withPolicy(props.option), true)
    return
  }
  chart = echarts.init(el.value, props.theme === 'dark' ? 'dark' : undefined, { renderer: 'canvas' })
  chart.setOption(withPolicy(props.option), true)
  chart.on('click', (params) => emit('chart-click', params))
  if (props.autoResize) {
    ro = new ResizeObserver(() => chart && chart.resize())
    ro.observe(el.value)
  }
}

function retry() {
  emit('retry')
  nextTick(init)
}

onMounted(() => {
  startLoadingTimer()
  nextTick(init)
  // 系统偏好中途切换：已渲染的图也要跟着停/恢复，不能只对新建实例生效
  offPolicy = onPolicyChange((next) => {
    policy.value = next
    if (chart) chart.setOption(withPolicy(props.option), true)
  })
})

watch(
  () => props.option,
  (val) => {
    if (chart) chart.setOption(withPolicy(val), true)
  },
  { deep: true }
)

// 空态与错误态解除后要重新建图：容器此前是 v-show 隐藏的，实例尺寸为 0
watch(
  () => [props.empty, props.error],
  () => nextTick(init)
)

watch(
  () => props.theme,
  () => {
    if (chart) {
      chart.dispose()
      chart = null
      init()
    }
  }
)

onUnmounted(() => {
  offPolicy && offPolicy()
  offPolicy = null
  clearTimeout(loadingTimer)
  ro && ro.disconnect()
  chart && chart.dispose()
  chart = null
})

defineExpose({
  getChart: () => chart,
  resize: () => chart && chart.resize(),
  // 测试与调试用：直接看当前合并后的 option 是否关掉了动画
  getAppliedOption: () => withPolicy(props.option)
})
</script>

<style scoped>
.echarts-wrap {
  position: relative;
  width: 100%;
  min-height: 160px;
}
.echarts-base {
  width: 100%;
  height: 100%;
  min-height: 160px;
}
/* 骨架：形状是真实图表的几何简化，一次静态呈现，不做无限 shimmer（§4.6） */
.echarts-skeleton {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  justify-content: flex-end;
  gap: 8px;
  padding: 16px;
}
.sk-bar {
  height: 12px;
  border-radius: var(--r-sm);
  background: var(--ink-100);
}
.sk-bar.short {
  width: 60%;
}
.echarts-state {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: 16px;
  text-align: center;
}
.state-title {
  margin: 0;
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
  color: var(--ink-900);
}
.state-desc {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  max-width: 320px;
}
.state-retry {
  margin-top: 8px;
  border: 1px solid var(--ink-200);
  background: var(--card);
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), background-color var(--dur-1) var(--ease-out);
}
.state-retry:hover {
  border-color: var(--accent);
  color: var(--accent);
}
</style>
