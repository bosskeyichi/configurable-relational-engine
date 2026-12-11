<template>
  <div ref="rootEl" class="students page">
    <header class="page-head">
      <div>
        <h1>学生管理</h1>
        <p class="head-note">点任意一行打开该学生的画像与报告</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="'可见范围：' + scopeLabel" />
    </header>

    <!-- 工具行：贴底色、不套卡片；主操作右对齐 -->
    <div class="tool-row">
      <div class="filters">
        <el-input v-model="query.keyword" placeholder="姓名或学号" clearable class="w-160" @keyup.enter="reload" />
        <el-select v-model="query.deptName" placeholder="全部学院" clearable class="w-150">
          <el-option v-for="d in DEPTS" :key="d" :label="d" :value="d" />
        </el-select>
        <el-select v-model="query.activityLevel" placeholder="全部活跃度" clearable class="w-130">
          <el-option label="高活跃" value="HIGH" />
          <el-option label="中活跃" value="MEDIUM" />
          <el-option label="低活跃" value="LOW" />
        </el-select>
        <span class="label">潜力分</span>
        <el-input-number v-model="query.minPotential" :min="0" :max="100" :controls="false" class="w-72" placeholder="下限" />
        <span class="range-sep">至</span>
        <el-input-number v-model="query.maxPotential" :min="0" :max="100" :controls="false" class="w-72" placeholder="上限" />
        <el-button type="primary" @click="reload">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>
    </div>

    <Panel title="学生" flush>
      <template #meta>
        <span class="panel-note">共 {{ total }} 人</span>
        <!-- 导出覆盖当前筛选条件，不是当前页。params 与 load() 用的 query 同源，
             两边各拼一份会让「导出的」和「看到的」对不上。 -->
        <ExportButton
          v-if="user.hasPerm('analytics:export')"
          report-type="STUDENT_PORTRAIT"
          format="XLSX"
          :params="exportParams"
        />
      </template>

      <div v-if="loading" class="table-skeleton">
        <div v-for="n in 5" :key="n" class="skeleton-row">
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-24"></span>
          <span class="skeleton-line w-32"></span>
        </div>
      </div>
      <div v-else-if="loadError" class="note-line danger table-note">
        {{ loadError }}
        <button class="note-action" type="button" @click="load">重试</button>
      </div>
      <div v-else-if="!rows.length" class="state-block table-note">
        <p class="state-title">没有符合条件的学生</p>
        <p class="state-desc">换一个学院或活跃度筛选，或者把潜力分区间放宽一些。</p>
      </div>
      <template v-else>
        <!-- 排序只在当前页内生效：后端 StudentQueryService 固定 orderByAsc(studentId)，
             不接受排序参数，total 也是后端分页给的。所以这里不能假装能全量排——
             表下方有说明文案，翻页会重置排序。 -->
        <el-table :data="rows" class="row-click" :default-sort="{ prop: 'studentId', order: 'ascending' }" @row-click="openPortrait">
          <el-table-column prop="studentId" label="学号" width="120" sortable>
            <template #default="{ row }"><span class="mono">{{ row.studentId }}</span></template>
          </el-table-column>
          <el-table-column prop="name" label="姓名" width="100" sortable />
          <el-table-column prop="deptName" label="学院" min-width="130" sortable show-overflow-tooltip />
          <el-table-column prop="className" label="班级" width="120" />
          <el-table-column label="活跃度" width="110" prop="activityLevel" sortable>
            <template #default="{ row }">
              <StatusDot :tone="activityTone(row.activityLevel)" :text="ACTIVITY_LABEL[row.activityLevel] || '-'" />
            </template>
          </el-table-column>
          <el-table-column label="潜力分" width="100" sortable prop="potentialScore">
            <template #default="{ row }"><span class="tnum">{{ row.potentialScore }}</span></template>
          </el-table-column>
          <el-table-column label="不及格" width="90" prop="failCourseCount" sortable>
            <template #default="{ row }">
              <span :class="row.failCourseCount > 0 ? 'bad' : 'ok'" class="tnum">{{ row.failCourseCount }}</span>
            </template>
          </el-table-column>
          <el-table-column label="" width="90">
            <template #default="{ row }">
              <button class="link-btn" type="button" @click.stop="openPortrait(row)">画像</button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="query.page"
          v-model:page-size="query.size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          class="pager"
          @size-change="reload"
          @current-change="load"
        />
        <p class="sort-note">
          排序只作用于本页 {{ rows.length }} 条。数据由服务端按学号升序分页返回，接口没有排序参数，
          跨页排序需要后端支持。
        </p>
      </template>
    </Panel>

    <el-drawer v-model="detailVisible" :title="current?.name || '学生档案'" size="380px">
      <!-- 抽屉三态：加载 / 失败 / 正常。没有画像也是一种正常结果，单独说清楚 -->
      <div v-if="detailLoading" class="drawer-state">
        <span class="skeleton-line w-40"></span>
        <span class="skeleton-line w-32"></span>
        <span class="skeleton-line w-24"></span>
      </div>
      <div v-else-if="detailError" class="state-block">
        <p class="state-title">档案没能加载出来</p>
        <p class="state-desc">{{ detailError }}</p>
        <div class="state-actions">
          <el-button @click="openPortrait(current)">重新加载</el-button>
        </div>
      </div>
      <div v-else-if="!portrait" class="state-block">
        <p class="state-title">这位学生的画像还在生成</p>
        <p class="state-desc">画像由每日批处理产出，当天数据次日可见。等这一轮跑完再打开即可。</p>
      </div>
      <template v-else>
        <div class="drawer-head">
          <h3 class="dh-name">{{ portrait.studentId }}</h3>
          <StatusDot :tone="activityTone(portrait.activityLevel)" :text="ACTIVITY_LABEL[portrait.activityLevel] || '-'" />
        </div>

        <div class="drawer-group">
          <div class="group-title">基本</div>
          <dl class="kv">
            <dt>学院</dt><dd>{{ portrait.deptName || '-' }}</dd>
            <dt>班级</dt><dd>{{ portrait.className || '-' }}</dd>
            <dt>社群</dt><dd>{{ portrait.communityLabel || '未归类' }}</dd>
            <dt>潜力分</dt><dd class="tnum">{{ portrait.potentialScore }}</dd>
            <dt>GPA</dt><dd class="tnum">{{ portrait.metrics?.gpa ?? '-' }}</dd>
            <dt>数据截至</dt><dd>{{ portrait.dataAsOf || '-' }}</dd>
          </dl>
        </div>

        <div class="drawer-group">
          <div class="group-title">画像报告</div>
          <el-button :loading="reportLoading" @click="genReport">生成报告</el-button>
          <div v-if="reportError" class="note-line danger report-error">
            {{ reportError }}
            <button class="note-action" type="button" @click="genReport">重试</button>
          </div>
          <div v-if="report" class="report">
            <p class="report-text">{{ report.summary }}</p>
            <div class="report-h">亮点</div>
            <ul><li v-for="(h, i) in report.highlights" :key="i">{{ h }}</li></ul>
            <div class="report-h">建议</div>
            <ul><li v-for="(s, i) in report.suggestions" :key="i">{{ s }}</li></ul>
            <div class="disclaimer">{{ report.disclaimer }}</div>
          </div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import MetaRow from '@/components/MetaRow.vue'
import StatusDot from '@/components/StatusDot.vue'
import Panel from '@/components/Panel.vue'
import ExportButton from '@/components/ExportButton.vue'
import { userApi, aiApi } from '@/api'
import { useUserStore } from '@/stores/user'
import { ACTIVITY_LABEL, CODE } from '@/utils/constants'
import { enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 学生管理：操作型页面，工具行 + 表格 + 抽屉档案。
 *
 * 四态（规范 §4.5–4.7）：表格三态在表内，抽屉三态在抽屉内；
 * 「画像还没生成」是正常结果而不是错误，文案必须与「加载失败」分开写。
 * 动效：首屏一处 enterStagger；抽屉内容不做编排——el-drawer 自带位移，
 * 再叠一条链就变成两条同时跑的动画（§5.3 单一编排者）。
 */
const user = useUserStore()
const DEPTS = ['计算机学院', '数学学院', '外国语学院', '经济管理学院', '机械工程学院', '艺术设计学院', '物理学院', '材料学院']

const rootEl = ref(null)
// 首屏编排只播一次：查询、重置、翻页都走 load()，不能每次都重放（§5.1）
const enterGate = createOnceGate()
const query = reactive({
  page: 1,
  size: 20,
  keyword: '',
  deptName: '',
  activityLevel: '',
  minPotential: undefined,
  maxPotential: undefined
})
const rows = ref([])
const total = ref(0)
const loading = ref(true)
const loadError = ref('')
const dataAsOf = ref('')
const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const current = ref(null)
const portrait = ref(null)
const report = ref(null)
const reportError = ref('')
const reportLoading = ref(false)

const ACTIVITY_TONE = { VERY_HIGH: 'ok', HIGH: 'ok', MEDIUM: 'warn', LOW: 'danger' }
const activityTone = (lv) => ACTIVITY_TONE[lv] || 'neutral'

const scopeLabel = computed(() => {
  const m = { ALL: '全校', COLLEGE: '所授课程学生', CLASS: '所带班级', SELF: '仅本人' }
  return m[user.scope?.split(':')[0]] || '按账号权限'
})

/** 导出参数取当前筛选，不含 page/size：导出是全量，不是当前页。 */
const exportParams = computed(() => ({
  deptName: query.deptName || undefined,
  activityLevel: query.activityLevel || undefined,
  keyword: query.keyword || undefined,
  minPotential: query.minPotential,
  maxPotential: query.maxPotential
}))

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const page = await userApi.students({ ...query })
    rows.value = page.records || []
    total.value = page.total || 0
    dataAsOf.value = rows.value[0]?.dataAsOf || dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00'
  } catch (err) {
    if (err?.code) console.warn('[students] 加载失败 code=' + err.code)
    loadError.value = err?.userMessage || '学生列表没能加载出来，请稍后重试。'
  } finally {
    loading.value = false
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.page-head, .tool-row, .panel' })
      })
    }
  }
}
function reload() {
  query.page = 1
  load()
}
function reset() {
  Object.assign(query, {
    page: 1,
    size: 20,
    keyword: '',
    deptName: '',
    activityLevel: '',
    minPotential: undefined,
    maxPotential: undefined
  })
  load()
}

async function openPortrait(row) {
  if (!row) return
  current.value = row
  detailVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  report.value = null
  reportError.value = ''
  portrait.value = null
  try {
    portrait.value = await userApi.portrait(row.studentId)
  } catch (err) {
    // 60004 是「画像还在生成」，属于正常等待，交给空态文案说明；
    // 其余才是真的失败，就地给重试
    if (err?.code === CODE.PORTRAIT_NOT_READY) {
      portrait.value = null
    } else {
      if (err?.code) console.warn('[students] 画像加载失败 code=' + err.code)
      detailError.value = err?.userMessage || '请稍后重试，或者关掉抽屉重新打开。'
    }
  } finally {
    detailLoading.value = false
  }
}

async function genReport() {
  if (!current.value) return
  reportLoading.value = true
  reportError.value = ''
  try {
    report.value = await aiApi.portraitReport(current.value.studentId)
  } catch (err) {
    if (err?.code) console.warn('[students] 报告生成失败 code=' + err.code)
    reportError.value =
      err?.code === CODE.AI_TIMEOUT
        ? '这次推理超过 30 秒仍未完成，请稍后再试。'
        : err?.userMessage || '报告没能生成，请稍后再试。'
  } finally {
    reportLoading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
/* 排序范围说明：后端分页下前端排序只影响当前页，
   不写这句用户会以为全量排过序。 */
.sort-note {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.w-160 {
  width: 160px;
}
.w-150 {
  width: 150px;
}
.w-130 {
  width: 130px;
}
.w-72 {
  width: 72px;
}
.range-sep {
  font-size: 12px;
  /* 「至」是区间语义的一部分，属可读文字（§2.2） */
  color: var(--ink-500);
}
.label {
  font-size: 12px;
  color: var(--ink-500);
}
.panel-note {
  /* micro：人数角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.table-skeleton {
  padding: 0 16px;
}
.table-note {
  margin: 0 16px 12px;
}
.w-40 {
  width: 240px;
}
.w-32 {
  width: 200px;
}
.w-24 {
  width: 140px;
}
.w-16 {
  width: 96px;
}
.drawer-state {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 8px 0;
}
.row-click :deep(.el-table__row) {
  cursor: pointer;
}
.pager {
  justify-content: flex-end;
  padding: 12px 16px 0;
}
.link-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
  transition: color var(--dur-1) var(--ease-out);
}
.link-btn:hover {
  color: var(--accent-hover);
}
.bad {
  color: var(--danger);
}
.ok {
  color: var(--ink-500);
}

/* 抽屉：分组用 hairline + caption 小节头，不用文字横线 */
.drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: var(--line-1);
}
.dh-name {
  margin: 0;
  font-family: var(--font-mono);
  font-size: 15px;
  font-weight: 600;
}
.drawer-group {
  padding-top: 16px;
}
.group-title {
  /* micro：分组角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  margin-bottom: 8px;
}
.kv {
  display: grid;
  grid-template-columns: 72px 1fr;
  gap: 4px 12px;
  margin: 0;
  font-size: 13px;
  line-height: 20px;
}
.kv dt {
  color: var(--ink-500);
}
.kv dd {
  margin: 0;
  color: var(--ink-900);
}
.report {
  margin-top: 12px;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-700);
}
.report-text {
  margin: 0 0 8px;
}
.report-h {
  font-weight: 600;
  color: var(--ink-700);
  margin-top: 8px;
}
.report ul {
  margin: 4px 0 0;
  padding-left: 16px;
}
.report-error {
  margin-top: 8px;
}
.disclaimer {
  margin-top: 8px;
  border-left: 2px solid var(--warn);
  background: var(--accent-tint);
  padding: 8px 12px;
  font-size: 12px;
  line-height: 18px;
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
}
</style>
