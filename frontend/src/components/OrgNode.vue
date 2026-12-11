<template>
  <div class="org-node">
    <button
      v-if="hasKids"
      type="button"
      class="org-card"
      :class="{ open: isOpen(node.id) }"
      :aria-expanded="isOpen(node.id)"
      :aria-controls="childrenId"
      :aria-label="node.name + '，展开或收起下属'"
      @click="onClick"
    >
      <span class="oc-mark" aria-hidden="true">{{ initial }}</span>
      <span class="oc-text">
        <span class="oc-name">{{ node.name }}</span>
        <span v-if="node.title" class="oc-meta">{{ node.title }}</span>
      </span>
      <span class="oc-count">{{ isOpen(node.id) ? '−' : '+' }}{{ node.children.length }}</span>
    </button>
    <div v-else class="org-card leaf">
      <span class="oc-mark" aria-hidden="true">{{ initial }}</span>
      <span class="oc-text">
        <span class="oc-name">{{ node.name }}</span>
        <span v-if="node.title" class="oc-meta">{{ node.title }}</span>
      </span>
    </div>

    <ul v-if="hasKids && isOpen(node.id)" :id="childrenId" class="org-children" role="group">
      <li v-for="c in node.children" :key="c.id" class="org-child">
        <OrgNode :node="c" :collapsed="collapsed" @toggle="$emit('toggle', $event)" />
      </li>
    </ul>
  </div>
</template>

<script setup>
import { computed } from 'vue'

/* 递归组件必须显式声明 name，否则 <OrgNode> 自引用解析不到，子级会静默不渲染。 */
defineOptions({ name: 'OrgNode' })

const props = defineProps({
  node: { type: Object, required: true },
  collapsed: { type: Object, required: true },
})

const emit = defineEmits(['toggle'])

const hasKids = computed(() => (props.node.children || []).length > 0)
const initial = computed(() => Array.from(String(props.node.name || '·'))[0] || '·')
const childrenId = computed(() => {
  const id = String(props.node.id ?? '').replace(/[^A-Za-z0-9_-]/g, '')
  return 'org-children-' + (id || 'node')
})

function isOpen(id) {
  return !props.collapsed.has(id)
}

function onClick() {
  if (hasKids.value) emit('toggle', props.node.id)
}
</script>

<style scoped>
/* 递归节点的样式必须随组件走：父级 scoped 样式到不了子节点内部。 */
.org-children {
  list-style: none;
  margin: 0 0 0 24px;
  padding: 0 0 0 16px;
  border-left: 1px solid var(--ink-200);
}

.org-child {
  list-style: none;
}

.org-node {
  margin: 8px 0;
}

.org-card {
  display: flex;
  align-items: center;
  width: 100%;
  max-width: 360px;
  gap: 8px;
  padding: 12px 16px;
  border: var(--line-1);
  border-radius: var(--r-md);
  background: var(--card);
  box-shadow: var(--shadow-1);
  color: var(--ink-900);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color var(--dur-2) var(--ease), box-shadow var(--dur-2) var(--ease);
}

.org-card:hover {
  border-color: var(--ink-400);
}

.org-card:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.org-card.open {
  border-color: var(--accent);
  box-shadow: var(--shadow-2), inset 2px 0 0 var(--accent);
}

.org-card.leaf {
  cursor: default;
}

.oc-mark {
  display: grid;
  flex: 0 0 28px;
  width: 28px;
  height: 28px;
  place-items: center;
  border-radius: var(--r-sm);
  background: var(--accent-tint);
  color: var(--ink-700);
  font-size: 12px;
  font-weight: 600;
  line-height: 20px;
}

.oc-text {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 4px;
}

.oc-name {
  overflow: hidden;
  color: var(--ink-900);
  font-size: 13px;
  font-weight: 600;
  line-height: 20px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.oc-meta {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 20px;
}

.oc-count {
  margin-left: auto;
  color: var(--ink-500);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  line-height: 20px;
  white-space: nowrap;
}
</style>
