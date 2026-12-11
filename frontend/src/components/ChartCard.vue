<template>
  <Panel class="chart-card" :title="title">
    <template #meta>
      <slot name="extra" />
      <AsOfTag v-if="asOf" :value="asOf" :freshness="freshness" :hint="asOfHint" />
    </template>
    <slot />
  </Panel>
</template>

<script setup>
/**
 * 图表面板：标题 + 右上「数据截至」。
 * 设计规范 §4.4：面板标题前不放装饰图标，标题本身承担全部识别作用。
 * 这里保留薄壳而不是并进 Panel：图表必须带数据截至，合并后每个调用点都要自己记得加。
 */
import Panel from './Panel.vue'
import AsOfTag from './AsOfTag.vue'

defineProps({
  title: { type: String, required: true },
  asOf: { type: [String, Number], default: '' },
  freshness: { type: String, default: 'BATCH' },
  asOfHint: { type: String, default: '' }
})
</script>

<style scoped>
.chart-card {
  height: 100%;
}
</style>
