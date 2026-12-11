<template>
  <div ref="rootEl" class="org-page page">
    <header class="page-head">
      <div>
        <h1>组织架构</h1>
        <p class="head-note">按汇报线展开，点击部门可折叠其下属</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneName" />
    </header>

    <Panel title="汇报关系" class="org-panel">
      <template #meta>
        <span class="panel-note">{{ summary }}</span>
      </template>

      <div v-if="loading" class="org-empty">正在读取组织关系…</div>
      <!-- 场景不对、图里没有节点、查询失败是三件事，提示必须分开：
           混成一句「暂无组织数据」会让人反复灌数据，而真正该做的可能是切场景。 -->
      <div v-else-if="sceneNote" class="org-empty">{{ sceneNote }}</div>
      <div v-else-if="loadNote" class="org-empty">{{ loadNote }}</div>
      <div v-else-if="!roots.length" class="org-empty">
        图里还没有员工与部门节点。先灌一次演示数据，再回来看。
      </div>
      <div v-else class="org-canvas">
        <OrgNode
          v-for="r in roots"
          :key="r.id"
          :node="r"
          :collapsed="collapsed"
          @toggle="toggle"
        />
      </div>
    </Panel>

    <Panel title="部门分布" class="dept-panel">
      <template #meta>
        <span class="panel-note">按在岗人数排序</span>
      </template>
      <p v-if="deptNote" class="dept-note">{{ deptNote }}</p>
      <el-table :data="deptRows" size="small" empty-text="当前图里没有部门节点">
        <el-table-column prop="name" label="部门" />
        <el-table-column prop="headcount" label="在岗人数" align="right" width="120" />
        <el-table-column prop="avgTenure" label="平均司龄（月）" align="right" width="150" />
      </el-table>
    </Panel>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import OrgNode from '@/components/OrgNode.vue'
import MetaRow from '@/components/MetaRow.vue'
import { sceneApi, graphApi } from '@/api'
import { enterStagger } from '@/motion'

const rootEl = ref(null)
const loading = ref(true)
/* 这页依赖场景声明的员工实体。三种「没有数据」必须分开说：
 * 场景里没有员工实体（该切场景）、有实体但图上还没节点（该灌数据）、
 * 查询失败（该查服务）。混成一句「暂无组织数据」会把人引去做错的事。 */
const sceneNote = ref('')
const loadNote = ref('')
const sceneName = ref('')
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const nodes = ref([])
const edges = ref([])

/* 折叠状态默认全展开。为什么不全收起：进来看到的就是完整组织结构，
 * 想看细节再收，比先给人一个「什么都没有」的空架子好。 */
const collapsed = ref(new Set())

function toggle(id) {
  const next = new Set(collapsed.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  collapsed.value = next
}

// org-chart:pure:start
const MONTH_MS = 2629800000

function nodeType(n) {
  return String(n?.label || n?.type || '')
}

function rawNameOf(n) {
  const p = n?.props || {}
  const candidate = n?.name || p.name || p.employeeName || p.deptName || p.label || n?.id || ''
  return String(candidate).trim() || String(n?.id || '')
}

function shortIdOf(id) {
  const raw = String(id ?? '')
  const compact = raw.replace(/[^A-Za-z0-9_-]/g, '')
  return compact || raw
}

function makeLabels(nodes) {
  const counts = new Map()
  for (const n of nodes || []) {
    const name = rawNameOf(n)
    counts.set(name, (counts.get(name) || 0) + 1)
  }
  const labels = new Map()
  for (const n of nodes || []) {
    const id = String(n.id)
    const name = rawNameOf(n)
    labels.set(id, counts.get(name) > 1 ? name + '（' + shortIdOf(id) + '）' : name)
  }
  return labels
}

function titleOf(n) {
  const p = n?.props || n || {}
  const role = p.roleName || p.role || ''
  const level = p.level != null ? 'L' + p.level : ''
  return [role, level].filter(Boolean).join(' · ')
}

function edgeType(e) {
  return String(e?.type || e?.label || e?.relation || e?.relationType || '').toUpperCase()
}

function endpointId(value) {
  if (value == null) return ''
  if (typeof value === 'object') return String(value.id ?? value.key ?? value.businessId ?? '')
  return String(value)
}

function edgeTime(e) {
  const raw = e?.validFrom || e?.props?.validFrom || e?.properties?.validFrom
    || e?.startTime || e?.start || e?.valid_from || ''
  if (!raw) return NaN
  const ms = typeof raw === 'number' ? raw : Date.parse(raw)
  return Number.isFinite(ms) ? ms : NaN
}

function numericAttr(n, key) {
  const p = n?.props || {}
  const raw = p[key] ?? n?.[key]
  if (raw == null || raw === '') return null
  const value = Number(raw)
  return Number.isFinite(value) ? value : null
}

function employeeTenure(n, edge, nowMs) {
  const p = n?.props || {}
  const raw = p.tenureMonths ?? p.seniorityMonths ?? n?.tenureMonths
  if (raw != null && raw !== '') {
    const month = Number(raw)
    if (Number.isFinite(month) && month >= 0) return month
  }
  const started = edgeTime(edge)
  if (!Number.isFinite(started)) return 0
  const now = Number.isFinite(nowMs) ? nowMs : Date.now()
  const months = (now - started) / MONTH_MS
  return Math.max(0, Math.min(120, Math.round(months * 10) / 10))
}

function buildDeptRows(nodes, edges, nowMs) {
  const labels = makeLabels(nodes)
  const byId = new Map((nodes || []).map((n) => [String(n.id), n]))
  const membersByDept = new Map()
  const tenureByDept = new Map()
  const seenPair = new Set()
  const now = Number.isFinite(nowMs) ? nowMs : Date.now()

  for (const e of edges || []) {
    if (edgeType(e) !== 'MEMBER_OF') continue
    const deptId = endpointId(e.target || e.to || '')
    const empId = endpointId(e.source || e.from || '')
    const deptNode = byId.get(deptId)
    const empNode = byId.get(empId)
    if (!deptNode || !empNode) continue
    if (nodeType(deptNode).toUpperCase() !== 'DEPARTMENT') continue
    if (nodeType(empNode).toUpperCase() !== 'EMPLOYEE') continue
    const pairKey = empId + '->' + deptId
    if (seenPair.has(pairKey)) continue
    seenPair.add(pairKey)
    if (!membersByDept.has(deptId)) membersByDept.set(deptId, new Set())
    membersByDept.get(deptId).add(empId)
    if (!tenureByDept.has(deptId)) tenureByDept.set(deptId, [])
    tenureByDept.get(deptId).push(employeeTenure(empNode, e, now))
  }

  return (nodes || [])
    .filter((n) => nodeType(n).toUpperCase() === 'DEPARTMENT')
    .map((n) => {
      const id = String(n.id)
      const members = membersByDept.get(id) || new Set()
      const tenures = tenureByDept.get(id) || []
      const explicitHeadcount = numericAttr(n, 'headcount')
      const explicitAvgTenure = numericAttr(n, 'avgTenure')
      const headcount = explicitHeadcount != null ? explicitHeadcount : members.size
      const avgTenure = explicitAvgTenure != null
        ? explicitAvgTenure
        : (tenures.length ? tenures.reduce((sum, value) => sum + value, 0) / tenures.length : 0)
      return {
        id,
        name: labels.get(id) || rawNameOf(n),
        headcount: Number(headcount),
        avgTenure: Number(avgTenure).toFixed(1),
        estimated: explicitHeadcount == null || explicitAvgTenure == null,
      }
    })
    .sort((a, b) => b.headcount - a.headcount || a.name.localeCompare(b.name, 'zh-CN'))
}

function buildOrgTree(nodes, edges) {
  const labels = makeLabels(nodes)
  const byId = new Map((nodes || []).map((n) => [String(n.id), n]))
  const childrenOf = new Map()
  const hasBoss = new Set()

  /* REPORTS_TO 的 source 是下属、target 是上级；方向写反会把树从最底层长出来。 */
  for (const e of edges || []) {
    if (edgeType(e) !== 'REPORTS_TO') continue
    const subordinate = endpointId(e.source || e.from || '')
    const boss = endpointId(e.target || e.to || '')
    if (!byId.has(subordinate) || !byId.has(boss) || subordinate === boss) continue
    if (!childrenOf.has(boss)) childrenOf.set(boss, [])
    const list = childrenOf.get(boss)
    if (!list.includes(subordinate)) list.push(subordinate)
    hasBoss.add(subordinate)
  }

  /* 数据出现环时按路径截断，不让递归把浏览器卡死。 */
  function build(id, depth, seen) {
    const n = byId.get(id)
    const name = n ? (labels.get(String(id)) || rawNameOf(n)) : String(id)
    const title = n ? titleOf(n) : ''
    if (seen.has(id) || depth > 12) {
      return { id, name, title, children: [] }
    }
    seen.add(id)
    const kids = (childrenOf.get(id) || []).map((k) => build(k, depth + 1, seen))
    return { id, name, title, children: kids }
  }

  const allEmployee = (nodes || []).filter((n) => nodeType(n).toUpperCase() === 'EMPLOYEE')
  const allIds = allEmployee.map((n) => String(n.id))
  const naturalRoots = allIds.filter((id) => !hasBoss.has(id))
  const reachable = new Set()
  const walk = (id) => {
    if (reachable.has(id)) return
    reachable.add(id)
    for (const c of childrenOf.get(id) || []) walk(c)
  }
  naturalRoots.forEach(walk)
  /* 真实数据常不构成严格树：把根覆盖不到且有下属的人提升为根，避免只显示孤立节点。 */
  const orphanRoots = allIds.filter((id) => !reachable.has(id) && (childrenOf.get(id) || []).length > 0)
  const rootIds = [...naturalRoots, ...orphanRoots]
  if (!rootIds.length && allEmployee.length) {
    return allEmployee.map((n) => ({
      id: String(n.id),
      name: labels.get(String(n.id)) || rawNameOf(n),
      title: titleOf(n),
      children: [],
    }))
  }
  return rootIds.map((id) => build(id, 0, new Set()))
}
// org-chart:pure:end

const tree = computed(() => buildOrgTree(nodes.value, edges.value))
const roots = computed(() => tree.value)

const summary = computed(() => {
  const depts = nodes.value.filter((n) => nodeType(n).toUpperCase() === 'DEPARTMENT').length
  const emps = nodes.value.filter((n) => nodeType(n).toUpperCase() === 'EMPLOYEE').length
  if (!emps && !depts) return '这一屏还没有可展示的节点'
  return emps + ' 名员工 · ' + depts + ' 个部门'
})

const statsNow = computed(() => {
  const ms = Date.parse(dataAsOf.value)
  return Number.isFinite(ms) ? ms : Date.now()
})

const deptRows = computed(() => buildDeptRows(nodes.value, edges.value, statsNow.value))

const deptNote = computed(() => {
  const rows = deptRows.value
  if (!rows.length) return ''
  return rows.some((r) => r.estimated)
    ? '在岗人数按部门隶属关系统计；平均司龄优先取员工属性，缺失时按关系生效时间估算。'
    : '在岗人数与平均司龄取自部门业务属性。'
})

/* 员工实体从场景配置的 entityTypes 里找，不按场景 id 硬判：
 * 场景包换名（员工改叫别的 key）时，这里跟着配置走而不是跟着代码走。 */
function employeeEntityOf(entityTypes) {
  const list = Array.isArray(entityTypes) ? entityTypes : []
  return list.find((e) => String(e?.key || '').toLowerCase() === 'employee') || null
}

/* 后端原文（「目标不存在：节点 E:0001 不存在（40002）」）对用户没有可操作性。
 * 这里按错误码翻成「哪里不对、下一步做什么」，不把业务码原文甩到页面上。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) {
    return '场景配置里的员工示例节点在图里找不到，多半是配置与图数据不同步。先在场景页重新灌一次演示数据；仍然这样就把发生时间告诉管理员。'
  }
  if (code === 60004) {
    return '图库还没有可读的数据，组织关系读不出来。先灌一次演示数据，再回来看。'
  }
  if (code === 10001) {
    return '汇报层级超过两跳上限，这一版只展开两跳内的汇报线。'
  }
  if (code === 30002 || code === 30003) {
    return '当前账号没有读组织关系的权限，请管理员开通后刷新本页。'
  }
  if (code === -1) {
    return '组织关系没取到：请求没有送达后端。确认网关与 graph-service 已启动后刷新本页。'
  }
  return '组织关系读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
}

onMounted(async () => {
  let currentScene = null
  try {
    currentScene = await sceneApi.current()
    sceneName.value = currentScene?.name || currentScene?.sceneId || ''
  } catch {
    sceneName.value = ''
  }

  const employee = employeeEntityOf(currentScene?.entityTypes)
  if (!employee) {
    sceneNote.value = '当前生效的是「' + (sceneName.value || '未知场景')
      + '」，这个场景没有员工实体，组织架构属于企业场景。到「场景与跨场景」切到企业组织关系后再看。'
    loading.value = false
    return
  }

  /* 中心节点用配置下发的示例编号，不写死：演示图灌入后员工业务主键是裸序号，
   * 写死 E:0001 只会换来一次必然失败的 40002，而页面看起来像「图里没数据」。
   * 示例编号本身就取自图上的真实节点，取不到说明这一类节点还没有，
   * 此时直接给空态，不发那个注定失败的请求。 */
  const centerType = String(employee.graphLabel || '').trim()
  const centerId = String(employee.sampleId || '').trim()
  if (!centerType || !centerId) {
    loadNote.value = '本场景暂无可展示的组织数据，请先灌演示数据：图上还没有员工节点，取不到可展开的中心。'
    loading.value = false
    return
  }

  try {
    /* 以员工为中心取两跳：员工→部门、员工→员工（汇报线）都在这两跳内。
     * silent：这一页自己承载失败提示，再弹一条全局气泡会说同一件事。 */
    const g = await graphApi.graph({ centerType, centerId, depth: 2, limit: 200, silent: true })
    nodes.value = g?.nodes || []
    edges.value = g?.edges || []
  } catch (err) {
    nodes.value = []
    edges.value = []
    loadNote.value = explainGraphError(err)
  } finally {
    loading.value = false
  }

  if (rootEl.value) enterStagger(rootEl.value, { selector: '.org-panel, .dept-panel' })
})
</script>

<style scoped>
/* 递归节点自带卡片样式，这里只保留画布与页面内的状态容器。 */
.org-canvas {
  overflow-x: auto;
  padding: 8px 0;
}

.org-empty {
  padding: 32px 0;
  color: var(--ink-500);
  font-size: 13px;
}

.dept-panel {
  margin-top: 16px;
}

.dept-note {
  margin-bottom: 12px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
</style>
