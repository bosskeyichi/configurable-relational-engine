<template>
  <div ref="rootEl" class="data-page page">
    <header class="page-head">
      <div>
        <h1>湖仓数据</h1>
        <p class="head-note">源表行数、提交延迟与批处理作业的运行情况</p>
      </div>
      <MetaRow :as-of="overview.dataAsOf" :tone="lagTone" :status-text="lagText" note="延迟超过 60 秒说明同步链路落后" />
    </header>

    <StatStrip class="stat-line" :items="kpis" />

    <!-- 图表区：两图各自带加载 / 空 / 错误三态，任一失败不影响另一块 -->
    <div class="chart-grid">
      <ChartCard
        title="湖仓表提交延迟"
        :as-of="overview.dataAsOf"
        freshness="REALTIME"
        as-of-hint="延迟 = 当前时间 − 最近一次提交时间"
      >
        <EChartsBase
          :option="lagOption"
          height="260px"
          :loading="loading"
          :empty="!hudiTables.length"
          empty-text="还没有表的提交记录"
          empty-hint="批处理跑过一轮之后，这里会出现每张表的同步延迟。"
          :error="chartError"
          @retry="load"
        />
      </ChartCard>
      <ChartCard title="源表行数分布" :as-of="overview.dataAsOf" freshness="REALTIME">
        <EChartsBase
          :option="rowOption"
          height="260px"
          :loading="loading"
          :empty="!rowEntries.length"
          empty-text="源表还没有数据"
          empty-hint="入湖的第一批数据到达后，这里会出现各源表的行数占比。"
          :error="chartError"
          @retry="load"
        />
      </ChartCard>
    </div>

    <!-- 批处理作业：表格加载走骨架行，不盖整表蒙层（§4.3） -->
    <Panel title="批处理作业" flush>
      <template #meta>
        <span class="table-note-inline">导出按业务日期 {{ bizDate }} 汇总</span>
        <ExportButton v-if="user.hasPerm('analytics:export')" report-type="DEPT_STATS" format="XLSX" :params="exportParams" />
        <el-button :loading="triggering" @click="triggerBatch">手动触发画像批处理</el-button>
      </template>

      <div v-if="loading" class="table-skeleton">
        <div v-for="n in 5" :key="n" class="skeleton-row">
          <span class="skeleton-line w-24"></span>
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-32"></span>
        </div>
      </div>
      <div v-else-if="loadError" class="note-line danger">
        {{ loadError }}
        <button class="note-action" type="button" @click="load">重试</button>
      </div>
      <div v-else-if="!jobs.length" class="state-block">
        <p class="state-title">还没有跑过批处理作业</p>
        <p class="state-desc">手动触发一次，或者等每日定时任务；作业跑完会出现在这张表里。</p>
      </div>
      <el-table v-else :data="jobs">
        <el-table-column prop="jobId" label="作业 ID" min-width="180" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.jobId }}</span></template>
        </el-table-column>
        <el-table-column prop="jobName" label="名称" width="160" />
        <el-table-column prop="jobType" label="类型" width="90">
          <template #default="{ row }"><span class="mono">{{ row.jobType }}</span></template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <StatusDot :tone="jobTone(row.status)" :text="JOB_TEXT[row.status] || row.status" />
          </template>
        </el-table-column>
        <el-table-column prop="startAt" label="开始" width="170">
          <template #default="{ row }"><span class="tnum">{{ row.startAt }}</span></template>
        </el-table-column>
        <el-table-column label="输入行" width="110" align="right">
          <template #default="{ row }"><span class="tnum">{{ num(row.inputRows) }}</span></template>
        </el-table-column>
        <el-table-column label="输出行" width="110" align="right">
          <template #default="{ row }"><span class="tnum">{{ num(row.outputRows) }}</span></template>
        </el-table-column>
      </el-table>
    </Panel>

    <!-- 数据质量检查 -->
    <Panel title="数据质量检查" flush>
      <template #meta>
        <span class="q-note">通过 {{ quality.passCount }} / 失败 {{ quality.failCount }} / 业务日期 {{ quality.bizDate || '-' }}</span>
        <el-date-picker v-model="bizDate" type="date" value-format="YYYY-MM-DD" class="w-140" @change="loadQuality" />
      </template>

      <div v-if="qualityLoading" class="table-skeleton">
        <div v-for="n in 3" :key="n" class="skeleton-row">
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-40"></span>
        </div>
      </div>
      <div v-else-if="qualityError" class="note-line danger">
        {{ qualityError }}
        <button class="note-action" type="button" @click="loadQuality">重试</button>
      </div>
      <div v-else-if="!quality.checks?.length" class="state-block">
        <p class="state-title">这一天没有质量检查记录</p>
        <p class="state-desc">换一个业务日期，或者等这一天的批处理跑完再看。</p>
      </div>
      <el-table v-else :data="quality.checks">
        <el-table-column prop="code" label="编号" width="90">
          <template #default="{ row }"><span class="mono">{{ row.code }}</span></template>
        </el-table-column>
        <el-table-column prop="name" label="检查项" min-width="240" />
        <el-table-column label="结果" width="100">
          <template #default="{ row }">
            <StatusDot :tone="row.passed ? 'ok' : 'danger'" :text="row.passed ? '通过' : '失败'" />
          </template>
        </el-table-column>
        <el-table-column prop="actual" label="实际值" min-width="160">
          <template #default="{ row }"><span class="mono">{{ row.actual }}</span></template>
        </el-table-column>
      </el-table>
    </Panel>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import ChartCard from '@/components/ChartCard.vue'
import EChartsBase from '@/components/EChartsBase.vue'
import StatStrip from '@/components/StatStrip.vue'
import StatusDot from '@/components/StatusDot.vue'
import MetaRow from '@/components/MetaRow.vue'
import Panel from '@/components/Panel.vue'
import ExportButton from '@/components/ExportButton.vue'
import { useUserStore } from '@/stores/user'
import { dataApi } from '@/api'
import { labelOf } from '@/utils/labels'
import { CHART_COLOR } from '@/utils/constants'
import { num } from '@/utils/format'
import { countUp, enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 湖仓数据页：操作型，两图 + 两张表。
 *
 * 四态（规范 §4.5–4.7）：图表走 EChartsBase 自带的三态；表格用骨架行而不是整表 v-loading 蒙层——
 * 蒙层会把表头一起盖住，用户分不清是没数据还是在加载。
 * 动效：首屏只编排一处（指标行 + 两张图），KPI 数字走 countUp 一次。
 */
const JOB_TEXT = { RUNNING: '运行中', SUCCESS: '成功', FAILED: '失败' }
const jobTone = (s) => ({ RUNNING: 'warn', SUCCESS: 'ok', FAILED: 'danger' }[s] || 'neutral')

const rootEl = ref(null)
// 首屏编排与数字滚动都只播一次：重试、切业务日期都会走 load()（§5.1）
const enterGate = createOnceGate()
const loading = ref(true)
const loadError = ref('')
const chartError = ref('')
const qualityLoading = ref(false)
const qualityError = ref('')
const overview = ref({ odsRowCounts: {}, hudiTables: [], dataAsOf: '' })
const jobs = ref([])
const quality = ref({ passCount: 0, failCount: 0, checks: [], bizDate: '' })
const bizDate = ref(dayjs().subtract(1, 'day').format('YYYY-MM-DD'))
const user = useUserStore()
/** 导出参数跟业务日期绑定：页面上看到的是哪一天，导出的就是哪一天。 */
const exportParams = computed(() => ({ bizDate: bizDate.value, from: bizDate.value, to: bizDate.value }))
const triggering = ref(false)

const hudiTables = computed(() => overview.value.hudiTables || [])
/* 图例显示中文名。后端返回的键是表名（ods_consume 等），
 * 那是存储实现细节；直接当图例用，用户看到的是一串下划线英文。 */
const rowEntries = computed(() =>
  Object.entries(overview.value.odsRowCounts || {}).map(([k, v]) => [labelOf(k), v])
)

const kpis = computed(() => [
  { label: '学生总数', value: num(overview.value.studentTotal) },
  { label: '课程总数', value: num(overview.value.courseTotal) },
  { label: '教师总数', value: num(overview.value.teacherTotal) },
  { label: '社团总数', value: num(overview.value.clubTotal) }
])

// 同步链路状态：只看最慢的那张表，平均延迟会掩盖单表卡死
const maxLag = computed(() => Math.max(0, ...hudiTables.value.map((t) => Number(t.lagSeconds) || 0)))
const lagTone = computed(() => (maxLag.value > 60 ? 'warn' : 'ok'))
const lagText = computed(() => (maxLag.value > 60 ? '同步链路落后' : '同步正常'))

/* 同步时限：超过这个秒数算「同步链落后」。与后端 staleThresholdSeconds 同口径。 */
const SYNC_LIMIT_SECONDS = 60

const lagOption = computed(() => {
  const tables = hudiTables.value
  const values = tables.map((t) => t.lagSeconds || 0)
  const maxVal = Math.max(...values, SYNC_LIMIT_SECONDS)
  /* y 轴上限按数据自适应，不写死 90。
   * 早先写死 max: 90，而实际延迟可能到几十万秒（表很久没同步），
   * 柱子直接顶到天花板、柱顶标签 "1043929s" 溢出画布——
   * 用户看到的是「数字叠在一起」，其实根因是坐标轴上限与实际量级不匹配。 */
  const yMax = Math.ceil(maxVal * 1.25)
  return {
    grid: { left: 56, right: 32, top: 40, bottom: 40 },
    tooltip: {
      trigger: 'axis',
      // 数值大时用千分位，否则 1043929 这种数字在提示框里也难读
      valueFormatter: (v) => Number(v).toLocaleString('zh-CN') + ' 秒'
    },
    xAxis: {
      type: 'category',
      // X 轴用中文表名：ods_consume 这类表名是存储实现细节，不该当业务标签给用户看
      data: tables.map((t) => labelOf(t.table)),
      axisLabel: { fontSize: 12, color: CHART_COLOR.axis, hideOverlap: true },
      axisLine: { lineStyle: { color: CHART_COLOR.grid } }
    },
    yAxis: {
      type: 'value',
      name: '秒',
      max: yMax,
      nameTextStyle: { color: CHART_COLOR.axis, fontSize: 12 },
      axisLabel: {
        color: CHART_COLOR.axis,
        fontSize: 12,
        // 万级数值缩写成 10.4万，否则 y 轴刻度会被长数字撑宽
        formatter: (v) => (v >= 10000 ? (v / 10000).toFixed(1) + '万' : String(v))
      },
      splitLine: { lineStyle: { color: CHART_COLOR.grid } }
    },
    series: [
      {
        type: 'bar',
        data: values,
        barMaxWidth: 28,
        itemStyle: {
          borderRadius: [2, 2, 0, 0],
          color: (p) => (p.value <= SYNC_LIMIT_SECONDS ? CHART_COLOR.contrast : CHART_COLOR.danger)
        },
        label: {
          show: true,
          position: 'top',
          fontSize: 12,
          color: CHART_COLOR.axis,
          // 同样缩写，避免柱顶标签溢出画布
          formatter: (p) => (p.value >= 10000 ? (p.value / 10000).toFixed(1) + '万s' : p.value + 's')
        },
        markLine: {
          symbol: 'none',
          data: [{ yAxis: SYNC_LIMIT_SECONDS, name: '同步时限' }],
          lineStyle: { color: CHART_COLOR.danger, type: 'dashed', width: 1 },
          // 标签靠左，不压住右侧最后一根柱子的数值
          label: {
            formatter: '同步时限 ' + SYNC_LIMIT_SECONDS + 's',
            position: 'insideStartTop',
            fontSize: 12,
            color: CHART_COLOR.danger
          }
        }
      }
    ]
  }
})

const rowOption = computed(() => {
  const data = rowEntries.value.map(([k, v]) => ({ name: k, value: v }))
  return {
    tooltip: { trigger: 'item', formatter: '{b}<br/>{c} 行（{d}%）' },
    color: [CHART_COLOR.primary, CHART_COLOR.contrast, CHART_COLOR.warn, CHART_COLOR.axis, CHART_COLOR.neutral],
    legend: { bottom: 0, textStyle: { fontSize: 12, color: CHART_COLOR.axis }, itemWidth: 8, itemHeight: 8 },
    series: [
      {
        type: 'pie',
        radius: ['42%', '66%'],
        center: ['50%', '44%'],
        data,
        label: { fontSize: 12, color: CHART_COLOR.axis },
        itemStyle: { borderColor: CHART_COLOR.surface, borderWidth: 1 }
      }
    ]
  }
})

async function load() {
  loading.value = true
  loadError.value = ''
  chartError.value = ''
  try {
    overview.value = await dataApi.overview()
    const page = await dataApi.jobs({ page: 1, size: 10 })
    jobs.value = page.records || []
    await loadQuality()
  } catch (err) {
    if (err?.code) console.warn('[data] 加载失败 code=' + err.code)
    // 整页失败就地显示并给重试入口，不弹 toast（§4.7）
    loadError.value = err?.userMessage || '数据没能加载出来，请稍后重试。'
    chartError.value = loadError.value
  } finally {
    loading.value = false
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.stat-line, .chart-grid' })
        const first = rootEl.value?.querySelector('.stat-value')
        /* kpis 在首屏可能还没数据（接口未返回或失败），此时 [0] 是 undefined，
         * 取 .value 会抛 TypeError。有数据才跑数字滚动。 */
        const k0 = kpis.value?.[0]
        if (first && k0) countUp(first, Number(String(k0.value).replace(/[^\d.]/g, '')) || 0, { duration: 480 })
      })
    }
  }
}

async function loadQuality() {
  qualityLoading.value = true
  qualityError.value = ''
  try {
    quality.value = await dataApi.quality(bizDate.value)
  } catch (err) {
    if (err?.code) console.warn('[data] 质量报告失败 code=' + err.code)
    // 质量报告失败不牵连主面板，但要说明这一块为什么空着
    qualityError.value = '质量检查没能加载出来，主面板数据不受影响。'
  } finally {
    qualityLoading.value = false
  }
}

async function triggerBatch() {
  triggering.value = true
  try {
    // 作业名是后端 campus.lake.trigger.commands 的键，不是前端自拟的标识：
    // 传 'portrait-batch' 会查不到配置，后端直接回「未知作业」，一次都触发不了。
    await dataApi.triggerJob('PortraitBatchJob', dayjs().subtract(1, 'day').format('YYYY-MM-DD'))
    ElMessage.success('已提交，进度见作业列表')
    setTimeout(load, 1500)
  } catch (err) {
    if (err?.code === 40005) {
      ElMessage.warning('同名作业正在运行，请等它结束后再触发')
    } else if (err?.code === 40001 || err?.code === 10001) {
      // 作业名对不上时后端回「未知作业」。data-service 用的是公共 ErrorCode，
      // 参数类错误是 10001；而 40001 在别的服务里也当过通用业务码，
      // 两个都认，免得换一处配置就退回「触发失败」的兜底文案，管理员看不出是作业名的问题。
      ElMessage.error('后端没有这个作业：作业名要与 lake.trigger.commands 的键一致（画像作业是 PortraitBatchJob）')
    } else {
      ElMessage.error(err?.userMessage || '触发失败')
    }
  } finally {
    triggering.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.stat-line {
  padding: 16px 0 24px;
  border-bottom: var(--line-1);
  margin-bottom: 16px;
}
.chart-grid {
  display: grid;
  grid-template-columns: 14fr 10fr;
  gap: 16px;
  margin-bottom: 16px;
}
/* 表格骨架：行高与真实行一致，加载完成时不发生跳变 */
.table-skeleton {
  padding: 0 16px 16px;
}
.w-40 {
  width: 240px;
}
.w-32 {
  width: 200px;
}
.w-24 {
  width: 160px;
}
.w-16 {
  width: 96px;
}
.q-note {
  /* micro：质量检查计数角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.w-140 {
  width: 140px;
}
@media (max-width: 1199px) {
  .chart-grid {
    grid-template-columns: 1fr;
  }
}
</style>
