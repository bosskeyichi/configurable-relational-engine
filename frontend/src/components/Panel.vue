<template>
  <section class="ui-panel draft-panel" :class="{ flush: flush }">
    <header v-if="title || $slots.meta" class="ui-panel-head">
      <h2 class="ui-panel-title draft-origin">{{ title }}</h2>
      <div class="ui-panel-meta"><slot name="meta" /></div>
    </header>
    <slot />
  </section>
</template>

<script setup>
/**
 * 统一面板：描边无阴影 + h2 标题 + 可选右上元信息。
 * 设计规范 §4.4：标题前不放装饰图标；面板内不再套面板（两级 panel 会让描边互相打架）；
 * hover 不抬升——面板是容器，不是可点击对象，抬升会把注意力引到错误的地方。
 */
defineProps({
  title: { type: String, default: '' },
  // flush：表格类面板需要表格贴边，内边距交给表格自己
  flush: { type: Boolean, default: false }
})
</script>

<style scoped>
/* 面板上缘的标尺刻度：每 32px 一个短刻度，像图纸边缘的尺。
   画在 ::before 上，不占布局，也不压任何内容。
   必须写在 scoped 内：全局 .draft-panel::before 会被 scoped 的
   .ui-panel[data-v-xxx] 背景规则挤掉。 */
/* 圆角 14、内边距 20：参考 Formable / PearsDB / Wiza 的卡片都是「明显圆角 + 宽松内边距」。
 * 10px 在 1440 宽下几乎看不出弧度，视觉上仍是直角矩形；16px 内边距让卡片显局促。
 * 这两个值必须写在这里而不是全局 index.css——scoped 的 .ui-panel[data-v-xxx]
 * 特异性高于全局 .panel，改全局不会生效（这正是上一轮「改了看不出变化」的原因）。 */
.ui-panel {
  position: relative;
  background: var(--card);
  border: var(--line-1);
  border-radius: var(--r-lg);
  padding: 20px;
  min-width: 0;
  /* 面板入场：整块轻微上浮。用 animation 而不是 transition，
     因为这是「出现」不是「状态变化」，只在挂载时跑一次。 */
  animation: panel-in var(--dur-3) var(--ease-out) both;
}
.ui-panel.flush {
  padding: 20px 0 0;
}
.ui-panel.flush .ui-panel-head {
  padding: 0 20px;
}
.ui-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.ui-panel::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 8px;
  pointer-events: none;
  background-image: var(--draft-ruler-bg);
  background-size: 32px 8px;
  background-position: 8px 0;
  background-repeat: repeat-x;
  opacity: 0.5;
}
.ui-panel-title {
  margin: 0;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--ink-900);
}
.ui-panel-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
@media (max-width: 767px) {
  /* 标题行在窄屏换行：meta 里有日期选择器等定宽件，flex-shrink:0 会把它顶到
     414px，超出面板后在主区形成页面级横滚。换行后各占一行，宽度回到面板内。 */
  /* 用 .ui-panel .ui-panel-head 提高特异性：上面的 .ui-panel.flush .ui-panel-head
     是 (0,3,0)，只写 .ui-panel-head 的 (0,1,0) 会被它压住，flex-wrap 不生效。 */
  .ui-panel .ui-panel-head {
    flex-wrap: wrap;
    align-items: flex-start;
  }
  .ui-panel .ui-panel-meta {
    flex-shrink: 1;
    flex-wrap: wrap;
    flex-basis: 100%;
    min-width: 0;
  }
  /* 日期选择器是定宽 220px 的定宽件，窄屏下让它只占可用宽度 */
  .ui-panel .ui-panel-meta :deep(.el-input) {
    width: 100%;
  }
  .ui-panel {
    padding: 12px;
  }
  .ui-panel.flush {
    padding: 12px 0 0;
  }
  .ui-panel.flush .ui-panel-head {
    padding: 0 12px;
  }
}
</style>
