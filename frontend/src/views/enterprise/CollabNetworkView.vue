<template>
  <div ref="rootEl" class="collab-page page">
    <header class="page-head">
      <div>
        <h1>项目协作网络</h1>
        <p class="head-note">按项目汇总参与人数与协作密度，选中项目可看成员之间的协作关系</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneName" />
    </header>

    <Panel title="项目一览" class="project-panel">
      <template #meta>
        <span class="panel-note">{{ summary }}</span>
      </template>

      <div v-if="loading" class="collab-empty">正在读取协作关系…</div>
      <!-- 三种「没有数据」必须分开说：场景没有对应实体（该切场景）、
           图里还没有节点（该灌数据）、接口失败（该查服务）。
           混成一句「暂无协作数据」会让人反复灌数据，而真正该做的可能是切场景。 -->
      <div v-else-if="sceneNote" class="collab-empty">{{ sceneNote }}</div>
      <div v-else-if="loadNote" class="collab-empty">{{ loadNote }}</div>
      <div v-else-if="!projectRows.length" class="collab-empty">
        本场景暂无可展示的协作数据，请先灌演示数据。
      </div>
      <template v-else>
        <el-table
          :data="projectRows"
          row-key="id"
          size="small"
          highlight-current-row
          :current-row-key="selectedId"
          empty-text="当前图里没有项目节点"
          @row-click="selectProject"
        >
          <el-table-column prop="name" label="项目" min-width="180" />
          <el-table-column prop="memberCount" label="参与人数" align="right" width="110" />
          <el-table-column prop="collabText" label="协作条数" align="right" width="110" />
          <el-table-column prop="densityText" label="协作密度" align="right" width="110" />
          <el-table-column prop="avgProjectText" label="人均参与项目" align="right" width="130" />
        </el-table>
        <p class="table-note">{{ densityNote }}</p>
      </template>
    </Panel>

    <Panel title="协作关系" class="relation-panel">
      <template #meta>
        <span class="panel-note">{{ relationMeta }}</span>
      </template>

      <div v-if="loading" class="collab-empty">正在读取协作关系…</div>
      <div v-else-if="sceneNote || loadNote" class="collab-empty">上面的取数问题解决后，这里才有内容。</div>
      <div v-else-if="!relationRows.length" class="collab-empty">{{ relationEmpty }}</div>
      <el-table
        v-else
        :data="relationRows"
        size="small"
        empty-text="这个项目的成员之间还没有记录协作关系"
      >
        <el-table-column prop="pair" label="协作双方" min-width="220" />
        <el-table-column prop="weightText" label="协作强度" align="right" width="110" />
        <el-table-column prop="collabText" label="双方协作条数" align="right" width="130" />
        <el-table-column prop="performanceText" label="双方绩效分" align="right" width="130" />
      </el-table>
      <p v-if="relationRows.length" class="table-note">
        协作强度取协作关系的权重属性；绩效分取员工节点的绩效属性，没有记录的显示「未记录」，不按 0 计算。
      </p>
    </Panel>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import MetaRow from '@/components/MetaRow.vue'
import { sceneApi, graphApi } from '@/api'
import { enterStagger } from '@/motion'

const rootEl = ref(null)
const loading = ref(true)
/* 这页依赖场景声明的员工与项目两类实体，缺哪一类都要说清是「场景不对」而不是「没数据」。
 * 三种「没有数据」分开承载：sceneNote（场景没有实体）、loadNote（查询失败）、
 * 模板里的空表格（查询成功但图里没有项目节点）。 */
const sceneNote = ref('')
const loadNote = ref('')
const sceneName = ref('')
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const nodes = ref([])
const edges = ref([])
const selectedId = ref('')

// collab-network:pure:start
/* 图上实际读到的字段（企业场景）：
 *   项目节点 props：memberCount / durationDays / completionRate / overBudget
 *   员工节点 props：tenureMonths / projectCount / collabCount / performanceScore / overtimeHours
 *   关系：WORKS_ON（员工→项目）、COLLABORATES（员工↔员工，properties.weight）
 * 配置里声明但图上没有写值的属性一律按缺失处理，不用 0 冒充：
 * 缺 memberCount 回落到 WORKS_ON 计数，缺 weight 显示「未记录」。
 * 这样做的原因：0 与「没记录」在协作场景里含义相反，混用会让密度看起来「很低」而不是「没有数据」。
 */
function nodeType(n) {
  return String(n?.label || n?.type || '')
}

function rawNameOf(n) {
  const p = n?.props || {}
  const candidate = n?.name || p.name || p.employeeName || p.projectName || p.label || n?.id || ''
  return String(candidate).trim() || String(n?.id || '')
}

function shortIdOf(id) {
  const raw = String(id ?? '')
  const compact = raw.replace(/[^A-Za-z0-9_-]/g, '')
  return compact || raw
}

/* 演示图里同名节点很常见（员工 1、项目 2 这类生成名），不消歧会出现两行一模一样。 */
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

function endpointId(value) {
  if (value == null) return ''
  if (typeof value === 'object') return String(value.id ?? value.key ?? value.businessId ?? '')
  return String(value)
}

function edgeType(e) {
  return String(e?.type || e?.label || e?.relation || e?.relationType || '').toUpperCase()
}

function edgeWeight(e) {
  const raw = e?.props?.weight ?? e?.properties?.weight ?? e?.weight
  if (raw == null || raw === '') return null
  const value = Number(raw)
  return Number.isFinite(value) ? value : null
}

function numericAttr(n, key) {
  const p = n?.props || {}
  const raw = p[key] ?? n?.[key]
  if (raw == null || raw === '') return null
  const value = Number(raw)
  return Number.isFinite(value) ? value : null
}

/* 协作密度 = 成员之间实际记录的协作关系数 ÷ 成员两两配对数。
 * 成员不足两人时没有配对数，密度不存在（返回 null），不写成 0——
 * 「一个人没有协作」与「两个人还没协作」不是同一件事。 */
function densityOf(pairCount, memberCount) {
  const pairs = (memberCount * (memberCount - 1)) / 2
  if (memberCount < 2 || pairs <= 0) return null
  return Math.min(1, pairCount / pairs)
}

function pctText(ratio) {
  if (ratio == null) return '—'
  return (Math.round(ratio * 1000) / 10).toFixed(1) + '%'
}

function numText(value) {
  if (value == null) return '—'
  return (Math.round(value * 10) / 10).toFixed(1)
}

function buildProjectRows(nodes, edges) {
  const labels = makeLabels(nodes)
  const byId = new Map((nodes || []).map((n) => [String(n.id), n]))
  const membersByProject = new Map()
  const collabPairs = []

  for (const e of edges || []) {
    const type = edgeType(e)
    const from = endpointId(e.source ?? e.from)
    const to = endpointId(e.target ?? e.to)
    if (!from || !to) continue
    if (type === 'WORKS_ON') {
      /* WORKS_ON 的 source 是员工、target 是项目；方向读反会把项目算成成员，
       * 于是每个项目的参与人数都变成 0，而页面看起来只是「没有协作」。 */
      const project = byId.get(to)
      const employee = byId.get(from)
      if (!project || !employee) continue
      if (nodeType(project).toUpperCase() !== 'PROJECT') continue
      if (nodeType(employee).toUpperCase() !== 'EMPLOYEE') continue
      if (!membersByProject.has(to)) membersByProject.set(to, new Set())
      membersByProject.get(to).add(from)
      continue
    }
    if (type === 'COLLABORATES') {
      const a = byId.get(from)
      const b = byId.get(to)
      if (!a || !b) continue
      if (nodeType(a).toUpperCase() !== 'EMPLOYEE' || nodeType(b).toUpperCase() !== 'EMPLOYEE') continue
      collabPairs.push({ a: from, b: to })
    }
  }

  return (nodes || [])
    .filter((n) => nodeType(n).toUpperCase() === 'PROJECT')
    .map((n) => {
      const id = String(n.id)
      const members = membersByProject.get(id) || new Set()
      const declared = numericAttr(n, 'memberCount')
      const memberCount = declared != null ? declared : members.size
      /* 只有两端都属于本项目的协作关系才算这个项目的协作密度；
       * 跨项目协作属于员工的个人协作网络，算进来会把密度抬到失真。 */
      const seen = new Set()
      let pairCount = 0
      for (const p of collabPairs) {
        if (!members.has(p.a) || !members.has(p.b)) continue
        const key = [p.a, p.b].sort().join('|')
        if (seen.has(key)) continue
        seen.add(key)
        pairCount += 1
      }
      const density = densityOf(pairCount, memberCount)
      const projectCounts = [...members]
        .map((mid) => numericAttr(byId.get(mid), 'projectCount'))
        .filter((v) => v != null)
      const avgProject = projectCounts.length
        ? projectCounts.reduce((sum, v) => sum + v, 0) / projectCounts.length
        : null
      return {
        id,
        name: labels.get(id) || rawNameOf(n),
        memberCount: Number(memberCount),
        memberEstimated: declared == null,
        collabCount: pairCount,
        collabText: String(pairCount),
        density,
        densityText: pctText(density),
        avgProject,
        avgProjectText: numText(avgProject),
        memberIds: [...members],
      }
    })
    .sort((a, b) => b.memberCount - a.memberCount || a.name.localeCompare(b.name, 'zh-CN'))
}

function buildRelationRows(nodes, edges, memberIds) {
  const labels = makeLabels(nodes)
  const byId = new Map((nodes || []).map((n) => [String(n.id), n]))
  const members = new Set((memberIds || []).map((id) => String(id)))
  const seen = new Set()
  const rows = []

  for (const e of edges || []) {
    if (edgeType(e) !== 'COLLABORATES') continue
    const from = endpointId(e.source ?? e.from)
    const to = endpointId(e.target ?? e.to)
    if (!from || !to || from === to) continue
    if (!members.has(from) || !members.has(to)) continue
    const a = byId.get(from)
    const b = byId.get(to)
    if (!a || !b) continue
    if (nodeType(a).toUpperCase() !== 'EMPLOYEE' || nodeType(b).toUpperCase() !== 'EMPLOYEE') continue
    /* COLLABORATES 是无向关系，两个方向各存一条时只保留一行，
     * 否则同一个协作对会重复出现，条数也与密度对不上。 */
    const key = [from, to].sort().join('|')
    if (seen.has(key)) continue
    seen.add(key)
    const weight = edgeWeight(e)
    const collabA = numericAttr(a, 'collabCount')
    const collabB = numericAttr(b, 'collabCount')
    const perfA = numericAttr(a, 'performanceScore')
    const perfB = numericAttr(b, 'performanceScore')
    rows.push({
      id: key,
      pair: (labels.get(from) || rawNameOf(a)) + ' ↔ ' + (labels.get(to) || rawNameOf(b)),
      weight,
      weightText: weight == null ? '未记录' : weight.toFixed(2),
      collabText: collabA == null && collabB == null ? '未记录' : (collabA ?? '—') + ' / ' + (collabB ?? '—'),
      performanceText: perfA == null && perfB == null ? '未记录' : numText(perfA) + ' / ' + numText(perfB),
    })
  }

  return rows.sort((x, y) => {
    const wx = x.weight == null ? -1 : x.weight
    const wy = y.weight == null ? -1 : y.weight
    return wy - wx || x.pair.localeCompare(y.pair, 'zh-CN')
  })
}

/* 两个中心各查一次子图后合并：以员工为中心能补齐项目中心那一侧漏掉的同项目成员，
 * 以项目为中心能补齐员工还没参与任何项目的项目节点。按 id 与「起点+类型+终点」去重。 */
function mergeGraphs(results) {
  const nodeMap = new Map()
  const edgeMap = new Map()
  for (const g of results || []) {
    for (const n of g?.nodes || []) {
      const id = String(n?.id ?? '')
      if (!id || nodeMap.has(id)) continue
      nodeMap.set(id, n)
    }
    for (const e of g?.edges || []) {
      const from = endpointId(e?.source ?? e?.from)
      const to = endpointId(e?.target ?? e?.to)
      const key = from + '|' + edgeType(e) + '|' + to
      if (edgeMap.has(key)) continue
      edgeMap.set(key, e)
    }
  }
  return { nodes: [...nodeMap.values()], edges: [...edgeMap.values()] }
}
// collab-network:pure:end

const projectRows = computed(() => buildProjectRows(nodes.value, edges.value))

const selectedRow = computed(
  () => projectRows.value.find((r) => r.id === selectedId.value) || projectRows.value[0] || null
)

const relationRows = computed(() =>
  selectedRow.value ? buildRelationRows(nodes.value, edges.value, selectedRow.value.memberIds) : []
)

const coverageNote = ref('')
/** 图里真实存在的项目/员工总数（来自 /graph/nodes），拿不到时为 null。 */
const totalProjects = ref(null)
const totalEmployees = ref(null)

const summary = computed(() => {
  const projects = totalProjects.value ?? projectRows.value.length
  const employees = totalEmployees.value
    ?? nodes.value.filter((n) => nodeType(n).toUpperCase() === 'EMPLOYEE').length
  if (!projects && !employees) return '这一屏还没有可展示的节点'
  return projects + ' 个项目 · ' + employees + ' 名员工' + coverageNote.value
})

const densityNote = computed(() => {
  const rows = projectRows.value
  if (!rows.length) return ''
  const estimated = rows.some((r) => r.memberEstimated)
  const head = estimated
    ? '参与人数优先取项目属性，属性缺失时按「参与项目」关系统计；'
    : '参与人数取自项目属性；'
  return head + '协作密度 = 成员之间已记录的协作关系数 ÷ 成员两两配对数。'
})

const relationMeta = computed(() => {
  const row = selectedRow.value
  if (!row) return ''
  return row.name + ' · ' + row.memberCount + ' 人'
})

const relationEmpty = computed(() => {
  const row = selectedRow.value
  if (!row) return '先在上面选一个项目，再看成员之间的协作关系。'
  if (row.memberCount < 2) return '该项目目前只有一名成员，还构不成协作关系。'
  return '这个项目的成员之间还没有记录协作关系。'
})

function selectProject(row) {
  if (!row) return
  selectedId.value = row.id
}

/* 实体从场景配置的 entityTypes 里按 key 找，不按场景 id 硬判：
 * 场景包换名时这里跟着配置走，而不是跟着代码走。 */
function entityOf(entityTypes, key) {
  const list = Array.isArray(entityTypes) ? entityTypes : []
  return list.find((e) => String(e?.key || '').toLowerCase() === key) || null
}

/* 中心节点用配置下发的示例编号，不写死：演示图灌入后业务主键是裸序号，
 * 写死一个编号只会换来一次必然失败的 40002，而页面看起来像「图里没数据」。
 * 示例编号本身就取自图上的真实节点，取不到说明这一类节点还没有，
 * 此时直接给空态，不发那个注定失败的请求。 */
function centerOf(entity) {
  const graphLabel = String(entity?.graphLabel || '').trim()
  const sampleId = String(entity?.sampleId || '').trim()
  if (!graphLabel || !sampleId) return null
  return { graphLabel, sampleId }
}

/* 后端原文（「目标不存在：节点 E:0001 不存在（40002）」）对用户没有可操作性。
 * 这里按错误码翻成「哪里不对、下一步做什么」，不把业务码原文甩到页面上。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) {
    return '场景配置里的示例节点在图里找不到（40002 节点不存在），多半是配置与图数据不同步。先在场景页重新灌一次演示数据；仍然这样就把发生时间告诉管理员。'
  }
  if (code === 60004) {
    return '图库还没有可读的数据（60004 图未就绪），协作关系读不出来。先灌一次演示数据，再回来看。'
  }
  /* graph-service 内部错误是 50000，realtime-service 是 99999，两个都要认。 */
  if (code === 50000 || code === 99999) {
    return '图查询服务暂时不可用，这一屏的数据没取到。稍后重试；一直这样就把发生时间告诉管理员。'
  }
  return '协作关系读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
}

async function load() {
  let currentScene = null
  try {
    currentScene = await sceneApi.current()
    sceneName.value = currentScene?.name || currentScene?.sceneId || ''
  } catch {
    sceneName.value = ''
  }

  const employee = entityOf(currentScene?.entityTypes, 'employee')
  const project = entityOf(currentScene?.entityTypes, 'project')
  if (!employee || !project) {
    sceneNote.value = '当前生效的是「' + (sceneName.value || '未知场景')
      + '」，这个场景没有' + (employee ? '项目' : '员工')
      + '实体，项目协作网络属于企业场景。到「场景与跨场景」切到企业组织关系后再看。'
    loading.value = false
    return
  }

  const employeeCenter = centerOf(employee)
  const projectCenter = centerOf(project)
  if (!employeeCenter || !projectCenter) {
    loadNote.value = '本场景暂无可展示的协作数据，请先灌演示数据：图上还没有'
      + (employeeCenter ? '项目' : '员工') + '节点，取不到可展开的中心。'
    loading.value = false
    return
  }

  try {
    /* 两个中心各取两跳：项目→成员（WORKS_ON）、成员↔成员（COLLABORATES）都在两跳内。
     * silent：这一页自己承载失败提示，再弹一条全局气泡会说同一件事。
     * 用 Promise.all 而不是各自兜底：只拿到一半子图会让密度偏低却看不出来，
     * 比整体失败更容易误导。 */
    const results = await Promise.all([
      graphApi.graph({ centerType: employeeCenter.graphLabel, centerId: employeeCenter.sampleId, depth: 2, limit: 200, silent: true }),
      graphApi.graph({ centerType: projectCenter.graphLabel, centerId: projectCenter.sampleId, depth: 2, limit: 200, silent: true }),
    ])
    let merged = mergeGraphs(results)

    /* 子图按中心点取连通分量，不保证覆盖全部项目。
     * 实测：3 个项目彼此没有共享成员时，只从第一个项目取两跳只拿到 2 个项目，
     * 汇总写成「2 个项目 · 7 名员工」，而图里其实是 3 项目 8 员工。
     *
     * 修法：先用 /graph/nodes 按类型列出图里真实存在的全部项目与员工（只读、走 JWT），
     * 再对「首轮子图没覆盖到的项目」逐个补取两跳。
     * 为什么不能只靠边推：WORKS_ON 只覆盖有成员的项目，空项目推不出来。 */
    let allProjects = []
    let allEmployees = []
    try {
      const [projPage, empPage] = await Promise.all([
        graphApi.nodes({ nodeType: projectCenter.graphLabel, page: 1, size: 500 }),
        graphApi.nodes({ nodeType: employeeCenter.graphLabel, page: 1, size: 500 })
      ])
      allProjects = projPage?.items || []
      allEmployees = empPage?.items || []
    } catch {
      /* 列节点失败不阻断：退回只用子图结果，汇总会偏小但不至于整页报错。 */
    }

    const seenProjects = new Set(
      merged.nodes
        .filter((n) => String(n.label || '') === projectCenter.graphLabel)
        .map((n) => String(n.id))
    )
    const missingProjects = allProjects
      .map((n) => String(n.globalId ?? n.id ?? ''))
      .filter((id) => id && !seenProjects.has(id))
    const toFetch = missingProjects.slice(0, 8)
    if (toFetch.length) {
      const more = await Promise.all(
        toFetch.map((id) =>
          graphApi
            .graph({ centerType: projectCenter.graphLabel, centerId: id, depth: 2, limit: 200, silent: true })
            .catch(() => null)
        )
      )
      merged = mergeGraphs([merged, ...more.filter(Boolean)])
    }
    nodes.value = merged.nodes
    edges.value = merged.edges
    /* 汇总按「图里真实有多少」：列节点拿到的总数是权威值，
     * 子图只用来取属性与协作关系。拿不到总数时才退回子图计数。 */
    totalProjects.value = allProjects.length || null
    totalEmployees.value = allEmployees.length || null
    coverageNote.value = missingProjects.length > 8 ? '（项目较多，本屏只展开前 8 个）' : ''
  } catch (err) {
    nodes.value = []
    edges.value = []
    loadNote.value = explainGraphError(err)
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  await load()
  // 两屏入场：项目一览与协作关系，合计两个元素，在每屏三个的预算内。
  if (rootEl.value) enterStagger(rootEl.value, { selector: '.project-panel, .relation-panel' })
})
</script>

<style scoped>
.collab-empty {
  padding: 32px 0;
  color: var(--ink-500);
  font-size: 13px;
  line-height: 20px;
}

.panel-note {
  color: var(--ink-500);
  font-size: 12px;
}

.table-note {
  margin-top: 12px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}

.relation-panel {
  margin-top: 16px;
}
</style>
