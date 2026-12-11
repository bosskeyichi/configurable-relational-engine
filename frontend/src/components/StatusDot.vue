<template>
  <span class="status-dot" :class="'tone-' + tone">
    <i class="dot" aria-hidden="true"></i>
    <span class="txt">{{ text }}</span>
  </span>
</template>

<script setup>
/**
 * 8px 语义色圆点 + 文字：替代状态列的彩色 tag。
 * 去色后仍能靠圆点位置与文字读出状态，不依赖颜色区分（无障碍底线）。
 * 对比度约束（规范 §2.2）：--ok/--warn 只有 3.4:1，所以这里的文字最小 12px 且必须是状态词本身，
 * 不承载正文信息。
 */
defineProps({
  tone: { type: String, default: 'neutral' }, // ok | warn | danger | neutral
  text: { type: String, default: '' }
})
</script>

<style scoped>
.status-dot {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-700);
  white-space: nowrap;
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: 0 0 8px;
  background: var(--ink-400);
}
.tone-ok .dot {
  background: var(--ok);
}
.tone-warn .dot {
  background: var(--warn);
}
.tone-danger .dot {
  background: var(--danger);
}
/* --ok/--warn 只到 3.4:1：状态词用 600 字重补足可读性，正文级信息一律不放这里 */
.tone-ok .txt {
  color: var(--ok);
  font-weight: 600;
}
.tone-warn .txt {
  color: var(--warn);
  font-weight: 600;
}
.tone-danger .txt {
  color: var(--danger);
}
</style>
