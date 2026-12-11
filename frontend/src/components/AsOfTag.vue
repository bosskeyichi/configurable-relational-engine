<template>
  <span class="as-of" :class="{ realtime: freshness === 'REALTIME' }">
    <span class="dot" aria-hidden="true"></span>
    <span>{{ text }}</span>
    <el-tooltip v-if="hint" :content="hint" placement="top">
      <span class="hint">口径</span>
    </el-tooltip>
  </span>
</template>

<script setup>
import { computed } from 'vue'
import { dt } from '@/utils/format'

/**
 * 「数据截至」统一标注：句式固定「数据截至 MM-DD HH:mm」。
 * 批处理与实时的区别靠圆点颜色与 tooltip 说明，不在文字里堆术语。
 * micro 用途：时间戳是 11px 唯一的合法场景之一（规范 §2.3），本组件只承载时间，不承载操作。
 */
const props = defineProps({
  value: { type: [String, Number], default: '' },
  freshness: { type: String, default: 'BATCH' },
  hint: { type: String, default: '' }
})

const text = computed(() => (props.value ? '数据截至 ' + dt(props.value) : '数据截至时间未知'))
</script>

<style scoped>
.as-of {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  /* micro：时间戳标注 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  white-space: nowrap;
}
.dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--ink-400);
  flex: 0 0 5px;
}
.as-of.realtime {
  color: var(--ink-500);
}
.as-of.realtime .dot {
  background: var(--ok);
}
.hint {
  color: var(--ink-500);
  border-bottom: 1px dotted var(--ink-200);
  cursor: help;
}
</style>
