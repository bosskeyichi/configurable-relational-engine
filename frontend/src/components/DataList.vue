<template>
  <ul class="data-list" :class="{ void: dark }">
    <li v-for="(it, i) in items" :key="it.key ?? it.title ?? i" class="dl-row" :class="{ clickable: clickable }">
      <span v-if="indexed" class="dl-index tnum">{{ String(i + 1).padStart(2, '0') }}</span>
      <span v-if="it.tone" class="dl-dot" :class="'tone-' + it.tone" aria-hidden="true"></span>
      <div class="dl-main">
        <div class="dl-title">{{ it.title }}</div>
        <div v-if="it.sub" class="dl-sub">{{ it.sub }}</div>
        <div v-if="it.weight !== undefined && it.weight !== null" class="dl-bar">
          <!-- 权重条用 scaleX 承载进度：宽度动画会触发布局，且与相邻行一起重排（§5.7） -->
          <span class="dl-bar-fill" :style="{ transform: 'scaleX(' + barScale(it.weight) + ')' }"></span>
        </div>
      </div>
      <div class="dl-side">
        <span v-if="it.value !== undefined && it.value !== null" class="dl-value tnum">{{ it.value }}</span>
        <span v-if="it.unit" class="dl-unit">{{ it.unit }}</span>
      </div>
    </li>
    <li v-if="!items.length" class="dl-empty">
      <p class="dl-empty-text">{{ empty }}</p>
    </li>
  </ul>
</template>

<script setup>
/**
 * hairline 行分隔列表：行首序号或状态点 + 主文字 + 右侧对齐数字 + 可选权重细条。
 * 设计规范 §4.4：替代 pill 墙与卡片网格；去色后仍能靠序号、字号与右对齐读出层级。
 */
const props = defineProps({
  items: { type: Array, default: () => [] },
  indexed: { type: Boolean, default: true },
  clickable: { type: Boolean, default: false },
  dark: { type: Boolean, default: false },
  empty: { type: String, default: '暂无数据' },
  maxWeight: { type: Number, default: 1 }
})

/** 归一化到 0–1，交给 scaleX；不做百分号字符串拼接，避免被当成宽度动画。 */
function barScale(w) {
  const n = Math.max(0, Math.min(1, Number(w) / (props.maxWeight || 1)))
  return Number.isFinite(n) ? n.toFixed(4) : 0
}
</script>

<style scoped>
.data-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.dl-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
  border-bottom: 1px solid var(--ink-200);
}
.dl-row:last-child {
  border-bottom: none;
}
.dl-row.clickable {
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.dl-row.clickable:hover {
  background: var(--accent-tint);
}
.dl-index {
  width: 24px;
  flex: 0 0 24px;
  /* micro：序号角标 */
  font-size: 11px;
  line-height: 16px;
  /* 序号是行内的可读信息（2.61:1 的 --ink-400 只留给禁用与占位，§2.2） */
  color: var(--ink-500);
}
.dl-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: 0 0 8px;
}
.dl-dot.tone-ok {
  background: var(--ok);
}
.dl-dot.tone-warn {
  background: var(--warn);
}
.dl-dot.tone-danger {
  background: var(--danger);
}
.dl-dot.tone-neutral {
  background: var(--ink-400);
}
.dl-main {
  flex: 1;
  min-width: 0;
}
.dl-title {
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-900);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dl-sub {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dl-bar {
  height: 2px;
  background: var(--ink-100);
  margin-top: 4px;
  border-radius: var(--r-full);
  overflow: hidden;
}
.dl-bar-fill {
  display: block;
  height: 100%;
  width: 100%;
  background: var(--accent);
  border-radius: var(--r-full);
  transform-origin: left center;
  transition: transform var(--dur-3) var(--ease-out);
}
.dl-side {
  display: flex;
  align-items: baseline;
  gap: 2px;
  flex: 0 0 auto;
}
.dl-value {
  font-size: 13px;
  font-weight: 500;
  color: var(--accent);
}
.dl-unit {
  /* micro：单位角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.dl-empty {
  padding: 24px 0;
  text-align: center;
}
.dl-empty-text {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.data-list.void .dl-row {
  border-bottom-color: var(--void-700);
}
.data-list.void .dl-title {
  color: var(--snow-1);
}
.data-list.void .dl-sub,
.data-list.void .dl-index,
.data-list.void .dl-unit,
.data-list.void .dl-empty-text {
  color: var(--snow-3);
}
.data-list.void .dl-bar {
  background: var(--void-700);
}
.data-list.void .dl-bar-fill {
  background: var(--glow);
}
.data-list.void .dl-value {
  color: var(--glow);
}
</style>
