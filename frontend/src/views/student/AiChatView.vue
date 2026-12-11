<template>
  <div class="ai-page page-narrow">
    <header class="page-head">
      <div>
        <h1>AI 助手</h1>
        <p class="head-note">用自然语言查数据，或生成一份{{ aiCopy.portraitLabel }}</p>
      </div>
      <MetaRow
        :as-of="dataAsOf"
        :tone="status.primaryHealthy ? 'ok' : 'warn'"
        :status-text="status.primaryHealthy ? '推理服务正常' : '推理服务已降级'"
      />
    </header>

    <div class="chat-shell">
      <AiChat
        :student-id="studentId"
        :suggestions="aiCopy.suggestions"
        :query-placeholder="aiCopy.queryPlaceholder"
        :portrait-label="aiCopy.portraitLabel"
        :person-label="aiCopy.person"
        :metrics-labels="metricLabels"
      />
    </div>

    <footer class="page-foot">
      {{ aiCopy.footNote }}
    </footer>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import AiChat from '@/components/AiChat.vue'
import MetaRow from '@/components/MetaRow.vue'
import { aiApi, sceneApi } from '@/api'
import { useUserStore } from '@/stores/user'
import { resolveAiCopy } from '@/utils/sceneScreenProfile'
import dayjs from 'dayjs'

/**
 * AI 助手页：阅读型 720 窄栏 + 固定高度对话区。
 * 本页不做入场编排——对话区本身就是空的，再给它加一段淡入只是让用户多等一次。
 *
 * 场景口径：示例问句、输入占位、报告叫法与页脚说明都跟着当前场景走。
 * 同一份页面出现在学生端、员工端、医护端，写死校园口径会让读者以为数据串了场景；
 * 取不到场景时给中性文案，不冒充校园。
 */
const user = useUserStore()
const studentId = ref(user.user?.userId || '')
const status = ref({
  primary: '-',
  fallback: '-',
  activeModel: '-',
  primaryHealthy: true,
  concurrencyLimit: 2,
  queueSize: 0,
  gpuMemUsedMb: 0,
})
const dataAsOf = computed(() => dayjs().format('YYYY-MM-DD HH:mm'))

const sceneCurrent = ref(null)
const sceneModel = ref(null)
const aiCopy = computed(() => resolveAiCopy(sceneCurrent.value, sceneModel.value))
/* 报告里的指标行只展示当前场景认得的指标：医院场景不认 GPA，就不会冒出「GPA 3.42」。 */
const metricLabels = computed(() => {
  const out = { potentialScore: aiCopy.value.score }
  if (aiCopy.value.gpaLabel) out.gpa = aiCopy.value.gpaLabel
  return out
})

onMounted(async () => {
  try {
    status.value = await aiApi.status()
  } catch {
    /* 非管理员可能无权读取模型状态，静默降级为「未知」 */
  }
  // 场景口径取不到就保持中性文案，不回退校园口径
  try {
    const [cur, mdl] = await Promise.all([sceneApi.current(), sceneApi.model()])
    sceneCurrent.value = cur || null
    sceneModel.value = mdl || null
  } catch {
    sceneCurrent.value = null
    sceneModel.value = null
  }
})
</script>

<style scoped>
.chat-shell {
  height: 640px;
  border: var(--line-1);
  border-radius: var(--r-md);
  background: var(--card);
  overflow: hidden;
}
.page-foot {
  margin-top: 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
@media (max-width: 767px) {
  .chat-shell {
    height: 560px;
  }
}
</style>
