<template>
  <div ref="rootEl" class="audit-page page">
    <header class="page-head">
      <div>
        <h1>写入审计</h1>
        <p class="head-note">事件写入结果与幂等命中情况，只读视图</p>
      </div>
      <MetaRow :as-of="dataAsOf" note="只读视图，不提供写入与清理入口" />
    </header>

    <div class="tool-row">
      <div class="filters">
        <el-date-picker
          v-model="timeRange"
          type="datetimerange"
          value-format="YYYY-MM-DD HH:mm:ss"
          start-placeholder="开始（含）"
          end-placeholder="结束（不含）"
          :shortcuts="shortcuts"
          class="w-340"
          @change="reload"
        />
        <el-select v-model="sceneId" clearable placeholder="全部场景" class="w-150" @change="reload">
          <el-option v-for="s in sceneOptions" :key="s" :label="s" :value="s" />
        </el-select>
        <el-select v-model="eventType" clearable placeholder="全部类型" class="w-160" @change="reload">
          <el-option v-for="t in eventTypeOptions" :key="t" :label="t" :value="t" />
        </el-select>
        <el-select v-model="category" clearable placeholder="全部结果" class="w-130" @change="reload">
          <el-option v-for="c in categoryOptions" :key="c.key" :label="c.label" :value="c.key" />
        </el-select>
        <el-button :loading="loading" @click="reload">刷新</el-button>
      </div>
    </div>

    <!-- KPI 行：可点击过滤，激活态用强调浅底 + 强调文字 -->
    <div class="kpi-row">
      <button
        v-for="c in summary.counts"
        :key="c.key"
        type="button"
        class="kpi-item"
        :class="{ active: category === c.key }"
        @click="toggleCategory(c.key)"
      >
        <span class="kpi-v tnum" :class="'tone-' + toneOf(c)">{{ c.count }}</span>
        <span class="kpi-k">{{ c.label }}</span>
      </button>
      <div class="kpi-item static">
        <span class="kpi-v tnum">{{ summary.appliedRate === null ? '-' : Math.round(summary.appliedRate * 100) + '%' }}</span>
        <span class="kpi-k">写入成功率</span>
      </div>
    </div>

    <p class="rate-note">
      成功率分母不含未定态：把不确定的记录算进分母，一次口径漂移就会让成功率整体下掉，读起来像写入变差，实际只是分类没覆盖到。
    </p>

    <Panel title="事件写入明细" flush>
      <template #meta>
        <span class="panel-note">共 {{ paged.total }} 条{{ truncated ? '（已截断，放宽时间范围看更早的记录）' : '' }}</span>
        <ExportButton v-if="hasExportPerm" report-type="WARNING_LIST" format="XLSX" :params="exportParams" />
      </template>

      <div v-if="loading" class="table-skeleton">
        <div v-for="n in 5" :key="n" class="skeleton-row">
          <span class="skeleton-line w-24"></span>
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-32"></span>
        </div>
      </div>
      <div v-else-if="loadError" class="note-line danger table-note">
        {{ loadError }}
        <button class="note-action" type="button" @click="reload">重试</button>
      </div>
      <div v-else-if="!filtered.length" class="state-block table-note">
        <p class="state-title">这段时间没有匹配的写入记录</p>
        <p class="state-desc">把时间范围放宽，或者清掉场景与类型筛选再看一次。</p>
      </div>
      <template v-else>
        <!-- 排序作用在全量过滤结果上，再切页：后端分页页面的「只排当前页」会让人
             以为排序没生效，这里不存在那个问题。 -->
        <el-table :data="paged.items">
          <el-table-column prop="occurredAt" label="发生时间" width="180" sortable>
            <template #default="{ row }"><span class="tnum">{{ row.occurredAt }}</span></template>
          </el-table-column>
          <el-table-column prop="sceneId" label="场景" width="150" sortable>
            <template #default="{ row }"><span class="mono">{{ row.sceneId }}</span></template>
          </el-table-column>
          <el-table-column prop="eventType" label="事件类型" width="160" sortable>
            <template #default="{ row }"><span class="mono">{{ row.eventType }}</span></template>
          </el-table-column>
          <el-table-column label="结果" width="120">
            <template #default="{ row }">
              <StatusDot :tone="toneOf(classifyOf(row))" :text="classifyOf(row)?.label || '未定态'" />
            </template>
          </el-table-column>
          <el-table-column prop="eventKey" label="幂等键" min-width="180" show-overflow-tooltip>
            <template #default="{ row }"><span class="mono">{{ row.eventKey }}</span></template>
          </el-table-column>
          <el-table-column prop="traceId" label="TraceId" min-width="150" show-overflow-tooltip>
            <template #default="{ row }"><span class="mono">{{ row.traceId }}</span></template>
          </el-table-column>
          <el-table-column label="说明" min-width="180" show-overflow-tooltip>
            <template #default="{ row }">
              <span :class="{ bad: classifyOf(row)?.key === 'FAILED' }">{{ row.detail || '-' }}</span>
            </template>
          </el-table-column>
        </el-table>

        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="paged.total"
          :page-sizes="[20, 50, 100]"
          layout="total, sizes, prev, pager, next"
          class="pager"
          @size-change="onSizeChange"
        />
      </template>
    </Panel>

    <p class="foot-note">
      口径待对齐：分类按状态与幂等标记推导，未匹配到已知取值的记录单列未定态，不并入写入成功。仅管理员可见，数据已脱敏，不含事件体与业务明文。
    </p>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import MetaRow from '@/components/MetaRow.vue'
import StatusDot from '@/components/StatusDot.vue'
import Panel from '@/components/Panel.vue'
import { graphApi } from '@/api'
import { CODE } from '@/utils/constants'
import {
  AUDIT_CATEGORY_ORDER,
  AUDIT_CATEGORY,
  classify,
  summarize,
  filterRecords,
  paginate,
  distinctValues,
  collectAll
} from '@/utils/auditView'
import ExportButton from '@/components/ExportButton.vue'
import { useUserStore } from '@/stores/user'
import { enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 写入审计面板：只读，四态齐全（规范 §4.5–4.7）。
 *
 * 空态要区分「这段时间没有记录」与「筛选把记录都排除了」——两者动作不同，
 * 前者放宽时间，后者清筛选。这里合成一句同时给出两个方向，避免用户只试一个。
 */
const rootEl = ref(null)
// 首屏编排只播一次：翻页与筛选走的是同一个 reload()，没有门闸会每次都重放（§5.1）
const enterGate = createOnceGate()
const loading = ref(true)
const loadError = ref('')
// 全量快照：筛选、KPI、分页与导出都从这一份算，四者才对得上同一个数
const rawRecords = ref([])
const truncated = ref(false)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm:ss'))

const timeRange = ref(null)
const sceneId = ref('')
const eventType = ref('')
const category = ref('')
const page = ref(1)
const size = ref(20)

const shortcuts = [
  { text: '近 1 小时', value: () => [dayjs().subtract(1, 'hour').toDate(), dayjs().toDate()] },
  { text: '近 24 小时', value: () => [dayjs().subtract(1, 'day').toDate(), dayjs().toDate()] },
  { text: '近 7 天', value: () => [dayjs().subtract(7, 'day').toDate(), dayjs().toDate()] }
]

const categoryOptions = AUDIT_CATEGORY_ORDER.map((k) => AUDIT_CATEGORY[k])

// 下拉选项从本次返回的记录里抽：写死清单在换场景后会列出不存在的类型
const sceneOptions = computed(() => distinctValues(rawRecords.value, 'sceneId'))
const eventTypeOptions = computed(() => distinctValues(rawRecords.value, 'eventType'))

const filtered = computed(() =>
  filterRecords(rawRecords.value, {
    from: timeRange.value?.[0],
    to: timeRange.value?.[1],
    sceneId: sceneId.value,
    eventType: eventType.value,
    category: category.value
  })
)
const summary = computed(() => summarize(filtered.value))
const paged = computed(() => paginate(filtered.value, page.value, size.value))

const user = useUserStore()
const hasExportPerm = computed(() => user.hasPerm('analytics:export'))
/** 导出带当前时间范围与筛选项，导出范围与屏幕上的筛选口径一致。 */
const exportParams = computed(() => ({
  sceneId: sceneId.value || undefined,
  eventType: eventType.value || undefined,
  from: timeRange.value?.[0] ? dayjs(timeRange.value[0]).format('YYYY-MM-DD HH:mm:ss') : undefined,
  to: timeRange.value?.[1] ? dayjs(timeRange.value[1]).format('YYYY-MM-DD HH:mm:ss') : undefined
}))

// 语义映射：成功→ok，处理中/卡死→warn，失败→danger，重复投递与未定态→中性
const toneOf = (c) => {
  if (!c) return 'neutral'
  if (c.key === 'APPLIED') return 'ok'
  if (c.key === 'FAILED') return 'danger'
  if (c.key === 'PENDING' || c.key === 'STUCK') return 'warn'
  return 'neutral'
}

function classifyOf(row) {
  return classify(row)
}

function toggleCategory(key) {
  category.value = category.value === key ? '' : key
  page.value = 1
}

function onSizeChange() {
  page.value = 1
}

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    // 一次拉全量再本地分页：后端 events 接口的 status 参数表达不出「重复投递」这一类
    // （它不写 event_log 行），KPI 与筛选口径都在 auditView 里定，两处各算一遍必然对不上。
    const snap = await collectAll(
      (p, s) => graphApi.eventAudit({ page: p, size: s }),
      { size: 200 }
    )
    rawRecords.value = snap.items
    truncated.value = snap.truncated
    dataAsOf.value = snap.dataAsOf || dayjs().format('YYYY-MM-DD HH:mm:ss')
  } catch (err) {
    if (err?.code) console.warn('[audit] 加载失败 code=' + err.code)
    // 面板级失败就地显示并给重试，不弹 toast（§4.7）
    loadError.value =
      err?.code === CODE.PORTRAIT_NOT_READY
        ? '审计数据还没准备好，等这一轮写入落库后再刷新。'
        : err?.userMessage || '审计数据没能加载出来，请稍后重试。'
    rawRecords.value = []
    truncated.value = false
  } finally {
    loading.value = false
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.page-head, .kpi-row, .panel' })
      })
    }
  }
}

onMounted(reload)
</script>

<style scoped>
.w-340 {
  width: 340px;
}
.w-150 {
  width: 150px;
}
.w-160 {
  width: 160px;
}
.w-130 {
  width: 130px;
}

.kpi-row {
  display: flex;
  gap: 0;
  border-bottom: var(--line-1);
  padding-bottom: 16px;
  flex-wrap: wrap;
}
.kpi-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 24px;
  border: none;
  border-left: 1px solid var(--ink-200);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.kpi-item:first-child {
  border-left: none;
  padding-left: 0;
}
.kpi-item.static {
  cursor: default;
}
.kpi-item:not(.static):hover {
  background: var(--accent-tint);
}
.kpi-item.active {
  background: var(--accent-tint);
}
.kpi-item.active .kpi-v {
  color: var(--accent);
}
.kpi-v {
  font-size: 22px;
  line-height: 30px;
  font-weight: 600;
  color: var(--ink-900);
  font-variant-numeric: tabular-nums;
}
.kpi-v.tone-ok {
  color: var(--ok);
}
.kpi-v.tone-warn {
  color: var(--warn);
}
.kpi-v.tone-danger {
  color: var(--danger);
}
.kpi-k {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.rate-note {
  margin: 8px 0 16px;
  /* micro：口径说明角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  max-width: 720px;
}
.panel-note {
  /* micro：条数角标 */
  font-size: 11px;
  line-height: 16px;
  font-weight: 400;
  color: var(--ink-500);
}
.table-skeleton {
  padding: 0 16px;
}
.table-note {
  margin: 0 16px 12px;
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
.pager {
  justify-content: flex-end;
  padding: 12px 16px 0;
}
.bad {
  color: var(--danger);
}
.foot-note {
  margin: 12px 0 0;
  /* micro：口径脚注 */
  font-size: 11px;
  line-height: 16px;
  /* 口径脚注是用户判断数据可信度的依据，属可读文字（§2.2） */
  color: var(--ink-500);
}
@media (max-width: 767px) {
  .kpi-item {
    padding: 8px 12px;
  }
  /* 筛选区在窄屏纵向排：日期范围组件定宽 340px 是页面级横滚的唯一来源 */
  .filters {
    flex-direction: column;
    align-items: stretch;
  }
  .filters > * {
    width: 100%;
  }
  .w-340 {
    width: 100%;
  }
}
</style>
