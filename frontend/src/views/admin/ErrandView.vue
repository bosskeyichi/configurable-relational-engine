<template>
  <div ref="rootEl" class="errand-page page">
    <header class="page-head">
      <div>
        <h1>跑腿代办</h1>
        <p class="head-note">发布 → 接单 → 取件 → 送达 → 确认，五段时间戳事件流</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneOk ? '跑腿代办场景' : '当前场景不支持'" />
    </header>

    <div v-if="!sceneOk" class="state-block">
      <p class="state-title">当前场景不是跑腿代办</p>
      <p class="state-desc">
        跑腿流程属于 service-errand 场景包，当前生效的是 {{ currentScene || 'campus' }}。
        这一页用来验证「同一套引擎换配置即可承载第二个业务流程」——
        实体、事件、规则全部来自场景配置，代码里没有写死跑腿这两个字。
      </p>
      <div class="switch-inline">
        <label class="si-field">
          <span class="si-label">运维令牌</span>
          <el-input v-model="switchToken" type="password" show-password placeholder="X-Internal-Token" autocomplete="off" />
        </label>
        <el-button type="primary" :loading="switching" @click="switchToErrand">切到跑腿场景</el-button>
      </div>
      <p v-if="switchMsg" class="si-msg" :class="{ err: switchErr }">{{ switchMsg }}</p>
    </div>

    <template v-else>
      <div class="tool-row">
        <label class="e-field">
          <span class="e-label">跑腿单号</span>
          <el-input v-model="taskId" placeholder="如 ER-001" />
        </label>
        <el-button :loading="statusLoading" @click="loadStatus">查当前进度</el-button>
        <span v-if="status" class="e-status">{{ statusText }}</span>
      </div>

      <!-- 时间轴：五段事件按发生顺序排列，已发生的点亮 -->
      <ol class="timeline">
        <li
          v-for="(s, i) in steps"
          :key="s.key"
          class="tl-item"
          :class="{ done: stepDone(s.key), ready: stepReady(s.key) }"
          :style="{ '--i': i }"
        >
          <span class="tl-dot" aria-hidden="true"></span>
          <div class="tl-body">
            <div class="tl-head">
              <span class="tl-name">{{ s.name }}</span>
              <span v-if="stepDone(s.key)" class="tl-time">{{ s.doneNote || '已完成' }}</span>
            </div>
            <p class="tl-desc">{{ s.desc }}</p>

            <div v-if="stepReady(s.key)" class="tl-form">
              <label v-for="f in s.fields" :key="f.key" class="tl-field">
                <span class="tl-label">{{ f.label }}</span>
                <el-input v-model="forms[s.key][f.key]" :placeholder="f.placeholder" size="small" />
              </label>
              <el-button
                type="primary"
                size="small"
                :loading="busy === s.key"
                @click="submit(s.key)"
              >
                {{ s.action }}
              </el-button>
            </div>
          </div>
        </li>
      </ol>

      <div v-if="lastResult" class="result-block" :class="{ err: lastResult.error }">
        <p class="rb-title">{{ lastResult.error ? '这一步没有成功' : '这一步完成了' }}</p>
        <p class="rb-desc">{{ lastResult.message }}</p>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import MetaRow from '@/components/MetaRow.vue'
import { orderApi, sceneApi } from '@/api'
import { enterStagger } from '@/motion/gsap'

const rootEl = ref(null)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const currentScene = ref('')
const abilities = ref([])
const taskId = ref('')
const status = ref(null)
const statusLoading = ref(false)
const busy = ref('')
const lastResult = ref(null)
const switchToken = ref('')
const switching = ref(false)
const switchMsg = ref('')
const switchErr = ref(false)

async function switchToErrand() {
  if (!switchToken.value.trim()) { switchMsg.value = '先填运维令牌'; switchErr.value = true; return }
  switching.value = true
  switchMsg.value = ''
  switchErr.value = false
  try {
    await sceneApi.switchScene(
      { sceneId: 'service-errand', operator: 'errand-page', reason: 'switch-from-errand' },
      switchToken.value.trim()
    )
    switchMsg.value = '已切到跑腿场景，这一页马上就能用。'
    currentScene.value = 'service-errand'
  } catch (err) {
    switchErr.value = true
    switchMsg.value = (err?.code ? '[' + err.code + '] ' : '') + (err?.userMessage || '切换失败')
  } finally {
    switching.value = false
  }
}

/* 同 OrdersView：能力来自后端 abilities 清单，不按场景 id 判。 */
const sceneOk = computed(() =>
  Array.isArray(abilities.value)
    ? abilities.value.includes('errand')
    : currentScene.value === 'service-errand'
)

const statusText = computed(() => ({
  published: '已发布，等待接单',
  accepted: '已接单，等待取件',
  picked: '已取件，配送中',
  delivered: '已送达，待确认',
  confirmed: '已确认，流程结束',
  cancelled: '已取消'
}[status.value?.status] || status.value?.status || '未知状态'))

const forms = reactive({
  // 经纬度是发布接口必填项，留空会 40001「lng 必须是有限数值」
  publish: {
    title: '', description: '', pickupStation: '', deliverStation: '',
    requesterId: '', skillCode: 'ERRAND', budget: '15', areaCode: 'A',
    lng: '116.3975', lat: '39.9087'
  },
  accept: { workerId: '', quotePrice: '15' },
  pick: { workerId: '', code: 'PK-001' },
  deliver: { workerId: '', photoUrl: '' },
  confirm: { requesterId: '' }
})

/* 五段流程：与 service-errand 场景包的事件定义一一对应。
 * 每段只有前一段完成后才放开，避免用户跳步把状态机打乱。 */
const steps = [
  {
    key: 'publish', name: '发布', action: '发布跑腿单',
    desc: '委托人发出跑腿需求，写入任务事件。',
    fields: [
      // 跑腿的核心信息是「取什么、送到哪」，之前只有委托人+金额+坐标，
      // 接单的人看不出这单要干什么
      { key: 'title', label: '跑腿事项', placeholder: '如 取快递送到宿舍' },
      { key: 'description', label: '详细说明', placeholder: '取件点特征、注意事项、联系电话等' },
      { key: 'pickupStation', label: '取件点', placeholder: '如 菜鸟驿站' },
      { key: 'deliverStation', label: '送达点', placeholder: '如 3 号宿舍楼下' },
      { key: 'requesterId', label: '委托人', placeholder: '如 20210001' },
      { key: 'budget', label: '酬劳', placeholder: '15' },
      { key: 'lng', label: '经度', placeholder: '116.3975' },
      { key: 'lat', label: '纬度', placeholder: '39.9087' }
    ]
  },
  {
    key: 'accept', name: '接单', action: '接单',
    desc: '跑腿者认领，产生接单关系；同一单只能被一人接。',
    fields: [
      { key: 'workerId', label: '跑腿者', placeholder: '如 20210002' },
      { key: 'quotePrice', label: '报价', placeholder: '15' }
    ]
  },
  {
    key: 'pick', name: '取件', action: '确认取件',
    desc: '跑腿者到达取件点，记录取件时间戳。',
    fields: [
      { key: 'workerId', label: '跑腿者', placeholder: '如 20210002' },
      { key: 'code', label: '取件码', placeholder: 'PK-001' }
    ]
  },
  {
    key: 'deliver', name: '送达', action: '确认送达',
    desc: '送达收件点，可附凭证照片；此时进入待确认。',
    fields: [
      { key: 'workerId', label: '跑腿者', placeholder: '如 20210002' },
      { key: 'photoUrl', label: '凭证(可选)', placeholder: 'https://…' }
    ]
  },
  {
    key: 'confirm', name: '确认', action: '确认完成',
    desc: '委托人确认收到，流程闭环；超时未确认按规则自动确认。',
    fields: [{ key: 'requesterId', label: '委托人', placeholder: '如 20210001' }]
  }
]

function stepReady(key) {
  const st = status.value?.status
  if (!st) return key === 'publish'
  return {
    publish: st === 'cancelled',
    accept: st === 'published',
    pick: st === 'accepted',
    deliver: st === 'picked',
    confirm: st === 'delivered'
  }[key]
}
function stepDone(key) {
  const st = status.value?.status
  const order = ['publish', 'accept', 'pick', 'deliver', 'confirm']
  const reached = { publish: 0, accept: 1, pick: 2, deliver: 3, confirm: 4 }
  const stIndex = { published: 0, accepted: 1, picked: 2, delivered: 3, confirmed: 4, cancelled: -1 }[st]
  if (stIndex === undefined || stIndex < 0) return false
  return reached[key] <= stIndex
}

async function loadStatus() {
  if (!taskId.value.trim()) { lastResult.value = { error: true, message: '先填跑腿单号' }; return }
  statusLoading.value = true
  try {
    status.value = await orderApi.status(taskId.value.trim())
  } catch (err) {
    status.value = null
    lastResult.value = { error: true, message: err?.userMessage || '查不到这个单子' }
  } finally {
    statusLoading.value = false
  }
}

async function submit(key) {
  if (!taskId.value.trim()) { lastResult.value = { error: true, message: '先填跑腿单号' }; return }
  busy.value = key
  lastResult.value = null
  try {
    const body = { taskId: taskId.value.trim(), occurredAt: dayjs().format('YYYY-MM-DDTHH:mm:ssZ') }
    Object.entries(forms[key]).forEach(([k, v]) => { if (v !== '') body[k] = v })
    ;['budget', 'quotePrice', 'lng', 'lat'].forEach((k) => {
      if (body[k] !== undefined && body[k] !== '') body[k] = Number(body[k])
    })
    // 取件/送达/确认走同一组 order 接口，语义由 skillCode 与状态机决定
    const method = { publish: 'publish', accept: 'accept', pick: 'complete', deliver: 'complete', confirm: 'review' }[key]
    await orderApi[method](body)
    lastResult.value = { error: false, message: '已记录，查一次进度确认。' }
    await loadStatus()
  } catch (err) {
    lastResult.value = { error: true, message: (err?.code ? '[' + err.code + '] ' : '') + (err?.userMessage || '操作失败') }
  } finally {
    busy.value = ''
  }
}

onMounted(async () => {
  try {
    const cur = await sceneApi.current()
  abilities.value = Array.isArray(cur?.abilities) ? cur.abilities : []
    currentScene.value = cur?.sceneId || ''
  } catch { /* 读不到按不支持处理 */ }
  if (rootEl.value) {
    await nextTick()
    enterStagger(rootEl.value, { selector: '.tl-item, .tool-row' })
  }
})
</script>

<style scoped>
.errand-page {
  display: flex;
  flex-direction: column;
  gap: 24px;
}
.tool-row {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  flex-wrap: wrap;
}
.e-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 0 0 240px;
}
.e-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.e-status {
  padding: 4px 12px;
  border-radius: var(--r-full);
  background: var(--ink-100);
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
}

/* 时间轴：竖线贯穿五段，已完成段落用墨黑实心点 */
.timeline {
  display: flex;
  flex-direction: column;
  gap: 0;
}
.tl-item {
  position: relative;
  display: flex;
  gap: 16px;
  padding-bottom: 24px;
  opacity: 0.55;
  transition: opacity var(--dur-2) var(--ease-out);
}
.tl-item:last-child {
  padding-bottom: 0;
}
.tl-item.ready,
.tl-item.done {
  opacity: 1;
}
.tl-item::before {
  /* 竖线：除最后一段外都画，形成连续时间轴 */
  content: '';
  position: absolute;
  left: 5px;
  top: 16px;
  bottom: 0;
  width: 1px;
  background: var(--ink-200);
}
.tl-item:last-child::before {
  display: none;
}
.tl-dot {
  position: relative;
  z-index: 10;
  flex: 0 0 11px;
  width: 11px;
  height: 11px;
  margin-top: 5px;
  border: 1px solid var(--ink-300, var(--ink-200));
  border-radius: var(--r-full);
  background: var(--card);
}
.tl-item.done .tl-dot {
  border-color: var(--ink-900);
  background: var(--ink-900);
}
.tl-item.ready .tl-dot {
  border-color: var(--ink-900);
}
.tl-body {
  flex: 1;
  min-width: 0;
}
.tl-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}
.tl-name {
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-900);
}
.tl-time {
  color: var(--ink-500);
  font-size: 12px;
}
.tl-desc {
  margin-bottom: 12px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.tl-form {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  padding: 16px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-md);
  background: var(--paper);
}
.tl-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1 1 160px;
}
.tl-label {
  color: var(--ink-500);
  /* micro：时间轴字段标签 */
  font-size: 11px;
  line-height: 16px;
}

.switch-inline {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  margin-top: 16px;
}
.si-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 0 0 280px;
}
.si-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.si-msg {
  margin-top: 12px;
  color: var(--ok);
  font-size: 12px;
  line-height: 18px;
}
.si-msg.err {
  color: var(--danger);
}
.result-block {
  padding: 16px 20px;
  border: 1px solid var(--ink-200);
  border-left: 2px solid var(--ok);
  border-radius: var(--r-md);
  background: var(--card);
}
.result-block.err {
  border-left-color: var(--danger);
}
.rb-title {
  margin-bottom: 4px;
  color: var(--ink-900);
  font-size: 14px;
  font-weight: 600;
}
.rb-desc {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
</style>
