<template>
  <el-popover placement="bottom-end" :width="340" trigger="click" @show="onShow">
    <template #reference>
      <el-badge :value="notify.unreadTotal" :hidden="!notify.unreadTotal" :max="99">
        <button class="icon-btn" type="button" aria-label="消息中心">
          <el-icon :size="16"><Bell /></el-icon>
        </button>
      </el-badge>
    </template>

    <div class="nc">
      <div class="nc-head">
        <span>消息</span>
        <button class="link-btn" type="button" @click="readAll">全部标为已读</button>
      </div>
      <el-tabs v-model="tab" @tab-change="onShow">
        <el-tab-pane label="全部" name="ALL" />
        <el-tab-pane :label="'预警 ' + (notify.unread.byType.WARNING || 0)" name="WARNING" />
        <el-tab-pane label="通知" name="NOTICE" />
      </el-tabs>
      <el-scrollbar max-height="320px">
        <div v-if="!filtered.length" class="nc-empty">
          <p class="nc-empty-title">暂无消息</p>
          <p class="nc-empty-desc">有新的预警与通知时会出现在这里。</p>
        </div>
        <div v-for="m in filtered" :key="m.msgId" class="nc-item" :class="{ unread: !m.read }" @click="onItem(m)">
          <div class="nc-item-head">
            <span class="nc-type" :class="{ danger: m.msgType === 'WARNING' }">{{ typeText(m.msgType) }}</span>
            <span class="nc-time">{{ relative(m.createdAt) }}</span>
          </div>
          <div class="nc-title">{{ m.title }}</div>
          <div class="nc-content">{{ m.content }}</div>
        </div>
      </el-scrollbar>
    </div>
  </el-popover>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useNotifyStore } from '@/stores/notify'
import { relative } from '@/utils/format'

/**
 * 消息中心：popover 内的一行式列表。
 * 设计规范 §4.3 行规则：hover 走 --accent-tint，行间 hairline，不用卡片包裹每条消息；
 * 未读靠左侧 2px 强调竖线区分，不只靠底色（reduced-motion 与色觉障碍下都要能分辨）。
 */
const notify = useNotifyStore()
const router = useRouter()
const tab = ref('ALL')

const filtered = computed(() => {
  if (tab.value === 'ALL') return notify.messages
  return notify.messages.filter((m) => m.msgType === tab.value)
})

function typeText(t) {
  return t === 'WARNING' ? '预警' : t === 'NOTICE' ? '通知' : '系统'
}

function onShow() {
  notify.fetchMessages()
}
async function readAll() {
  await notify.markAllRead(tab.value === 'ALL' ? undefined : tab.value)
}
async function onItem(m) {
  if (!m.read) await notify.markRead(m.msgId)
  if (m.msgType === 'WARNING') router.push('/admin/warnings')
}
</script>

<style scoped>
.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-700);
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.icon-btn:hover {
  background: var(--ink-100);
}
.nc-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
}
.link-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
}
.nc-empty {
  padding: 24px 0;
  text-align: center;
}
.nc-empty-title {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.nc-empty-desc {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 18px;
  /* 空态说明是可读文字，不是禁用态（§2.2） */
  color: var(--ink-500);
}
.nc-item {
  padding: 8px;
  border-bottom: var(--line-1);
  border-left: 2px solid transparent;
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.nc-item:last-child {
  border-bottom: none;
}
.nc-item:hover {
  background: var(--accent-tint);
}
/* 未读：左侧强调竖线 + 标题加粗。底色不算数——色觉障碍与打印场景下底色会消失 */
.nc-item.unread {
  border-left-color: var(--accent);
}
.nc-item.unread .nc-title {
  font-weight: 600;
}
.nc-item-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.nc-type {
  /* micro：消息类型角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.nc-type.danger {
  color: var(--danger);
  font-weight: 600;
}
.nc-time {
  /* micro：相对时间戳 */
  font-size: 11px;
  line-height: 16px;
  /* 时间戳是可读信息：11px 已经偏小，灰度不能再降到 2.61:1（§2.2） */
  color: var(--ink-500);
}
.nc-title {
  font-size: 13px;
  line-height: 20px;
  margin-top: 2px;
}
.nc-content {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  margin-top: 2px;
}
</style>
