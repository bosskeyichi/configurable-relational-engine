<template>
  <div class="meta-row">
    <StatusDot v-if="tone" :tone="tone" :text="statusText" />
    <span v-if="asOf" class="as-of">数据截至 {{ dt(asOf) }}</span>
    <span v-if="note" class="meta-note">{{ note }}</span>
  </div>
</template>

<script setup>
/**
 * 数据截至 + 状态 + 说明，一行 caption 灰字。
 * 句式固定「数据截至 MM-DD HH:mm」，与 AsOfTag 保持同一口径；
 * 这里的 note 只放一句业务说明，不放实现口径与技术细节（规范 §1.3 第 12 条）。
 */
import StatusDot from './StatusDot.vue'
import { dt } from '@/utils/format'

defineProps({
  asOf: { type: [String, Number], default: '' },
  tone: { type: String, default: '' },
  statusText: { type: String, default: '' },
  note: { type: String, default: '' }
})
</script>

<style scoped>
.meta-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  /* micro：时间戳与角标行 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.meta-note {
  color: var(--ink-500);
}
</style>
