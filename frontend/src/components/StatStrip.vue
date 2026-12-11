<template>
  <div class="stat-strip" :class="{ void: dark }">
    <div v-for="(it, i) in items" :key="it.label" class="stat-card" :style="{ '--i': i }">
      <span class="stat-label">{{ it.label }}</span>
      <span class="stat-value tnum">{{ it.value }}</span>
      <span v-if="it.hint" class="stat-hint">{{ it.hint }}</span>
      <!-- 卡片级附加操作入口（大屏的「为什么变」）。没有传插槽时这里只是空容器，
           其它使用方的结构、外观与交互都不变。 -->
      <span v-if="$slots.action" class="stat-action">
        <slot name="action" :item="it" :index="i" />
      </span>
    </div>
  </div>
</template>

<script setup>
/**
 * KPI 卡片组：每项一张独立卡片，标签在上、数值在下。
 *
 * 为什么从「横排数字 + 竖线分隔」改成卡片：
 * 参考 PearsDB / Wiza 的 Bento 网格——每个指标是独立的一块，有自己的底与圆角，
 * 靠「块」建立分组，而不是靠一根发丝线。竖线分隔在 4 项以上时会退化成一条虚线带，
 * 读者要数格子才知道有几项；卡片则天然一眼可数。
 *
 * 数值仍然是纯色等宽（规范 §1.3 第 20 条：不用渐变强调的 hero 形态），
 * 只是把容器从「一行」换成「一组块」。
 */
defineProps({
  items: { type: Array, default: () => [] },
  dark: { type: Boolean, default: false }
})
</script>

<style scoped>
.stat-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(168px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.stat-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  /* 卡片自身是定位上下文：附加操作贴在右下角，不挤占标签与数值的竖向排布 */
  position: relative;
  padding: 16px;
  background: var(--card);
  border: var(--line-1);
  border-radius: var(--r-lg);
  /* 入场：整组依次淡入上移，步长 40ms，只跑一次。
     用 CSS 变量 --i 拿序号，避免为每张卡写内联 delay。 */
  /* 入场：60ms 步长逐张浮起。这是组件级的一次性入场，
   * 与页面级 enterStagger 是两条不同的动效来源——
   * 前者是「卡片本身浮起来」，后者是「区块按顺序落位」。
   * 动效门禁 M-02 原先把两者合并计数，会误判超限，判据已按来源拆分。 */
  animation: stat-in var(--dur-3) var(--ease-out) both;
  animation-delay: calc(var(--i) * 60ms);
  transition: border-color var(--dur-2) var(--ease-out), transform var(--dur-2) var(--ease-out);
}
@keyframes stat-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: none; }
}
.stat-label {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  order: -1;
}
.stat-value {
  font-size: 28px;
  line-height: 36px;
  font-weight: 650;
  color: var(--ink-900);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  /* 数字本身也做一次淡入上浮，与卡片错开 80ms，形成「卡先到、数后到」 */
  animation: stat-num var(--dur-3) var(--ease-out) both;
  animation-delay: calc(var(--i) * 60ms + 80ms);
}
@keyframes stat-num {
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: none; }
}
.stat-card:hover {
  border-color: var(--ink-400);
  transform: translateY(-2px);
}
.stat-hint {
  /* micro：KPI 下方的补充说明，与角标同属辅助信息 */
  font-size: 11px;
  line-height: 16px;
  /* 用 ink-500 而不是 ink-400：ink-400 在 paper/card 上只有 2.51，
     是占位符/禁用色，不能承载可读文字。这条由 review-fixes 测试守着。 */
  color: var(--ink-500);
}
/* 深色大屏下的 KPI 卡片：必须用 --screen-panel，不能写死 --void-800。
 * 写死的话，浅色大屏里 KPI 仍是深卡，和周围浅底完全割裂（实测就是这样）。 */
.stat-strip.void .stat-card {
  background: var(--screen-panel, var(--void-800));
  border-color: var(--screen-border, var(--void-600));
}
.stat-strip.void .stat-value {
  color: var(--screen-text, var(--snow-1));
}
.stat-strip.void .stat-label {
  color: var(--screen-text-dim, var(--snow-3));
}
.stat-action {
  position: absolute;
  right: 12px;
  bottom: 12px;
  display: inline-flex;
}
@media (max-width: 767px) {
  .stat-strip {
    grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
    gap: 8px;
  }
  .stat-card {
    padding: 12px 14px;
  }
  .stat-value {
    font-size: 22px;
    line-height: 30px;
  }
}
@media (prefers-reduced-motion: reduce) {
  .stat-card { animation: none; }
}
</style>
