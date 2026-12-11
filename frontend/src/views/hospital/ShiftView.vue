<template>
  <div ref="rootEl" class="shift-page page">
    <header class="page-head">
      <div>
        <h1>{{ title }}</h1>
        <p class="head-note">按医院场景口径汇总本人排班：班次、科室与值班</p>
      </div>
      <MetaRow :as-of="asOf" :note="sceneName" />
    </header>

    <div v-if="loading" class="state-note">正在读取排班信息…</div>
    <div v-else-if="!pageEnabled" class="state-note">
      当前场景没有启用「{{ title }}」。这是场景入口问题，不是排班数据缺失；
      请从「场景与跨场景」切到医院诊疗关系后再看。
    </div>
    <div v-else-if="loadError" class="state-note">{{ loadError }}</div>
    <template v-else>
      <section class="archive-head">
        <h2 class="archive-name">{{ identity.name || '本人排班' }}</h2>
        <p class="archive-meta">{{ identity.id || '医护标识未提供' }}</p>
      </section>

      <StatStrip class="stat-line" :items="stats" />
      <p v-if="statNote" class="note-line">{{ statNote }}</p>

      <div class="shift-grid">
        <Panel title="班次与科室">
          <DataList :items="shiftItems" :indexed="false" :empty="shiftEmpty" />
        </Panel>
        <Panel title="值班记录">
          <DataList :items="dutyItems" :indexed="false" :empty="dutyEmpty" />
        </Panel>
      </div>
    </template>
  </div>
</template><script setup>
import { computed, onMounted, ref } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import DataList from '@/components/DataList.vue'
import StatStrip from '@/components/StatStrip.vue'
import MetaRow from '@/components/MetaRow.vue'
import { graphApi, sceneApi, userApi } from '@/api'
import { useSceneUi } from '@/stores/sceneUi'
import { getUser } from '@/utils/token'
import { enterStagger } from '@/motion'

/**
 * 我的排班：只展示当前场景声明启用的本人页。
 * 排班口径为班次、科室与值班；后端没有排班实体与接口时，页面如实说明缺什么。
 */
const scene = useSceneUi()
/* 标题兜底用本页自己的名字：persona.me 的默认值是校园口径的「我的画像」，
 * 场景声明没拉到时直接用它，医院端会顶着别人场景的页名。 */
const title = computed(() => scene.pageTitle('shift', '我的排班'))
const pageEnabled = computed(() => scene.allowsPage('shift'))
const rootEl = ref(null)
const loading = ref(true)
const loadError = ref('')
const sceneName = ref('')
const asOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const profile = ref(null)
const graph = ref(null)

const identity = computed(() => {
  const p = allProps.value
  // 标识显示实际查询用的编号：显示样本编号而实际查的是本人，两处对不上会误导排查
  return {
    name: p.name || '',
    id: p.doctorId || p.userId || centerId.value || ''
  }
})

/* 中心节点按场景下发的图标签匹配，不写死 DOCTOR：
 * 场景包把医护实体改名后，写死的标签会匹配不到节点，页面就只剩空排班。 */
const nodeProps = computed(() => {
  const want = String(centerType.value || '').toUpperCase()
  if (!want) return {}
  const nodes = graph.value?.nodes || []
  const hit = nodes.find((n) => String(n.label || n.type || '').toUpperCase() === want)
  return hit?.props || {}
})

const allProps = computed(() => ({ ...nodeProps.value, ...(profile.value || {}) }))

const shiftItems = computed(() => {
  const p = allProps.value
  const rows = []
  if (p.department || p.deptName) rows.push({ key: 'dept', title: p.department || p.deptName, sub: '科室' })
  if (p.shiftName || p.shift) rows.push({ key: 'shift', title: p.shiftName || p.shift, sub: '班次' })
  return rows
})

const dutyItems = computed(() => {
  const raw = allProps.value.duties || allProps.value.shifts || []
  if (!Array.isArray(raw)) return []
  return raw.map((d, i) => {
    const label = typeof d === 'string' ? d : d.label || d.name || d.shiftName || ''
    const detail = typeof d === 'string' ? '' : d.time || d.date || d.deptName || ''
    return label ? { key: 'duty-' + i, title: label, sub: detail } : null
  }).filter(Boolean)
})

function numberOrNull(v) {
  return v === null || v === undefined || v === '' ? null : Number(v)
}

/* 排班数量、值班时长与接诊量都依赖尚未接入的排班数据；缺数时显示缺数提示，不显示 0 或横线。 */
const stats = computed(() => {
  const p = allProps.value
  const pick = (label, value) => ({
    label,
    value: value === null || !Number.isFinite(value) ? '暂无该排班数据' : String(value)
  })
  /* 字段名以场景属性字典为准：图节点上是 shiftCount / onCallDays，
   * 原来读的是 weeklyShifts / dutyCount——两个名字在字典里都不存在，
   * 于是这 2 项永远显示「暂无该排班数据」，而节点上其实有值。 */
  return [
    pick('本周班次', numberOrNull(p.shiftCount ?? p.weeklyShifts)),
    pick('值班次数', numberOrNull(p.onCallDays ?? p.dutyCount)),
    pick('值班时长（小时）', numberOrNull(p.dutyHours)),
    pick('接诊量', numberOrNull(p.caseCount))
  ]
})

const statNote = computed(() => {
  const missing = stats.value.filter((s) => s.value === '暂无该排班数据').length
  return missing ? missing + ' 项排班指标缺数：图上这个医护节点没有对应属性，先补齐排班数据再回来看。' : ''
})

const shiftEmpty = '班次与科室尚未提供：当前资料没有这两个字段，请从排班系统同步。'
const dutyEmpty = '暂无值班记录：排班系统的数据尚未接入，不是本周没有值班。'

/* 中心节点三件套放在依赖它们的 computed 之前：先看到「查谁」，再看「怎么用」。 */
const centerType = ref('')
const centerId = ref('')
const centerSampleId = ref('')

/* 本人是谁只认登录账号：演示图里医护的业务主键就是账号本身，
 * 配置里的 sampleId 只是「这一类节点在图上的一个样本」。
 * 混用会让每个登录的人都看到同一个样本医护的排班。 */
const account = ref('')

/* 只读会话里的账号：排班页不需要整个 user store，
 * 而 store 未初始化时读它会把「没登录」变成异常。 */
function accountOf() {
  const user = getUser()
  return String(user?.account || user?.doctorId || '').trim()
}

/* 医护实体与中心编号取自 /scene/current：图谱页与排班页共用同一口径，
 * 各自猜一个编号会让两个页面看到不同的人。
 * 中心编号优先用登录账号，取不到才退回配置下发的示例节点。 */
async function loadCenter() {
  account.value = accountOf()
  try {
    const model = await sceneApi.sceneEntityTypes()
    const list = Array.isArray(model?.entityTypes) ? model.entityTypes : []
    const doctor = list.find((e) => String(e?.key || '').toLowerCase() === 'doctor')
    centerType.value = String(doctor?.graphLabel || '').trim()
    centerSampleId.value = String(doctor?.sampleId || '').trim()
    centerId.value = account.value || centerSampleId.value
  } catch {
    centerType.value = ''
    centerId.value = account.value
    centerSampleId.value = ''
  }
}

/* 后端原文（「目标不存在：节点 DR:0001 不存在（40002）」）说明不了该做什么。
 * 按码翻成用户能执行的下一步，业务码只进控制台。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) return '图上没有与当前账号对应的医护节点：账号 ' + (account.value || '未绑定工号') + ' 还没进图。请管理员确认医护编号与账号一致，或先灌一次演示数据。'
  if (code === 60004) return '图库还没有可读数据，科室与班次读不出来。先灌一次演示数据再回来看。'
  if (code === 30002 || code === 30003) return '当前账号没有读排班的权限，请管理员开通后刷新本页。'
  if (code === -1) return '排班没取到：请求没有送达后端。确认网关与 graph-service 已启动后刷新本页。'
  return '排班信息读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    try {
      const cur = await sceneApi.current()
      sceneName.value = cur?.name || ''
    } catch {
      sceneName.value = ''
    }
    if (!pageEnabled.value) return

    await loadCenter()

    /* 三件事分别判断：场景里有没有医护实体、有没有可查的中心编号、
     * 接口通不通。合并成一句「都读取失败」对用户没有信息量，
     * 也掩盖了真正该做的那一步。 */
    if (!centerType.value) {
      loadError.value = '当前场景没有声明医护实体，排班页读不到人。到「场景与跨场景」切到医院诊疗关系后再看。'
      return
    }
    if (!centerId.value) {
      loadError.value = '当前账号没有绑定医护编号，图上也没有医护示例节点，无法定位本人排班。请管理员补上医护编号后刷新本页。'
      return
    }

    const [me, g] = await Promise.allSettled([
      userApi.me(),
      graphApi.graph({ centerType: centerType.value, centerId: centerId.value, depth: 1, limit: 20, silent: true })
    ])
    profile.value = me.status === 'fulfilled' ? me.value : null
    graph.value = g.status === 'fulfilled' ? g.value : null
    if (g.status === 'rejected') {
      /* 排班字段挂在图节点属性上；图取不到就直接说明，
       * 否则页面会显示一排「暂无该排班数据」，看起来像本周没有班。 */
      loadError.value = explainGraphError(g.reason)
    } else if (me.status === 'rejected') {
      loadError.value = '关系图读到了，但账号资料接口没返回：页面上的姓名与工号可能为空。稍后重试，或让管理员确认账号状态。'
    }
  } finally {
    loading.value = false
    if (rootEl.value) enterStagger(rootEl.value, { selector: '.archive-head, .stat-line' })
  }
}

onMounted(load)
</script><style scoped>
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  margin-bottom: 24px;
}
.page-head h1 {
  margin: 0 0 8px;
  font-size: 20px;
  line-height: 28px;
  font-weight: 600;
  color: var(--ink-900);
}
.head-note {
  margin: 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-500);
}
.state-note {
  padding: 32px 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-500);
}
.archive-head {
  display: flex;
  align-items: baseline;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 16px;
  border-bottom: var(--line-1);
}
.archive-name {
  margin: 0;
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  color: var(--ink-900);
}
.archive-meta {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.stat-line {
  padding: 16px 0;
}
.note-line {
  margin: 0 0 16px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.shift-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}
@media (max-width: 767px) {
  .shift-grid {
    grid-template-columns: 1fr;
  }
}
</style>
