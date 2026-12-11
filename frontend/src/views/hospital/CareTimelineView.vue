<template>
  <div ref="rootEl" class="care-page page">
    <header class="page-head">
      <div>
        <h1>诊疗时间线</h1>
        <p class="head-note">按就诊时间回看患者与医生的接触轨迹</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneName" />
    </header>

    <Panel title="最近就诊" class="tl-panel">
      <template #meta>
        <span class="panel-note">{{ summary }}</span>
      </template>

      <div v-if="loading" class="tl-empty">正在读取诊疗关系…</div>
      <!-- 场景不对与没有数据要分开说：混在一起会让人去灌数据，而该做的是切场景。 -->
      <div v-else-if="wrongScene" class="tl-empty">
        当前生效的是「{{ sceneName }}」，诊疗时间线属于医院场景。
        到「场景与跨场景」切到医院诊疗关系后再看。
      </div>
      <div v-else-if="loadNote" class="tl-empty">{{ loadNote }}</div>
      <div v-else-if="!visits.length" class="tl-empty">
        图里还没有诊疗数据。先灌一次演示数据，或在场景页切到「医院诊疗关系」。
      </div>
      <ol v-else class="tl-list">
        <li v-for="v in visits" :key="v.id" class="tl-item">
          <div class="tl-dot" />
          <div class="tl-body">
            <div class="tl-head">
              <span class="tl-title">{{ v.patient }} 就诊于 {{ v.doctor }}</span>
              <span class="tl-time">{{ v.time }}</span>
            </div>
            <div class="tl-tags">
              <span v-if="v.dept" class="tl-tag">{{ v.dept }}</span>
              <span v-if="v.duration" class="tl-tag">{{ v.duration }} 分钟</span>
              <span v-if="v.cost" class="tl-tag">{{ v.cost }} 元</span>
            </div>
          </div>
        </li>
      </ol>
    </Panel>

    <Panel title="科室负载" class="dept-panel">
      <template #meta>
        <span class="panel-note">按床位使用率排序</span>
      </template>
      <p v-if="deptNote" class="dept-note">{{ deptNote }}</p>
      <el-table :data="deptRows" size="small" empty-text="还没有科室数据">
        <el-table-column prop="name" label="科室" />
        <el-table-column prop="beds" label="床位" align="right" width="100" />
        <el-table-column prop="occupancy" label="使用率" align="right" width="110" />
        <el-table-column prop="staff" label="在岗" align="right" width="100" />
      </el-table>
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
// 这页依赖医院场景的 Patient / Visit 实体；别的场景取图会是空的，要另给提示
const wrongScene = ref(false)
const sceneName = ref('')
/* 查询失败与「图里没有数据」要分开说：前者该查服务，后者该灌数据。
 * 合并成一句「还没有诊疗数据」会让人白灌一次。 */
const loadNote = ref('')
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const nodes = ref([])
const edges = ref([])

const byId = computed(() => {
  const m = new Map()
  for (const n of nodes.value) m.set(String(n.id), n)
  return m
})

/* 节点类型在 label 字段里（值形如 "ClinicDept"），不是 type。
 * 按 n.type 判断会全落空，页面显示「暂无数据」而数据其实在。 */
function nodeType(n) {
  return String(n?.label || n?.type || '').toUpperCase()
}

function label(n, fallback) {
  const p = n?.props || {}
  return p.name || p.patientName || p.doctorName || p.deptName || p.visitId || fallback
}

/* 一次就诊涉及三条边：PATIENT_OF（谁）、TREATED_BY（谁看）、IN_DEPT（哪个科）。
 * 把它们按就诊节点聚起来，才知道同一次就诊的完整上下文——
 * 只看单条边会得到「某人属于某患者」这种没意义的片段。 */
const visits = computed(() => {
  const acc = new Map()
  const ensure = (id) => {
    if (!acc.has(id)) {
      acc.set(id, { id, patient: '—', doctor: '—', dept: '', duration: null, cost: null, at: null })
    }
    return acc.get(id)
  }

  for (const e of edges.value) {
    if (e.type === 'PATIENT_OF') {
      const v = ensure(String(e.source))
      v.patient = label(byId.value.get(String(e.target)), '患者')
      v.at = v.at || e.validFrom || null
    } else if (e.type === 'TREATED_BY') {
      const v = ensure(String(e.source))
      v.doctor = label(byId.value.get(String(e.target)), '医生')
    } else if (e.type === 'IN_DEPT') {
      const v = ensure(String(e.source))
      v.dept = label(byId.value.get(String(e.target)), '')
    }
  }

  // 时长与费用挂在就诊节点属性上，不在边上
  for (const [id, v] of acc) {
    const n = byId.value.get(id)
    const p = n?.props || {}
    v.duration = p.durationMin ?? null
    v.cost = p.costAmount ?? null
    if (!v.at) v.at = p.occurredAt || p.visitAt || null
  }

  return [...acc.values()]
    .sort((a, b) => String(b.at || '').localeCompare(String(a.at || '')))
    .slice(0, 12)
    .map((v) => ({
      ...v,
      time: v.at ? String(v.at).replace('T', ' ').slice(0, 16) : '时间未记录',
    }))
})

const summary = computed(() => {
  if (!visits.value.length) return '暂无就诊记录'
  // 时间缺失时说明白：看起来像「时间列坏了」，其实是演示数据没生成时间属性
  const noTime = visits.value.filter((v) => v.at == null).length
  const base = `共 ${visits.value.length} 次就诊记录`
  return noTime === visits.value.length
    ? `${base}（演示数据未生成就诊时间，按记录顺序展示）`
    : base
})

/* 演示数据不编造业务数值，床位/使用率/在岗人数取不到是正常的。
 * 显示一排横线会让人以为页面坏了，直接说明缺什么。 */
const deptNote = computed(() => {
  const rows = deptRows.value
  if (!rows.length) return ''
  const missing = rows.filter((r) => r.beds === '-' || r.occupancy === '-').length
  if (!missing) return ''
  return `${missing} 个科室缺床位与使用率：当前演示数据只灌了科室名称，未生成业务属性。`
})

const deptRows = computed(() => {
  return nodes.value
    .filter((n) => ['CLINICDEPT', 'DEPARTMENT'].includes(nodeType(n)))
    .map((n) => {
      const p = n.props || {}
      const occ = p.occupancyRate
      return {
        name: p.name || p.deptName || n.id,
        beds: p.bedCount ?? '-',
        // 使用率后端给的是 0~1 的小数，展示成百分比更直观
        occupancy: occ != null ? (Number(occ) * 100).toFixed(0) + '%' : '-',
        staff: p.staffCount ?? '-',
      }
    })
    .sort((a, b) => parseFloat(b.occupancy) - parseFloat(a.occupancy))
})

/* 场景里的实体清单决定这页能不能查：没有患者或就诊实体，
 * 说明当前业务域不提供诊疗数据，这时不该发一个注定失败的请求。 */
function entityByKey(entityTypes, key) {
  const list = Array.isArray(entityTypes) ? entityTypes : []
  return list.find((e) => String(e?.key || '').toLowerCase() === key) || null
}

/* 后端原文（「目标不存在：节点 PT:0001 不存在（40002）」）对用户没有可操作性。
 * 按码翻成「哪里不对、下一步做什么」，业务码只进控制台。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) {
    return '场景配置里的示例患者节点在图里找不到，多半是配置与图数据不同步。先在场景页重新灌一次演示数据；仍然这样就把发生时间告诉管理员。'
  }
  if (code === 60004) return '图库还没有可读数据，诊疗关系读不出来。先灌一次演示数据再回来看。'
  if (code === 30002 || code === 30003) return '当前账号没有读诊疗关系的权限，请管理员开通后刷新本页。'
  if (code === -1) return '诊疗关系没取到：请求没有送达后端。确认网关与 graph-service 已启动后刷新本页。'
  return '诊疗关系读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
}

onMounted(async () => {
  const cur = await sceneApi.current().catch(() => null)
  sceneName.value = cur?.name || cur?.sceneId || ''

  const patient = entityByKey(cur?.entityTypes, 'patient')
  const visit = entityByKey(cur?.entityTypes, 'visit')
  if (!patient || !visit) {
    wrongScene.value = true
    loading.value = false
    return
  }

  /* 中心节点只认配置下发的示例编号，不再按 0001..0008 硬编码：
   * 演示图灌入后患者业务主键由场景包的 idPrefix 与序号决定，写死的编号
   * 只会换来一串必然失败的 40002，而页面看起来像「图里没有就诊记录」。
   *
   * 取患者与医生两个样本：一次中心查询只能看到一个人，
   * PATIENT_OF 是 Visit→Patient 的一对一边，只看一个患者拼不出全局视图。
   * 两个都取不到说明图里还没有这两类节点，直接给空态。 */
  const seeds = [
    { type: String(patient.graphLabel || '').trim(), id: String(patient.sampleId || '').trim() },
    { type: String(entityByKey(cur?.entityTypes, 'doctor')?.graphLabel || '').trim(), id: String(entityByKey(cur?.entityTypes, 'doctor')?.sampleId || '').trim() },
  ].filter((s) => s.type && s.id)

  if (!seeds.length) {
    loadNote.value = '本场景暂无可展示的诊疗数据，请先灌演示数据：图上还没有患者或医生节点。'
    loading.value = false
    return
  }

  try {
    const pages = await Promise.all(seeds.map((s) =>
      graphApi.graph({ centerType: s.type, centerId: s.id, depth: 2, limit: 100, silent: true })
        .catch((err) => ({ __error: err }))
    ))

    // 合并去重：同一个节点会被多个中心重复取到
    const nMap = new Map()
    const eMap = new Map()
    let failure = null
    for (const g of pages) {
      if (g?.__error) {
        failure = failure || g.__error
        continue
      }
      for (const n of g?.nodes || []) nMap.set(String(n.id), n)
      for (const e of g?.edges || []) {
        eMap.set([e.type, e.source, e.target].join('|'), e)
      }
    }
    nodes.value = [...nMap.values()]
    edges.value = [...eMap.values()]
    if (!nodes.value.length && failure) loadNote.value = explainGraphError(failure)
  } catch (err) {
    nodes.value = []
    edges.value = []
    loadNote.value = explainGraphError(err)
  } finally {
    loading.value = false
  }

  if (rootEl.value) enterStagger(rootEl.value, { selector: '.tl-panel, .dept-panel' })
})
</script>

<style scoped>
.tl-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.tl-item {
  display: flex;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
}

.tl-item:last-child {
  border-bottom: none;
}

/* 时间轴的点与竖线：用伪元素画线，避免多一个空 div */
.tl-dot {
  position: relative;
  flex: 0 0 auto;
  width: 8px;
  height: 8px;
  margin-top: 4px;
  border-radius: 50%;
  background: var(--ink-900);
}

.tl-item:not(:last-child) .tl-dot::after {
  content: "";
  position: absolute;
  left: 3px;
  top: 12px;
  width: 1px;
  height: calc(100% + 24px);
  background: var(--line);
}

.tl-body {
  flex: 1 1 auto;
  min-width: 0;
}

.tl-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.tl-title {
  color: var(--ink-900);
  font-size: 13px;
  font-weight: 500;
}

.tl-time {
  color: var(--ink-500);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.tl-tags {
  display: flex;
  gap: 8px;
  margin-top: 4px;
}

.tl-tag {
  color: var(--ink-500);
  font-size: 12px;
}

.tl-empty {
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
