<template>
  <div ref="rootEl" class="conflict-page page">
    <header class="page-head">
      <div>
        <h1>排班冲突检测</h1>
        <p class="head-note">按当前场景的医生与科室子图核对班次负载，标出同科室同时段多人值班与单人同日多班</p>
      </div>
      <MetaRow :as-of="asOf" :note="sceneName" />
    </header>

    <div v-if="loading" class="state-note">正在读取排班子图…</div>
    <div v-else-if="state === 'no-entity'" class="state-note">{{ noEntityNote }}</div>
    <div v-else-if="state === 'no-node'" class="state-note">{{ noNodeNote }}</div>
    <div v-else-if="state === 'error'" class="state-note">{{ errorNote }}</div>
    <template v-else>
      <StatStrip class="stat-line" :items="stats" />
      <p v-if="sourceNote" class="note-line">{{ sourceNote }}</p>

      <Panel title="医生排班负载" class="load-panel">
        <template #meta>
          <span class="panel-note">{{ loadSummary }}</span>
        </template>
        <el-table
          :data="doctorRows"
          size="small"
          :row-class-name="rowClass"
          empty-text="子图里没有医生节点，或医生节点都没有排班属性"
        >
          <el-table-column prop="name" label="医生" min-width="120" />
          <el-table-column prop="dept" label="科室" min-width="120" />
          <el-table-column prop="shiftCount" label="班次数" align="right" width="90" />
          <el-table-column prop="load" label="负载值" align="right" width="100" />
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag v-if="row.conflict" type="warning" effect="plain" size="small">冲突</el-tag>
              <span v-else class="row-ok">正常</span>
            </template>
          </el-table-column>
        </el-table>
      </Panel>

      <Panel title="冲突明细" class="conflict-panel">
        <template #meta>
          <span class="panel-note">{{ conflictSummary }}</span>
        </template>
        <p v-if="!conflicts.length" class="empty-line">{{ conflictEmpty }}</p>
        <ol v-else class="conflict-list">
          <li v-for="c in conflicts" :key="c.id" class="conflict-item">
            <div class="conflict-head">
              <span class="conflict-kind">{{ c.kind }}</span>
              <span class="conflict-time">{{ c.time }}</span>
            </div>
            <p class="conflict-detail">{{ c.detail }}</p>
          </li>
        </ol>
      </Panel>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import StatStrip from '@/components/StatStrip.vue'
import MetaRow from '@/components/MetaRow.vue'
import { graphApi, sceneApi } from '@/api'
import { enterStagger } from '@/motion'

/**
 * 排班冲突检测：全部数据来自当前场景下发的医生与科室实体，再按这两个示例节点取子图。
 *
 * 不在这里写演示常量：冲突检测的价值在于「图上真实有什么」。写死一份医生名单后，
 * 切场景或重灌演示数据，页面照旧报同一批冲突，比空态更容易被当真拿去排班。
 *
 * 节点 id 也不写死：医院场景包的 idPrefix 与序号由配置决定，
 * 硬编码 DR:0001 这类编号只会换来必然失败的 40002，而界面看起来像「图里没有排班」。
 */

const rootEl = ref(null)
const loading = ref(true)
const state = ref('ok')
const errorNote = ref('')
const sceneName = ref('')
const asOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const nodes = ref([])
const doctorLabel = ref('')
const deptLabel = ref('')
const shiftLabel = ref('')

/* 实体 key 与图标签分离：key 是场景配置里的业务键（doctor），
 * graphLabel 才是图库里的节点标签（Doctor）。两者混用会让匹配全落空。 */
function entityByKey(list, key) {
  return (Array.isArray(list) ? list : []).find((e) => String(e?.key || '').toLowerCase() === key) || null
}

/* 节点类型在 label 字段里，不是 type。按 n.type 判断会全部落空。 */
function nodeLabel(n) {
  return String(n?.label || n?.type || '').toUpperCase()
}

const doctorKey = computed(() => String(doctorLabel.value || '').toUpperCase())
const deptKey = computed(() => String(deptLabel.value || '').toUpperCase())

/* 字段名一律走候选表：场景包不同版本、演示生成器与真实数据源给的名字并不一致，
 * 单点取值会在换一份数据后静默变空，而页面看起来只是「没有排班」。 */
const DOCTOR_FIELDS = ['doctorName', 'doctor', 'doctorId', 'name']
const DEPT_FIELDS = ['department', 'deptName', 'dept', 'departmentName']
const SHIFT_FIELDS = ['shiftName', 'shift', 'shiftType', 'dutyName', 'name']
const DATE_FIELDS = ['shiftDate', 'dutyDate', 'workDate', 'date', 'occurredAt']
const SLOT_FIELDS = ['timeSlot', 'period', 'slot', 'shiftPeriod']
const LOAD_FIELDS = ['loadValue', 'workload', 'load']
const HOUR_FIELDS = ['durationHours', 'hours', 'shiftHours']

function pick(obj, fields) {
  if (!obj) return ''
  for (const f of fields) {
    const v = obj[f]
    if (v !== null && v !== undefined && String(v).trim() !== '') return String(v).trim()
  }
  return ''
}

function num(v) {
  if (v === null || v === undefined || v === '') return null
  const n = Number(v)
  return Number.isFinite(n) ? n : null
}

/* 只保留日期部分：同日判定按天，带上时分会让「同一天」永远不成立。 */
function dayOf(v) {
  const s = String(v || '').trim()
  if (!s) return ''
  return s.length >= 10 ? s.slice(0, 10) : s
}

function normalize(r) {
  const day = dayOf(r.day || r.date)
  // 没有独立时段字段时用班次名兜底：同一班次名即视为同一时段，
  // 否则「同科室同时段多人」这条规则在缺时段字段的数据上永远不触发。
  const slot = r.slot || r.shift || ''
  return {
    nodeId: r.nodeId || '',
    doctor: r.doctor || '',
    dept: r.dept || '',
    shift: r.shift || '',
    day,
    slot,
    load: num(r.load),
    hours: num(r.hours)
  }
}

/* 逐条班次记录的两个来源，按可信度排：
 * 一、图里真有排班实体节点时，一个节点就是一条班次；
 * 二、演示数据把明细挂在医生节点的 shifts / duties 数组上（本人排班页也读这两个字段）。
 * 都没有就只剩汇总属性，冲突检测失去依据，页面要如实说明而不是报 0 冲突。 */
const rawRecords = computed(() => {
  const out = []
  const sk = String(shiftLabel.value || '').toUpperCase()
  if (sk) {
    for (const n of nodes.value) {
      if (nodeLabel(n) !== sk) continue
      const p = n.props || {}
      out.push(normalize({
        nodeId: n.id,
        doctor: pick(p, DOCTOR_FIELDS),
        dept: pick(p, DEPT_FIELDS),
        shift: pick(p, SHIFT_FIELDS),
        date: pick(p, DATE_FIELDS),
        slot: pick(p, SLOT_FIELDS),
        load: pick(p, LOAD_FIELDS),
        hours: pick(p, HOUR_FIELDS)
      }))
    }
  }
  if (out.length) return out

  for (const n of nodes.value) {
    if (nodeLabel(n) !== doctorKey.value) continue
    const p = n.props || {}
    const arr = Array.isArray(p.shifts) ? p.shifts : Array.isArray(p.duties) ? p.duties : null
    if (!arr) continue
    for (const item of arr) {
      const o = typeof item === 'string' ? { shiftName: item } : item || {}
      out.push(normalize({
        nodeId: n.id,
        doctor: pick(o, DOCTOR_FIELDS) || pick(p, DOCTOR_FIELDS) || n.id,
        dept: pick(o, DEPT_FIELDS) || pick(p, DEPT_FIELDS),
        shift: pick(o, SHIFT_FIELDS),
        date: pick(o, DATE_FIELDS),
        slot: pick(o, SLOT_FIELDS),
        load: pick(o, LOAD_FIELDS),
        hours: pick(o, HOUR_FIELDS)
      }))
    }
  }
  return out
})

const conflicts = computed(() => {
  const records = rawRecords.value
  const items = []

  // 规则一：同一科室、同一天、同一时段出现两名以上医生
  const byDeptSlot = new Map()
  for (const r of records) {
    if (!r.dept || !r.slot) continue
    const key = [r.dept, r.day, r.slot].join('|')
    if (!byDeptSlot.has(key)) byDeptSlot.set(key, [])
    byDeptSlot.get(key).push(r)
  }
  for (const [key, list] of byDeptSlot) {
    const names = [...new Set(list.map((r) => r.doctor).filter(Boolean))]
    if (names.length < 2) continue
    items.push({
      id: 'dept|' + key,
      kind: '同科室同时段多人',
      time: [list[0].day, list[0].slot].filter(Boolean).join(' '),
      detail: list[0].dept + ' 同一时段有 ' + names.length + ' 名医生在岗：' + names.join('、'),
      doctors: names
    })
  }

  // 规则二：同一医生在同一天被排了不止一个班
  const byDoctorDay = new Map()
  for (const r of records) {
    if (!r.doctor || !r.day) continue
    const key = [r.doctor, r.day].join('|')
    if (!byDoctorDay.has(key)) byDoctorDay.set(key, [])
    byDoctorDay.get(key).push(r)
  }
  for (const [key, list] of byDoctorDay) {
    if (list.length < 2) continue
    const shifts = [...new Set(list.map((r) => r.shift || r.slot).filter(Boolean))]
    items.push({
      id: 'doctor|' + key,
      kind: '单人同日多班',
      time: list[0].day,
      detail: list[0].doctor + ' 当天排了 ' + list.length + ' 个班：' + (shifts.length ? shifts.join('、') : '班次名未记录'),
      doctors: [list[0].doctor]
    })
  }

  return items.sort((a, b) => String(b.time).localeCompare(String(a.time)) || a.kind.localeCompare(b.kind))
})

/* 冲突项里的医生标识可能是业务主键，也可能是显示名，取决于排班记录怎么写的。
 * 两边都收进来，行判定才不会因为「图上是名字、记录里是编号」而漏标。 */
const conflictKeys = computed(() => {
  const s = new Set()
  for (const c of conflicts.value) for (const d of c.doctors || []) s.add(String(d))
  return s
})

function loadOf(records, props) {
  if (records.length) {
    const explicit = records.map((r) => r.load).filter((v) => v !== null)
    if (explicit.length) {
      return { value: explicit.reduce((a, b) => a + b, 0), from: '取排班记录的负载合计' }
    }
    const hours = records.map((r) => r.hours).filter((v) => v !== null)
    if (hours.length) {
      return { value: hours.reduce((a, b) => a + b, 0), from: '取排班记录的时长合计（小时）' }
    }
    return { value: records.length, from: '按班次数计' }
  }
  // 没有明细时退回医生节点的值班时长；这是「本周值班小时数」，不是冲突意义上的负载，
  // 所以口径要在页面上写清楚，不能让它看起来和逐班合计是一回事。
  const dutyHours = num(props.dutyHours)
  if (dutyHours !== null) return { value: dutyHours, from: '取医生节点的值班时长（小时）' }
  return { value: null, from: '' }
}

const doctorRows = computed(() => {
  const records = rawRecords.value
  const rows = []
  for (const n of nodes.value) {
    if (nodeLabel(n) !== doctorKey.value) continue
    const p = n.props || {}
    /* 显示名与匹配标识不是一回事：图上节点外层带可读姓名，props 里往往是工号。
     * 拿工号当姓名显示，读的人要在两列之间来回对编号才能认出是谁。 */
    const name = String(n.name || '').trim() || pick(p, ['name', 'doctorName', 'doctor']) || pick(p, DOCTOR_FIELDS) || n.id
    // 排班记录里的医生字段可能是业务主键也可能是显示名，两种都算命中
    const keys = new Set([n.id, n.name, p.doctorId, p.doctorName, p.name].filter(Boolean).map(String))
    const own = records.filter((r) => r.doctor && keys.has(String(r.doctor)))
    const dept = (own.find((r) => r.dept) || {}).dept || pick(p, DEPT_FIELDS) || '未记录'
    const summaryCount = num(p.shiftCount) ?? num(p.dutyCount) ?? num(p.weeklyShifts)
    const shiftCount = own.length || summaryCount
    const load = loadOf(own, p)
    rows.push({
      key: n.id,
      name,
      dept,
      shiftCount: shiftCount === null ? '—' : String(shiftCount),
      load: load.value === null ? '—' : String(Math.round(load.value * 100) / 100),
      loadFrom: load.from,
      conflict: [...keys].some((k) => conflictKeys.value.has(k))
    })
  }
  return rows.sort((a, b) => Number(b.conflict) - Number(a.conflict) || a.name.localeCompare(b.name))
})

const deptCount = computed(() => {
  const s = new Set()
  for (const n of nodes.value) {
    if (nodeLabel(n) !== deptKey.value) continue
    const p = n.props || {}
    const name = pick(p, DEPT_FIELDS) || p.name || n.id
    if (name) s.add(String(name))
  }
  for (const r of doctorRows.value) if (r.dept && r.dept !== '未记录') s.add(r.dept)
  return s.size
})

const stats = computed(() => {
  const records = rawRecords.value
  return [
    { label: '医生', value: String(doctorRows.value.length) },
    { label: '排班记录', value: records.length ? String(records.length) : '暂无该排班数据' },
    { label: '冲突项', value: String(conflicts.value.length) },
    { label: '涉及科室', value: String(deptCount.value) }
  ]
})

const loadSummary = computed(() => {
  const records = rawRecords.value
  return '医生 ' + doctorRows.value.length + ' 人 · 排班记录 ' + records.length + ' 条'
})

const conflictSummary = computed(() => (conflicts.value.length ? conflicts.value.length + ' 项冲突' : '未发现冲突'))

const conflictEmpty = computed(() => (rawRecords.value.length
  ? '当前子图里没有同一时段同科室多人，也没有单人同日多班。'
  : '子图里没有逐条班次记录，冲突无从判断：需要每班一条排班记录，或医生节点上带班次明细数组。'))

/* 口径说明只讲这一屏的数据从哪来、缺了什么。缺字段时不说清楚，
 * 读的人会把「算不出来」当成「没有冲突」。 */
const sourceNote = computed(() => {
  const records = rawRecords.value
  if (!records.length) {
    return '子图里没有逐条班次记录，负载值取自医生节点的汇总属性，无法判断同一时段是否撞班。'
  }
  const parts = []
  const froms = [...new Set(doctorRows.value.map((r) => r.loadFrom).filter(Boolean))]
  if (froms.length) parts.push('负载值' + froms.join('；') + '。')
  const noDay = records.filter((r) => !r.day).length
  if (noDay) parts.push(noDay + ' 条班次没有日期字段，未参与同日判定。')
  const noSlot = records.filter((r) => !r.slot).length
  if (noSlot) parts.push(noSlot + ' 条班次没有时段字段，未参与同时段判定。')
  return parts.join(' ')
})

function rowClass({ row }) {
  return row?.conflict ? 'row-conflict' : ''
}

const noEntityNote = '当前场景没有声明医生或科室实体，排班冲突无从检测。到「场景与跨场景」切到医院诊疗关系后再看。'
const noNodeNote = '本场景暂无可展示的排班数据，请先灌演示数据：场景声明了医生与科室，但图上取不到这两类节点的子图。'

/* 后端原文（「目标不存在：节点 DR:0001 不存在（40002）」）对用户没有可操作性。
 * 按码翻成「哪里不对、下一步做什么」，业务码只进控制台。 */
function explainGraphError(err) {
  const code = err?.code
  if (code === 40002) {
    return '场景下发的示例医生或科室节点在图里不存在，多半是配置与图数据不同步。先在场景页重新灌一次演示数据；仍然这样就把发生时间告诉管理员。'
  }
  if (code === 60004) return '图库还没有可读数据，排班子图读不出来。先灌一次演示数据再回来看。'
  /* graph-service 的内部错误码是 50000（ErrorCode.INTERNAL_ERROR），
   * 99999 是 realtime-service 的（ErrorCode.INTERNAL）。
   * 只判一个的话另一侧会落到兜底，显示「服务内部错误（50000）」这种原文。 */
  if (code === 50000 || code === 99999) return '服务暂时不可用：后端处理这次请求时异常退出，排班冲突算不出来。稍后重试；一直失败就把发生时间告诉管理员。'
  if (code === 30002 || code === 30003) return '当前账号没有读排班子图的权限，请管理员开通后刷新本页。'
  if (code === -1) return '排班子图没取到：请求没有送达后端。确认网关与 graph-service 已启动后刷新本页。'
  return '排班冲突读取失败，请稍后重试；一直失败就把发生时间告诉管理员。'
}

async function load() {
  loading.value = true
  state.value = 'ok'
  errorNote.value = ''
  try {
    const cur = await sceneApi.current().catch(() => null)
    sceneName.value = cur?.name || cur?.sceneId || ''

    const types = cur?.entityTypes
    const doctor = entityByKey(types, 'doctor')
    const dept = entityByKey(types, 'department')
    if (!doctor || !dept) {
      state.value = 'no-entity'
      return
    }
    doctorLabel.value = String(doctor.graphLabel || '').trim()
    deptLabel.value = String(dept.graphLabel || '').trim()
    shiftLabel.value = String(entityByKey(types, 'shift')?.graphLabel || '').trim()

    /* 一次中心查询只看得到一个人或一个科室，两张表各取一个样本才能拼出子图。
     * 两个样本都取不到时，说明图上还没有这两类节点，直接给空态，不发注定失败的请求。 */
    const seeds = [
      { type: doctorLabel.value, id: String(doctor.sampleId || '').trim() },
      { type: deptLabel.value, id: String(dept.sampleId || '').trim() }
    ].filter((s) => s.type && s.id)
    if (!seeds.length) {
      state.value = 'no-node'
      return
    }

    const pages = await Promise.all(seeds.map((s) =>
      graphApi.graph({ centerType: s.type, centerId: s.id, depth: 2, limit: 100, silent: true })
        .catch((err) => ({ __error: err }))
    ))

    const nMap = new Map()
    let failure = null
    for (const g of pages) {
      if (g && g.__error) {
        failure = failure || g.__error
        continue
      }
      for (const n of g?.nodes || []) nMap.set(String(n.id), n)
    }

    /* 子图按一个中心点取两跳，连通性不保证覆盖全部医生。
     * 实测：标注数据里 6 名医生只有 1 名与示例科室相连，页面就报「医生 1 人 · 排班记录 3 条」，
     * 而图里是 6 人 20 条。这里用 /graph/nodes 按类型补齐全量医生节点。
     * 补齐只加节点、不造边：排班明细挂在医生节点属性上，不需要边。 */
    try {
      const page = await graphApi.nodes({ nodeType: doctorLabel.value, page: 1, size: 500 })
      for (const item of page?.items || []) {
        const gid = String(item.globalId ?? item.id ?? '')
        if (!gid) continue
        if (!nMap.has(gid)) {
          nMap.set(gid, { id: gid, label: item.nodeType || doctorLabel.value, props: item.props || {} })
        }
      }
    } catch {
      /* 补齐失败不阻断：退回子图结果，冲突条数会偏少但页面仍能用。 */
    }
    nodes.value = [...nMap.values()]

    const hasDoctor = nodes.value.some((n) => nodeLabel(n) === doctorKey.value)
    const hasDept = nodes.value.some((n) => nodeLabel(n) === deptKey.value)
    if (!nodes.value.length) {
      // 全部请求失败与「查到了但图是空的」要分开：前者该查服务，后者该灌数据
      if (failure) {
        state.value = 'error'
        errorNote.value = explainGraphError(failure)
      } else {
        state.value = 'no-node'
      }
      return
    }
    if (!hasDoctor && !hasDept) {
      state.value = 'no-node'
      return
    }
  } catch (err) {
    nodes.value = []
    state.value = 'error'
    errorNote.value = explainGraphError(err)
  } finally {
    loading.value = false
    // 每屏最多三处入场：统计条、负载表、冲突明细
    if (rootEl.value) enterStagger(rootEl.value, { selector: '.stat-line, .load-panel, .conflict-panel' })
  }
}

onMounted(load)
</script>

<style scoped>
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

.note-line {
  margin: 0 0 16px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}

.panel-note {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}

.conflict-panel {
  margin-top: 16px;
}

.row-ok {
  font-size: 12px;
  color: var(--ink-500);
}

/* 冲突行整行标出：只靠状态列的标签，横向扫表时容易漏掉是哪一行。 */
:deep(.row-conflict) td {
  background: var(--ink-100);
}

.conflict-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.conflict-item {
  padding: 12px 0;
  border-bottom: 1px solid var(--ink-100);
}

.conflict-item:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.conflict-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.conflict-kind {
  font-size: 13px;
  line-height: 20px;
  font-weight: 500;
  color: var(--warn);
}

.conflict-time {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  font-variant-numeric: tabular-nums;
}

.conflict-detail {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-700);
}

.empty-line {
  margin: 0;
  padding: 8px 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-500);
}
</style>
