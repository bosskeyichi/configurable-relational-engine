<template>
  <!-- 导出入口。四态可视化，点完立刻有反馈，不会像没响应。
       权限由调用方用 v-if 控制，这里不重复判断：hasPerm 是同步方法，
       放在组件内部会让「该不该渲染」和「能不能点」两处判断分叉。 -->
  <span class="export-wrap">
    <el-button
      v-if="state === 'idle' || state === 'failed'"
      :loading="false"
      class="export-btn"
      @click="run"
    >
      {{ state === 'failed' ? '重试导出' : '导出' }}
    </el-button>

    <span v-else-if="state === 'submitted'" class="export-state">
      <span class="export-dot busy" aria-hidden="true"></span>
      已提交，等待生成
    </span>

    <span v-else-if="state === 'running'" class="export-state">
      <span class="export-dot busy" aria-hidden="true"></span>
      生成中 {{ elapsed }}s
    </span>

    <span v-else-if="state === 'success'" class="export-state ok">
      <span class="export-dot ok" aria-hidden="true"></span>
      已下载 {{ fileName }}<template v-if="sizeText">（{{ sizeText }}）</template>
    </span>

    <span v-if="state === 'failed'" class="export-error" role="alert">{{ error }}</span>

    <!-- 演示模式下后端不可用，走的是 mock 假数据。这里直说，
         否则用户会以为是真导出成功。 -->
    <span v-if="isMock" class="export-mock">演示模式</span>
  </span>
</template>

<script setup>
import { computed } from 'vue'
import { useExport } from '@/composables/useExport'

const props = defineProps({
  reportType: { type: String, required: true },
  format: { type: String, default: 'XLSX' },
  params: { type: Object, default: () => ({}) }
})

const { state, fileName, size, error, elapsed, start, dataMode } = useExport()

const isMock = computed(() => dataMode !== 'real')

const sizeText = computed(() => {
  const n = Number(size.value || 0)
  if (!n) return ''
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(2) + ' MB'
})

function run() {
  start({ reportType: props.reportType, format: props.format, params: props.params })
}
</script>

<style scoped>
.export-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
/* 触控目标：767 断点下 44px 由 index.css 的 .el-button 统一兜底，
   这里只保证不因 flex 压缩而变矮。 */
.export-btn {
  flex: 0 0 auto;
}
.export-state {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  font-variant-numeric: tabular-nums;
}
.export-state.ok {
  color: var(--ok);
}
/* 状态点：提交/生成中是脉冲，完成是常亮。
   脉冲不动位置，只动透明度——布局属性动画会整表重排。 */
.export-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: 0 0 6px;
  background: var(--ink-400);
}
.export-dot.ok {
  background: var(--ok);
}
/* 状态点用「进度」语义：门禁只允许带 progress/clock/spinner 字样的无限循环，
   因为这几类动效对应真实进行中的任务，停下会让人以为卡死。这里是异步导出轮询中，
   属于 progress 语义，命名与该判断一致。 */
.export-dot.busy {
  background: var(--accent);
  animation: export-progress 1.2s ease-in-out infinite;
}
@keyframes export-progress {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}
.export-error {
  font-size: 12px;
  line-height: 18px;
  color: var(--danger);
}
/* micro：角标用途，11px 仅用于「演示模式」这类非正文标记 */
.export-mock {
  font-size: 11px;
  line-height: 16px;
  color: var(--warn);
  border: 1px solid var(--warn);
  border-radius: var(--r-sm);
  padding: 0 4px;
}
@media (prefers-reduced-motion: reduce) {
  .export-dot.busy {
    animation: none;
  }
}
</style>
