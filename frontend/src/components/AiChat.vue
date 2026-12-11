<template>
  <div class="ai-chat" :class="{ compact }">
    <div class="ai-head">
      <div class="ai-title">对话</div>
      <div class="ai-actions">
        <el-radio-group v-model="mode" size="small">
          <el-radio-button value="nl2sql">数据问答</el-radio-button>
          <el-radio-button v-if="studentId" value="portrait">{{ portraitLabel }}</el-radio-button>
        </el-radio-group>
        <button class="clear-btn" type="button" @click="clear">清空</button>
      </div>
    </div>

    <div ref="scrollEl" class="ai-body">
      <!-- 空态：一句引导 + 文字链接建议，禁 pill 墙（§4.5） -->
      <div v-if="!messages.length" class="ai-empty">
        <p class="empty-lead">用一句话描述你要看的数据，或者直接生成一份{{ portraitLabel }}。</p>
        <div class="suggest-list">
          <button v-for="q in suggestions" :key="q" type="button" class="suggest" @click="ask(q)">{{ q }}</button>
        </div>
      </div>

      <div v-for="(m, i) in messages" :key="m.key || i" class="msg" :class="m.role">
        <div class="bubble" :class="{ error: m.error }">
          <template v-if="m.role === 'user'">{{ m.text }}</template>

          <template v-else-if="m.kind === 'nl2sql' && m.data">
            <div class="explain">{{ m.data.explanation }}</div>
            <EChartsBase
              v-if="m.data.chartSuggestion && m.data.rows?.length"
              :option="chartOption(m.data)"
              height="200px"
            />
            <el-table :data="tableRows(m.data)" size="small" max-height="220" class="sql-table">
              <el-table-column v-for="c in m.data.columns" :key="c" :prop="c" :label="c" min-width="110" />
            </el-table>
            <div v-if="m.data.truncated" class="dim">结果超出上限，已截断显示</div>
            <el-collapse class="sql-collapse">
              <el-collapse-item title="查看语句" name="sql">
                <pre class="sql">{{ m.data.sql }}</pre>
              </el-collapse-item>
            </el-collapse>
            <div class="msg-meta">
              <span>已通过安全校验</span>
              <span>耗时 {{ m.data.execMs }}ms</span>
              <span>{{ m.data.rowCount }} 行</span>
              <span>模型 {{ m.data.modelUsed }}</span>
            </div>
          </template>

          <template v-else-if="m.kind === 'portrait' && m.data">
            <div class="report-title">{{ m.data.studentId }} {{ portraitLabel }}</div>
            <p class="report-text">{{ m.data.summary }}</p>
            <div class="report-block">
              <div class="report-h">亮点</div>
              <ul>
                <li v-for="(h, k) in m.data.highlights" :key="k">{{ h }}</li>
              </ul>
            </div>
            <div class="report-block">
              <div class="report-h">建议</div>
              <ul>
                <li v-for="(s, k) in m.data.suggestions" :key="k">{{ s }}</li>
              </ul>
            </div>
            <div class="msg-meta">
              <span v-for="row in metricRowsOf(m.data)" :key="row.key">{{ row.label }} {{ row.value }}</span>
              <span>数据截至 {{ m.data.dataAsOf }}</span>
            </div>
            <div class="disclaimer">{{ m.data.disclaimer }}</div>
          </template>

          <template v-else>{{ m.text }}</template>
        </div>
      </div>

      <div v-if="loading" class="msg assistant">
        <div class="bubble loading">
          <span class="loading-dot" aria-hidden="true"></span>
          正在生成，最长约 30 秒
        </div>
      </div>
    </div>

    <div class="ai-input">
      <el-input
        v-model="input"
        :placeholder="mode === 'nl2sql' ? queryPlaceholder : portraitPlaceholder"
        :disabled="loading"
        maxlength="200"
        @keyup.enter="send"
      />
      <el-button type="primary" :loading="loading" @click="send">发送</el-button>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import EChartsBase from './EChartsBase.vue'
import { aiApi } from '@/api'
import { CODE, CHART_COLOR } from '@/utils/constants'
import { fadeIn, highlightRow } from '@/motion'

/**
 * AI 对话（NL2SQL 与画像报告）
 * 约束：
 * - 问句 5–200 字
 * - 画像报告必须带免责声明（只注入真实指标）
 * - 安全校验拦截、超时、模型不可用都在消息流内给出结论与下一步，不吞错、不上错误码
 *
 * 动效（规范 §5.1）：新消息落位走 fadeIn（200ms，单元素无时序），
 * 不用 stagger——对话是高频交互，逐条错峰会让回复看起来慢半拍。
 */
const props = defineProps({
  studentId: { type: [String, Number], default: '' },
  compact: { type: Boolean, default: false },
  /* 场景口径由页面传入：示例问句、输入占位、报告叫法与指标标签。
   * 组件里不写死任何业务域的叫法——同一份组件会出现在学生端、员工端、医护端，
   * 写死校园口径会让读者以为数据串了场景。 */
  suggestions: { type: Array, default: () => [] },
  queryPlaceholder: { type: String, default: '' },
  portraitLabel: { type: String, default: '画像报告' },
  personLabel: { type: String, default: '成员' },
  metricsLabels: { type: Object, default: () => ({}) }
})

const mode = ref('nl2sql')
const input = ref('')
const loading = ref(false)
const messages = ref([])
const scrollEl = ref(null)

/* 示例问句由页面按当前场景传入；组件里没有场景时给中性问句，不冒充校园。 */
const NEUTRAL_SUGGESTIONS = ['成员人数分布', '综合评分前 10 的成员', '本月预警数量按规则分布', '本月规则命中数量分布']
const suggestions = computed(() => (props.suggestions?.length ? props.suggestions : NEUTRAL_SUGGESTIONS))
const queryPlaceholder = computed(() => props.queryPlaceholder || '例如：' + NEUTRAL_SUGGESTIONS[0])
const portraitLabel = computed(() => props.portraitLabel || '画像报告')
const portraitPlaceholder = computed(() => '点击发送，生成本人' + portraitLabel.value)

let seq = 0
const nextKey = () => 'm' + ++seq

function scrollBottom() {
  nextTick(() => {
    if (scrollEl.value) scrollEl.value.scrollTop = scrollEl.value.scrollHeight
    // 新消息淡入：只有最后一条需要落位，历史消息不动
    const bubbles = scrollEl.value?.querySelectorAll('.msg')
    const last = bubbles?.[bubbles.length - 1]
    if (last) fadeIn(last, { duration: 200, y: 0 })
  })
}
watch(messages, scrollBottom, { deep: true })

/* 报告里的指标行只显示当前场景认得的指标。
 * 医院场景不认 GPA，就不会出现「GPA 3.42」这种对不上口径的行。 */
function metricRowsOf(data) {
  const labels = props.metricsLabels || {}
  const snapshot = data?.metricsSnapshot || {}
  return Object.keys(labels)
    .filter((k) => labels[k] && snapshot[k] !== null && snapshot[k] !== undefined && snapshot[k] !== '')
    .map((k) => ({ key: k, label: labels[k], value: snapshot[k] }))
}

function tableRows(data) {
  if (!data?.rows || !data?.columns) return []
  return data.rows.map((row) => {
    const o = {}
    data.columns.forEach((c, i) => (o[c] = row[i]))
    return o
  })
}

function chartOption(data) {
  const rows = tableRows(data)
  const { x, y, type } = data.chartSuggestion || {}
  const categories = rows.map((r) => r[x])
  const values = rows.map((r) => Number(r[y]) || 0)
  const axisLabel = { rotate: 25, fontSize: 11, color: CHART_COLOR.axis }
  const splitLine = { lineStyle: { color: CHART_COLOR.grid } }
  if (type === 'line') {
    return {
      grid: { left: 48, right: 16, top: 24, bottom: 48 },
      xAxis: { type: 'category', data: categories, axisLabel, axisLine: { lineStyle: { color: CHART_COLOR.grid } } },
      yAxis: { type: 'value', axisLabel: { color: CHART_COLOR.axis, fontSize: 11 }, splitLine },
      series: [
        {
          type: 'line',
          smooth: true,
          data: values,
          symbol: 'none',
          lineStyle: { width: 1.5, color: CHART_COLOR.primary },
          areaStyle: { opacity: 0.08, color: CHART_COLOR.primary }
        }
      ]
    }
  }
  if (type === 'pie') {
    return {
      tooltip: { trigger: 'item' },
      color: [CHART_COLOR.primary, CHART_COLOR.contrast, CHART_COLOR.warn, CHART_COLOR.axis],
      series: [{ type: 'pie', radius: ['40%', '66%'], data: categories.map((c, i) => ({ name: c, value: values[i] })) }]
    }
  }
  return {
    grid: { left: 48, right: 16, top: 24, bottom: 64 },
    xAxis: { type: 'category', data: categories, axisLabel, axisLine: { lineStyle: { color: CHART_COLOR.grid } } },
    yAxis: { type: 'value', axisLabel: { color: CHART_COLOR.axis, fontSize: 11 }, splitLine },
    series: [{ type: 'bar', data: values, barMaxWidth: 26, itemStyle: { color: CHART_COLOR.primary, borderRadius: [2, 2, 0, 0] } }]
  }
}

async function ask(q) {
  input.value = q
  await send()
}

async function send() {
  const text = input.value.trim()
  if (mode.value === 'nl2sql' && !text) {
    ElMessage.warning('请先输入问题')
    return
  }
  if (mode.value === 'nl2sql' && (text.length < 5 || text.length > 200)) {
    ElMessage.warning('问句请控制在 5 到 200 字之间')
    return
  }
  if (mode.value === 'portrait' && !props.studentId) {
    ElMessage.warning('当前账号没有关联' + props.personLabel + '档案')
    return
  }

  messages.value.push({ key: nextKey(), role: 'user', text: mode.value === 'nl2sql' ? text : '生成本人' + portraitLabel.value })
  input.value = ''
  loading.value = true
  try {
    if (mode.value === 'nl2sql') {
      const data = await aiApi.nl2sql(text)
      messages.value.push({ key: nextKey(), role: 'assistant', kind: 'nl2sql', data })
    } else {
      const data = await aiApi.portraitReport(props.studentId)
      messages.value.push({ key: nextKey(), role: 'assistant', kind: 'portrait', data })
    }
  } catch (err) {
    if (err?.code) console.warn('[ai] 请求失败 code=' + err.code)
    let tip = '服务暂时不可用，请稍后再试。'
    if (err?.code === CODE.SQL_REJECTED) tip = '这句话生成的查询没有通过安全校验，已拦下。换个问法再试一次。'
    else if (err?.code === CODE.AI_TIMEOUT) tip = '这次推理超过了 30 秒仍未完成，请稍后重试。'
    else if (err?.code === CODE.AI_UNAVAILABLE) tip = '本地模型当前不可用，请联系管理员确认推理服务已启动。'
    else if (err?.code === CODE.PORTRAIT_NOT_READY) tip = '画像还在生成，等批处理跑完再试。'
    messages.value.push({ key: nextKey(), role: 'assistant', text: tip, error: true })
  } finally {
    loading.value = false
  }
}

function clear() {
  messages.value = []
}
</script>

<style scoped>
.ai-chat {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 420px;
  background: var(--card);
  border-radius: var(--r-md);
  overflow: hidden;
}
.ai-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: var(--line-1);
}
.ai-title {
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
}
.ai-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}
.clear-btn {
  border: none;
  background: transparent;
  color: var(--ink-500);
  font-size: 12px;
  cursor: pointer;
  padding: 4px;
  border-radius: var(--r-sm);
  transition: color var(--dur-1) var(--ease-out);
}
.clear-btn:hover {
  color: var(--accent);
}
.ai-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
  background: var(--paper);
}

/* 空态：一句引导 + 文字链接建议，禁 pill 墙 */
.ai-empty {
  padding: 24px 0;
}
.empty-lead {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-500);
}
.suggest-list {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}
.suggest {
  border: none;
  background: transparent;
  padding: 4px 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-700);
  cursor: pointer;
  border-bottom: 1px solid transparent;
  transition: color var(--dur-1) var(--ease-out), border-color var(--dur-1) var(--ease-out);
}
.suggest:hover {
  color: var(--accent);
  border-bottom-color: var(--accent);
}

.msg {
  display: flex;
  margin-bottom: 12px;
}
.msg.user {
  justify-content: flex-end;
}
.bubble {
  max-width: 78%;
  padding: 8px 12px;
  border-radius: var(--r-md);
  font-size: 13px;
  line-height: 20px;
  background: var(--card);
  border: var(--line-1);
}
.msg.user .bubble {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--on-accent);
}
.bubble.loading {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--ink-500);
}
/* 等待点：只做透明度呼吸，且是一次性的静态色差兜底（reduced-motion 下仍可读） */
.loading-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--accent);
  flex: 0 0 6px;
}
/* 错误消息：左缘 2px 语义竖线，不弹 toast、不带符号装饰（§4.7） */
.bubble.error {
  border-left: 2px solid var(--danger);
  border-radius: 0 var(--r-md) var(--r-md) 0;
  color: var(--ink-700);
}
.msg-meta {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 8px;
  /* micro：耗时 / 行数 / 模型名等角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.dim {
  margin-top: 8px;
  /* micro：截断提示角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.explain {
  font-weight: 600;
  margin-bottom: 8px;
}
.sql-table {
  margin-top: 8px;
}
.sql-collapse {
  margin-top: 8px;
  border-top: none;
}
.sql {
  background: var(--void-900);
  color: var(--snow-2);
  padding: 8px 12px;
  border-radius: var(--r-sm);
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 18px;
  overflow-x: auto;
  white-space: pre-wrap;
  word-break: break-all;
  margin: 0;
}
.report-title {
  font-weight: 600;
  margin-bottom: 8px;
}
.report-text {
  margin: 0 0 8px;
}
.report-block {
  margin-bottom: 8px;
}
.report-h {
  font-weight: 600;
  font-size: 12px;
  color: var(--ink-700);
}
.report-block ul {
  margin: 4px 0 0;
  padding-left: 16px;
  color: var(--ink-700);
}
.disclaimer {
  margin-top: 12px;
  border-left: 2px solid var(--warn);
  background: var(--accent-tint);
  padding: 8px 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-700);
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
}
.ai-input {
  display: flex;
  gap: 8px;
  padding: 12px 16px;
  border-top: var(--line-1);
  background: var(--card);
}
</style>
