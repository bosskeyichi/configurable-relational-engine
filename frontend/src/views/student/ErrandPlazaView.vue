<template>
  <div ref="rootEl" class="errand-plaza page">
    <header class="page-head">
      <div>
        <h1>跑腿代办</h1>
        <p class="head-note">发布你的需求，或者接一单赚点零花</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneOk ? '跑腿代办场景' : '当前场景不支持'" />
    </header>

    <div v-if="!sceneOk" class="state-block">
      <p class="state-title">当前场景不是跑腿代办</p>
      <p class="state-desc">
        当前生效的场景是 {{ currentScene || 'campus' }}，它没有声明跑腿相关的事件。
        跑腿是校园场景自带的能力；如果这里显示不支持，通常是场景配置没加载成功，
        可以在「场景与跨场景」页确认当前场景是否包含 errand 能力。
      </p>
    </div>

    <template v-else>
      <div class="tool-row">
        <label class="e-field">
          <span class="e-label">我的跑腿单号</span>
          <el-input v-model="taskId" placeholder="如 ER-001" />
        </label>
        <el-button :loading="statusLoading" @click="loadStatus">查我的进度</el-button>
        <span v-if="status" class="e-status">{{ statusText }}</span>
      </div>

      <div class="errand-grid">
        <!-- 我要求助：发布一单 -->
        <Panel title="我要求助" class="ask-panel">
          <template #meta><span class="panel-note">发布后等跑腿者接单</span></template>
          <div class="ask-form">
            <label class="af-row">
              <span class="af-label">取件地点</span>
              <el-input v-model="form.from" placeholder="如 图书馆一楼服务台" />
            </label>
            <label class="af-row">
              <span class="af-label">送达地点</span>
              <el-input v-model="form.to" placeholder="如 3 号宿舍楼下" />
            </label>
            <label class="af-row af-half">
              <span class="af-label">我出多少</span>
              <el-input v-model="form.budget" placeholder="15" />
            </label>
            <label class="af-row af-half">
              <span class="af-label">取件码</span>
              <el-input v-model="form.code" placeholder="PK-001" />
            </label>
            <el-button type="primary" :loading="busy === 'publish'" class="af-submit" @click="publish">
              发布求助
            </el-button>
          </div>
          <p class="ask-note">
            发布后你会看到「等待接单」；有人接了会变成「配送中」。送达后你确认，酬劳才结给对方。
          </p>
        </Panel>

        <!-- 我去跑腿：接单并交付 -->
        <Panel title="我去跑腿" class="run-panel">
          <template #meta><span class="panel-note">接单 → 取件 → 送达</span></template>
          <div class="run-form">
            <label class="af-row">
              <span class="af-label">要接的单号</span>
              <el-input v-model="runTaskId" placeholder="把别人给的跑腿单号填这里" />
            </label>
            <div class="run-steps">
              <button
                v-for="s in runSteps"
                :key="s.key"
                type="button"
                class="run-step"
                :class="{ ready: runStepReady(s.key) }"
                :disabled="!runStepReady(s.key) || busy === s.key"
                @click="doRun(s.key)"
              >
                <span class="rs-no tnum">{{ s.no }}</span>
                <span class="rs-name">{{ s.name }}</span>
              </button>
            </div>
          </div>
          <p class="ask-note">
            接单后要按顺序推进：取件 → 送达。跳步会被后端拒绝，那是状态机的保护不是故障。
          </p>
        </Panel>
      </div>

      <div v-if="msg" class="result-block" :class="{ err: msgErr }">
        <p class="rb-title">{{ msgErr ? '这一步没有成功' : '这一步完成了' }}</p>
        <p class="rb-desc">{{ msg }}</p>
      </div>

      <!-- 查了单号就画这一单的配送路径；没查就显示附近跑腿者。
           两者互斥：一单的路径上再叠一堆无关移动点，反而看不出这条线。 -->
      <Panel :title="routeData ? '这一单的配送路线' : '附近跑腿者'" class="map-panel">
        <template #meta>
          <span class="panel-note">{{ routeData ? routeNote : mapNote }}</span>
        </template>
        <LiveMap
          v-if="routeData"
          :route="routePoints"
          :courier="routeData.courier"
          source-kind="derived"
          height="280px"
        />
        <LiveMap
          v-else
          :points="nearbyPoints"
          :center="nearbyCenter"
          :source-kind="mapSourceKind"
          height="280px"
        />
        <p v-if="routeData" class="map-hint">
          当前状态「{{ statusText }}」，已完成 {{ Math.round((routeData.progress || 0) * 100) }}%，
          预计还剩 {{ routeData.remainingKm }} 公里。{{ routeData.note }}。
        </p>
        <p v-else class="map-hint">
          地图上的点位表示当前可接单的跑腿者位置。{{ mapHintExtra }}
        </p>
      </Panel>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import LiveMap from '@/components/LiveMap.vue'
import MetaRow from '@/components/MetaRow.vue'
import { orderApi, sceneApi, positionApi } from '@/api'
import { enterStagger } from '@/motion/gsap'

/* 附近跑腿者：与订单流程解耦，单独加载。
 * 地图拉不到不该让发单流程失败——定位是辅助信息，不是下单的必要条件。 */
const nearbyPoints = ref([])
const nearbyCenter = ref(null)
const mapSourceKind = ref('demo')
const mapHintExtra = ref('')

const mapNote = computed(() =>
  mapSourceKind.value === 'demo' ? '演示轨迹' : '真实定位'
)

/* 当前这一单的路径。查了单号才有值；没有值时地图退回「附近跑腿者」。 */
const routeData = ref(null)
const routePoints = computed(() => routeData.value?.points || [])
const routeNote = computed(() =>
  routeData.value?.source === 'derived' ? '按订单状态推算' : '真实轨迹'
)

/** 查这一单的配送路径。取件/送达点目前用默认坐标，接地址选择器后换成真实站点。 */
async function loadRoute(id) {
  try {
    const r = await positionApi.orderRoute({ taskId: id, status: status.value?.status || 'published' })
    routeData.value = r || null
  } catch {
    // 路径取不到不影响状态查询本身，退回显示附近跑腿者
    routeData.value = null
  }
}

async function loadNearby() {
  try {
    const data = await positionApi.trajectory({ count: 9 })
    nearbyPoints.value = data?.points || []
    nearbyCenter.value = data?.center || null
    mapSourceKind.value = data?.source === 'real' ? 'real' : 'demo'
    // 演示数据必须说清楚，否则看的人会以为真的有人在附近等单
    mapHintExtra.value = mapSourceKind.value === 'demo'
      ? '当前是演示数据，尚未接入真实设备上报。'
      : '这些点位来自设备实时上报。'
  } catch {
    nearbyPoints.value = []
    mapHintExtra.value = '定位数据暂时取不到，不影响发单与接单。'
  }
}

const rootEl = ref(null)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const currentScene = ref('')
const hasErrandAbility = ref(false)
const taskId = ref('')
const runTaskId = ref('')
const status = ref(null)
const statusLoading = ref(false)
const busy = ref('')
const msg = ref('')
const msgErr = ref(false)

/* 是否具备跑腿能力，判据是「当前场景声明了跑腿事件」而不是「场景 id 等于某个值」。
 * 场景能力叠加后，campus 自己也带 ERRAND_PUBLISHED；
 * 继续用 id 相等判断，会让校园场景明明能用却显示「当前场景不支持」。 */
const sceneOk = computed(() => hasErrandAbility.value)

const statusText = computed(() => ({
  published: '等待接单',
  accepted: '已接单',
  picked: '跑腿者已取件',
  delivered: '已送达，等你确认',
  confirmed: '已完成',
  cancelled: '已取消'
}[status.value?.status] || status.value?.status || '未知状态'))

const form = reactive({
  from: '', to: '', budget: '15', code: '',
  lng: '116.3975', lat: '39.9087'
})

const runSteps = [
  { key: 'accept', no: '01', name: '接单' },
  { key: 'pick', no: '02', name: '取件' },
  { key: 'deliver', no: '03', name: '送达' }
]

function runStepReady(key) {
  const st = status.value?.status
  if (!st) return key === 'accept'
  return { accept: st === 'published', pick: st === 'accepted', deliver: st === 'picked' }[key]
}

async function loadStatus() {
  const id = (taskId.value || runTaskId.value).trim()
  if (!id) { msg.value = '先填一个跑腿单号'; msgErr.value = true; return }
  statusLoading.value = true
  msg.value = ''
  try {
    status.value = await orderApi.status(id)
    /* 状态有了才知道进度。不 await：路径取不到不该让整块状态查询失败，
     * loadRoute 内部已经把失败降级成「退回显示附近跑腿者」。 */
    loadRoute(id)
  } catch (err) {
    status.value = null
    msgErr.value = true
    msg.value = err?.userMessage || '查不到这个单子'
  } finally {
    statusLoading.value = false
  }
}

async function publish() {
  if (!taskId.value.trim()) { msgErr.value = true; msg.value = '先填一个跑腿单号（自己编一个，别人靠它接单）'; return }
  if (!form.from.trim() || !form.to.trim()) { msgErr.value = true; msg.value = '取件地点和送达地点都要填'; return }
  busy.value = 'publish'
  msg.value = ''
  try {
    await orderApi.publish({
      taskId: taskId.value.trim(),
      requesterId: currentUserId(),
      skillCode: 'ERRAND',
      budget: Number(form.budget) || 15,
      areaCode: 'A',
      lng: Number(form.lng),
      lat: Number(form.lat),
      occurredAt: dayjs().format('YYYY-MM-DDTHH:mm:ssZ')
    })
    msgErr.value = false
    msg.value = '已发布，等跑腿者接单。把单号 ' + taskId.value.trim() + ' 告诉愿意帮你的人。'
    await loadStatus()
  } catch (err) {
    msgErr.value = true
    msg.value = (err?.code ? '[' + err.code + '] ' : '') + (err?.userMessage || '发布失败')
  } finally {
    busy.value = ''
  }
}

async function doRun(key) {
  const id = runTaskId.value.trim()
  if (!id) { msgErr.value = true; msg.value = '先填要接的单号'; return }
  busy.value = key
  msg.value = ''
  try {
    const body = { taskId: id, workerId: currentUserId(), occurredAt: dayjs().format('YYYY-MM-DDTHH:mm:ssZ') }
    const method = { accept: 'accept', pick: 'complete', deliver: 'complete' }[key]
    if (key === 'accept') body.quotePrice = Number(form.budget) || 15
    if (key === 'deliver') body.costSeconds = 600
    await orderApi[method](body)
    msgErr.value = false
    msg.value = '这一步完成了，查一次进度确认。'
    await loadStatus()
  } catch (err) {
    msgErr.value = true
    msg.value = (err?.code ? '[' + err.code + '] ' : '') + (err?.userMessage || '操作失败')
  } finally {
    busy.value = ''
  }
}

function currentUserId() {
  try {
    const raw = localStorage.getItem('campus.user')
    const u = raw ? JSON.parse(raw) : null
    // 学生账号的业务主键是学号；没有就退回账号本身
    return String(u?.studentId || u?.account || '20210001')
  } catch {
    return '20210001'
  }
}

onMounted(async () => {
  try {
    const cur = await sceneApi.current()
    currentScene.value = cur?.sceneId || ''
  /* 能力判断由后端给出：/scene/current 直接返回 abilities 清单。
   * 之前前端拿 sceneId 跟 'service-errand' 比，场景能力叠加后
   * campus 自己也带跑腿事件，这种比较必然误判成「不支持」。 */
  hasErrandAbility.value = Array.isArray(cur?.abilities)
    ? cur.abilities.includes('errand')
    : currentScene.value === 'service-errand'
  } catch { /* 读不到按不支持处理 */ }
  // 地图与场景探测并行：地图慢不该拖住页面可用
  loadNearby()
  if (rootEl.value) {
    await nextTick()
    enterStagger(rootEl.value, { selector: '.ask-panel, .run-panel, .tool-row' })
  }
})
</script>

<style scoped>
.errand-plaza {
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
.errand-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 16px;
}
.ask-form,
.run-form {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 12px;
}
.af-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 100%;
}
.af-half {
  flex: 1 1 40%;
}
.af-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.af-submit {
  flex: 0 0 auto;
  margin-top: 4px;
}
.ask-note {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.run-steps {
  display: flex;
  gap: 8px;
  flex: 1 1 100%;
}
.run-step {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 12px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-md);
  background: var(--card);
  color: var(--ink-500);
  cursor: not-allowed;
  text-align: left;
  transition: border-color var(--dur-2) var(--ease-out);
}
.run-step.ready {
  border-color: var(--ink-900);
  color: var(--ink-900);
  cursor: pointer;
}
.rs-no {
  /* micro：步骤序号 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.rs-name {
  font-size: 14px;
  font-weight: 600;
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
.map-panel {
  margin-top: 24px;
}
.map-hint {
  margin-top: 12px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
</style>
