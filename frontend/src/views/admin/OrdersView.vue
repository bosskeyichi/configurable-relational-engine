<template>
  <div ref="rootEl" class="orders-page page">
    <header class="page-head">
      <div>
        <h1>接单闭环</h1>
        <p class="head-note">发布 → 接单 → 完成 → 评价，四段状态一条线走完</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneOk ? '服务接单场景' : '当前场景不支持'" />
    </header>

    <!-- 场景不匹配：直接给切换入口，而不是让用户去跑命令行脚本。
         只说「去哪儿开」但不给按钮，等于把一次点击变成一次查文档。 -->
    <div v-if="!sceneOk" class="state-block">
      <p class="state-title">当前场景没有任务类型</p>
      <p class="state-desc">
        接单闭环属于 service-dispatch 场景包，当前生效的是 {{ currentScene || 'campus' }}。
        切过去之后这一页就会出现任务类型与发布入口。
      </p>
      <div class="switch-inline">
        <label class="si-field">
          <span class="si-label">运维令牌</span>
          <el-input
            v-model="switchToken"
            type="password"
            show-password
            placeholder="X-Internal-Token"
            autocomplete="off"
          />
        </label>
        <el-button type="primary" :loading="switching" @click="switchToDispatch">
          切到接单场景
        </el-button>
      </div>
      <p v-if="switchMsg" class="si-msg" :class="{ err: switchErr }">{{ switchMsg }}</p>
      <p class="si-note">
        切场景会清空当前图（换业务域后旧节点没有类型定义），需要重新灌图。
        也可以在「场景与跨场景」页切换，那里能看到每个场景的完整能力。
      </p>
    </div>

    <template v-else>
      <!-- 任务号行：整个闭环以任务号为轴，放最上面 -->
      <div class="tool-row">
        <label class="o-field">
          <span class="o-label">任务编号</span>
          <el-input v-model="taskId" placeholder="如 TASK-001" />
        </label>
        <el-button :loading="statusLoading" @click="loadStatus">查当前状态</el-button>
        <span v-if="status" class="o-status" :class="'st-' + status.status">
          {{ statusText }}
        </span>
      </div>

      <!-- 五段操作：每段一张卡，只有该段可用时才点亮 -->
      <div class="step-grid">
        <article
          v-for="(s, i) in steps"
          :key="s.key"
          class="step-card"
          :class="{ done: stepDone(s.key), ready: stepReady(s.key) }"
          :style="{ '--i': i }"
        >
          <div class="sp-head">
            <span class="sp-no tnum">{{ String(i + 1).padStart(2, '0') }}</span>
            <span class="sp-name">{{ s.name }}</span>
            <span v-if="stepDone(s.key)" class="sp-flag">已完成</span>
          </div>
          <p class="sp-desc">{{ s.desc }}</p>

          <div class="sp-form">
            <label v-for="f in s.fields" :key="f.key" class="sp-field">
              <span class="sp-label">{{ f.label }}</span>
              <el-input v-model="forms[s.key][f.key]" :placeholder="f.placeholder" size="small" />
            </label>
          </div>

          <el-button
            type="primary"
            size="small"
            :loading="busy === s.key"
            :disabled="!stepReady(s.key)"
            class="sp-submit"
            @click="submit(s.key)"
          >
            {{ s.action }}
          </el-button>
        </article>
      </div>

      <!-- 结果：成功与失败分开说，失败给出错误码便于对日志 -->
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

async function switchToDispatch() {
  if (!switchToken.value.trim()) { switchMsg.value = '先填运维令牌'; switchErr.value = true; return }
  switching.value = true
  switchMsg.value = ''
  switchErr.value = false
  try {
    const r = await sceneApi.switchScene(
      { sceneId: 'service-dispatch', operator: 'orders-page', reason: 'switch-from-orders' },
      switchToken.value.trim()
    )
    if (r?.idempotent) {
      switchMsg.value = '已经是接单场景了，刷新一下就能用。'
    } else {
      switchMsg.value = '已切到接单场景。这一页马上就能用；图谱页需要重新灌图才有数据。'
    }
    currentScene.value = 'service-dispatch'
  } catch (err) {
    switchErr.value = true
    switchMsg.value = (err?.code ? '[' + err.code + '] ' : '') + (err?.userMessage || '切换失败，原场景继续服务')
  } finally {
    switching.value = false
  }
}

/* 接单闭环只在 service-dispatch 场景可用：该场景包定义了任务类型与接单关系。
 * 判断依据是后端返回的当前场景 id，不在前端写死「有没有接单能力」。 */
/* 能力判据由后端 /scene/current 的 abilities 给出，不看场景 id。
 * 场景能力可以叠加（campus 自带接单），用 id 相等判断必然误判。 */
const sceneOk = computed(() =>
  Array.isArray(abilities.value)
    ? abilities.value.includes('dispatch')
    : currentScene.value === 'service-dispatch'
)

const statusText = computed(() => ({
  published: '已发布，等待接单',
  accepted: '已接单，进行中',
  completed: '已完成，待评价',
  reviewed: '已评价，闭环结束',
  cancelled: '已取消'
}[status.value?.status] || status.value?.status || '未知状态'))

const forms = reactive({
  /* 经纬度是发布接口的必填项（后端校验「lng 必须是有限数值」），
   * 早先表单没这两个字段，点发布必然 40001。给默认值（北京天安门附近）而不是留空：
   * 演示场景要的是「能点通」，坐标本身由场景配置决定；真实部署时由前端 GPS 或
   * 地址选择器填入，那时把默认值换成空并加必填校验即可。 */
  publish: {
    title: '', description: '',
    requesterId: '', skillCode: 'ERRAND', budget: '20', areaCode: 'A',
    lng: '116.3975', lat: '39.9087'
  },
  accept: { workerId: '', quotePrice: '20' },
  complete: { workerId: '', costSeconds: '600' },
  review: { reviewerRole: 'REQUESTER', reviewerId: '', workerId: '', stars: '5', punctual: '1', attitude: '1' },
  cancel: { requesterId: '', reason: '临时有事' }
})

const steps = [
  {
    key: 'publish', name: '发布任务', action: '发布',
    desc: '委托人发出任务，写入任务事件；此时还没有接单关系。',
    fields: [
      // 内容字段放最前：接单的人先要看清「是什么事」，价格地点是次要信息
      { key: 'title', label: '任务标题', placeholder: '如 帮忙取个快递' },
      { key: 'description', label: '详细内容', placeholder: '说明要求、时间、注意事项' },
      { key: 'requesterId', label: '委托人', placeholder: '如 20210001' },
      { key: 'skillCode', label: '技能码', placeholder: 'ERRAND' },
      { key: 'budget', label: '预算', placeholder: '20' },
      { key: 'lng', label: '经度', placeholder: '116.3975' },
      { key: 'lat', label: '纬度', placeholder: '39.9087' }
    ]
  },
  {
    key: 'accept', name: '接单', action: '接单',
    desc: '接单者认领任务，产生接单关系；同一任务只能被一人接。',
    fields: [
      { key: 'workerId', label: '接单者', placeholder: '如 20210002' },
      { key: 'quotePrice', label: '报价', placeholder: '20' }
    ]
  },
  {
    key: 'complete', name: '完成', action: '标记完成',
    desc: '接单者交付，记录耗时；完成后进入待评价。',
    fields: [
      { key: 'workerId', label: '接单者', placeholder: '如 20210002' },
      { key: 'costSeconds', label: '耗时(秒)', placeholder: '600' }
    ]
  },
  {
    key: 'review', name: '评价', action: '提交评价',
    desc: '委托人给接单者打分，星级与准时、态度三项都进信誉分。',
    fields: [
      { key: 'reviewerId', label: '评价人', placeholder: '如 20210001' },
      { key: 'workerId', label: '被评人', placeholder: '如 20210002' },
      { key: 'stars', label: '星级', placeholder: '5' }
    ]
  },
  {
    key: 'cancel', name: '取消', action: '取消任务',
    desc: '委托人撤回任务；已接单的任务取消会释放接单者。',
    fields: [
      { key: 'requesterId', label: '委托人', placeholder: '如 20210001' },
      { key: 'reason', label: '原因', placeholder: '临时有事' }
    ]
  }
]

/* 哪一段当前可做：按状态机推导，不让用户乱点。
 * 没查到状态时只放开「发布」与「取消」，因为它们是起点与兜底。 */
function stepReady(key) {
  const st = status.value?.status
  if (!st) return key === 'publish' || key === 'cancel'
  return {
    publish: st === 'cancelled',
    accept: st === 'published',
    complete: st === 'accepted',
    review: st === 'completed',
    cancel: st === 'published' || st === 'accepted'
  }[key]
}
function stepDone(key) {
  const st = status.value?.status
  return {
    publish: st && st !== 'cancelled',
    accept: ['accepted', 'completed', 'reviewed'].includes(st),
    complete: ['completed', 'reviewed'].includes(st),
    review: st === 'reviewed',
    cancel: st === 'cancelled'
  }[key]
}

async function loadStatus() {
  if (!taskId.value.trim()) { lastResult.value = { error: true, message: '先填任务编号' }; return }
  statusLoading.value = true
  try {
    status.value = await orderApi.status(taskId.value.trim())
  } catch (err) {
    status.value = null
    lastResult.value = { error: true, message: err?.userMessage || '查不到这个任务' }
  } finally {
    statusLoading.value = false
  }
}

async function submit(key) {
  if (!taskId.value.trim()) { lastResult.value = { error: true, message: '先填任务编号' }; return }
  busy.value = key
  lastResult.value = null
  try {
    const body = { taskId: taskId.value.trim(), occurredAt: dayjs().format('YYYY-MM-DDTHH:mm:ssZ') }
    Object.entries(forms[key]).forEach(([k, v]) => { if (v !== '') body[k] = v })
    // 数值字段转成 number：后端按 number() 取值，传字符串会判非法
    // 数值字段都要转 number：后端按 number() 取值，传字符串会判「必须是有限数值」
    ;['budget', 'quotePrice', 'stars', 'punctual', 'attitude', 'costSeconds', 'lng', 'lat'].forEach((k) => {
      if (body[k] !== undefined && body[k] !== '') body[k] = Number(body[k])
    })
    await orderApi[key](body)
    lastResult.value = { error: false, message: '状态已更新，可以查一次当前状态确认。' }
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
  } catch { /* 场景读不到时按不支持处理，不假装能用 */ }
  if (rootEl.value) {
    await nextTick()
    enterStagger(rootEl.value, { selector: '.step-card, .tool-row' })
  }
})
</script>

<style scoped>
.orders-page {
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
.o-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 0 0 240px;
}
.o-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.o-status {
  padding: 4px 12px;
  border-radius: var(--r-full);
  background: var(--ink-100);
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
}

.step-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 16px;
}
.step-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 20px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-lg);
  background: var(--card);
  /* 未到该段时降透明度，但不隐藏——用户要能看见整条链路 */
  opacity: 0.55;
  transition: opacity var(--dur-2) var(--ease-out), border-color var(--dur-2) var(--ease-out);
}
.step-card.ready {
  opacity: 1;
  border-color: var(--ink-900);
}
.step-card.done {
  opacity: 1;
  background: var(--paper);
}
.sp-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.sp-no {
  color: var(--ink-500);
  /* micro：步骤序号角标 */
  font-size: 11px;
  line-height: 16px;
}
.sp-name {
  flex: 1;
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-900);
}
.sp-flag {
  padding: 2px 8px;
  border-radius: var(--r-full);
  background: var(--ink-900);
  color: var(--on-accent);
  /* micro：完成状态角标 */
  font-size: 11px;
  line-height: 16px;
}
.sp-desc {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.sp-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.sp-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.sp-label {
  color: var(--ink-500);
  /* micro：表单字段标签 */
  font-size: 11px;
  line-height: 16px;
}
.sp-submit {
  margin-top: auto;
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
.si-note {
  margin-top: 8px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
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
