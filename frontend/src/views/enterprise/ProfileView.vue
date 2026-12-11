<template>
  <div ref="rootEl" class="profile-page page">
    <header class="page-head">
      <div>
        <h1>{{ title }}</h1>
        <p class="head-note">按企业场景口径汇总本人档案：部门、岗位、技能与协作</p>
      </div>
      <MetaRow :as-of="asOf" :note="sceneName" />
    </header>

    <div v-if="loading" class="state-note">正在读取员工档案…</div>
    <div v-else-if="!pageEnabled" class="state-note">
      当前场景没有启用「{{ title }}」。这是场景入口问题，不是档案数据缺失；
      请从「场景与跨场景」切到企业组织关系后再看。
    </div>
    <div v-else-if="loadError" class="state-note">{{ loadError }}</div>
    <template v-else>
      <section class="archive-head">
        <h2 class="archive-name">{{ identity.name || '本人档案' }}</h2>
        <p class="archive-meta">{{ identity.id || '员工标识未提供' }}</p>
      </section>

      <StatStrip class="stat-line" :items="stats" />
      <p v-if="statNote" class="note-line">{{ statNote }}</p>

      <div class="profile-grid">
        <Panel title="部门与岗位">
          <DataList :items="orgItems" :indexed="false" :empty="orgEmpty" />
        </Panel>
        <Panel title="技能与协作">
          <DataList :items="skillItems" :indexed="false" :empty="skillEmpty" />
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
 * 我的档案：只展示当前场景声明启用的本人页。
 * 页面能力由路由 meta.page 与场景 ui.nav 比对决定，这里不再按 sceneId 分支。
 * 演示数据只提供姓名与业务主键，部门、岗位、技能与协作数值取不到时如实说明，不摆占位数字。
 */
const scene = useSceneUi()
/* 标题兜底必须是本页自己的名字：persona.me 的默认值属于校园口径，
 * 场景声明没拉到时沿用「我的画像」会让企业员工端看到别人的页名。 */
const title = computed(() => scene.pageTitle('profile', '我的档案'))
const pageEnabled = computed(() => scene.allowsPage('profile'))
const rootEl = ref(null)
const loading = ref(true)
const loadError = ref('')
const sceneName = ref('')
const asOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const profile = ref(null)
const graph = ref(null)

/* 中心节点属性先于档案字段被读到：档案接口只给姓名与业务主键，
 * 部门、岗位、司龄这些在图上。两处都缺时页面如实说缺，不摆占位数字。 */
const allProps = computed(() => ({ ...nodeProps.value, ...(profile.value || {}) }))

const identity = computed(() => {
  const p = allProps.value
  // 标识显示实际查询用的编号：显示样本编号而实际查的是本人，两处对不上会误导排查
  return {
    name: p.name || '',
    id: p.employeeId || p.userId || centerId.value || ''
  }
})

/* 部门名不在员工节点的属性上：员工节点只有 deptId（它是连边的端点，不是可读文本）。
 * 真实部门名在它的一跳邻居 Department 节点上。
 * 只看节点属性会永远显示「部门与岗位尚未提供」，而图谱里明明有部门。 */
const deptFromGraph = computed(() => {
  const nodes = graph.value?.nodes || []
  const dept = nodes.find((n) => /dept|department|clinicdept/i.test(String(n.label || n.type || n.nodeType || '')))
  if (!dept) return ''
  return dept.name || dept.props?.name || dept.properties?.name || ''
})

const orgItems = computed(() => {
  const p = allProps.value
  const rows = []
  const dept = p.deptName || p.department || deptFromGraph.value
  if (dept) rows.push({ key: 'dept', title: dept, sub: '部门' })
  /* 岗位字段在员工节点上叫 jobTitle，医院医生叫 title。
   * 原来只认 roleName/role，两个都不匹配，岗位一栏永远是空的。 */
  const role = p.jobTitle || p.title || p.roleName || p.role
  if (role) rows.push({ key: 'role', title: role, sub: '岗位' })
  return rows
})

const skillItems = computed(() => {
  const p = allProps.value
  const rows = []
  for (const s of p.skills || []) {
    const name = typeof s === 'string' ? s : s.name || s.skillName
    if (name) rows.push({ key: 'skill-' + name, title: name, sub: '技能' })
  }
  for (const c of p.collaborators || []) {
    const name = typeof c === 'string' ? c : c.name || c.employeeName
    if (name) rows.push({ key: 'collab-' + name, title: name, sub: '协作' })
  }
  return rows
})

/* 中心节点按场景下发的图标签匹配，不写死 EMPLOYEE：
 * 场景包把员工实体改名后，写死的标签会匹配不到节点，页面就只剩空档案。 */
const nodeProps = computed(() => {
  const want = String(centerType.value || '').toUpperCase()
  if (!want) return {}
  const nodes = graph.value?.nodes || []
  const hit = nodes.find((n) => String(n.label || n.type || '').toUpperCase() === want)
  return hit?.props || {}
})

function numberOrNull(v) {
  return v === null || v === undefined || v === '' ? null : Number(v)
}

/* 四项指标只在真实字段存在时显示数值；缺数用场景缺数提示，不显示 0 或横线。 */
const stats = computed(() => {
  const p = allProps.value
  const pick = (label, value) => ({
    label,
    value: value === null || !Number.isFinite(value) ? '当前场景未提供该指标' : String(value)
  })
  return [
    pick('参与项目', numberOrNull(p.projectCount)),
    pick('协作人数', numberOrNull(p.collabCount)),
    pick('绩效分', numberOrNull(p.performanceScore)),
    pick('司龄（月）', numberOrNull(p.tenureMonths))
  ]
})

const statNote = computed(() => {
  const missing = stats.value.filter((s) => s.value === '当前场景未提供该指标').length
  return missing ? missing + ' 项指标缺数：图上这个员工节点没有对应属性，先补齐员工档案再回来看。' : ''
})

const orgEmpty = '部门与岗位尚未提供：当前资料没有这两个字段，请从员工档案补齐。'
const skillEmpty = '技能与协作尚未提供：当前资料没有这些字段，请从员工档案补齐。'

/* 中心节点三件套放在依赖它们的 computed 之前：读代码的人先看到「查谁」，
 * 再看「怎么用」，不必来回翻。 */
const centerType = ref('')
const centerId = ref('')
const centerSampleId = ref('')

/* 本人是谁只认登录账号：演示图里的员工业务主键就是账号本身，
 * 而配置里的 sampleId 只是「这一类节点在图上的一个样本」。
 * 两者混用会让每个登录的人都看到同一个样本员工的档案。 */
const account = ref('')

/* 只读会话里的账号：档案页不需要整个 user store，
 * 而 store 未初始化时读它会把「没登录」变成异常。 */
function accountOf() {
  const user = getUser()
  return String(user?.account || user?.employeeId || '').trim()
}

/* 员工实体与中心编号都取自 /scene/current：图谱页与档案页必须用同一口径，
 * 各自猜一个编号会让两个页面看到不同的人。
 * 中心编号优先用登录账号，取不到才退回配置下发的示例节点。 */
async function loadCenter() {
  account.value = accountOf()
  try {
    const model = await sceneApi.sceneEntityTypes()
    const list = Array.isArray(model?.entityTypes) ? model.entityTypes : []
    const employee = list.find((e) => String(e?.key || '').toLowerCase() === 'employee')
    centerType.value = String(employee?.graphLabel || '').trim()
    centerSampleId.value = String(employee?.sampleId || '').trim()
    centerId.value = account.value || centerSampleId.value
  } catch {
    centerType.value = ''
    centerId.value = account.value
    centerSampleId.value = ''
  }
}

/* 后端原文（「目标不存在：节点 E:0001 不存在（40002）」）说明不了该做什么。
 * 按码翻成用户能执行的下一步，业务码只进控制台。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) return '图上没有与当前账号对应的员工节点：账号 ' + (account.value || '未绑定工号') + ' 还没进图。请管理员确认员工编号与账号一致，或先灌一次演示数据。'
  if (code === 60004) return '图库还没有可读数据，档案里的部门与岗位读不出来。先灌一次演示数据再回来看。'
  if (code === 30002 || code === 30003) return '当前账号没有读员工档案的权限，请管理员开通后刷新本页。'
  if (code === -1) return '档案没取到：请求没有送达后端。确认网关与 graph-service 已启动后刷新本页。'
  return '员工档案读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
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

    /* 中心节点由场景配置决定：企业包里的员工实体可能改叫别的图标签，
     * 写死 EMPLOYEE 会在改配置后查不到；编号优先取登录账号（本人），
     * 账号没绑工号时才退回配置下发的示例节点。 */
    await loadCenter()

    /* 三件事分别判断：场景里有没有员工实体、有没有可查的中心编号、
     * 接口通不通。任何一件缺都单独说清楚，不合并成「都读取失败」——
     * 那句话对用户没有信息量，也掩盖了真正该做的那一步。 */
    if (!centerType.value) {
      loadError.value = '当前场景没有声明员工实体，档案页读不到人。到「场景与跨场景」切到企业组织关系后再看。'
      return
    }
    if (!centerId.value) {
      loadError.value = '当前账号没有绑定员工编号，图上也没有员工示例节点，无法定位本人档案。请管理员补上员工编号后刷新本页。'
      return
    }

    const [me, g] = await Promise.allSettled([
      userApi.me(),
      graphApi.graph({ centerType: centerType.value, centerId: centerId.value, depth: 1, limit: 20, silent: true })
    ])
    profile.value = me.status === 'fulfilled' ? me.value : null
    graph.value = g.status === 'fulfilled' ? g.value : null
    if (g.status === 'rejected') {
      /* 档案接口只给姓名与业务主键，部门岗位在图上；图取不到就直接说明，
       * 否则页面会显示一排「当前场景未提供该指标」，看起来像数据缺失。 */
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
.profile-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}
@media (max-width: 767px) {
  .profile-grid {
    grid-template-columns: 1fr;
  }
}
</style>
