<template>
  <div ref="rootEl" class="screen" :class="[{ 'is-mobile': app.isMobile }, app.theme === 'dark' ? 'void-scope' : 'paper-scope']" :style="screenStyle">
    <div class="screen-inner" :style="innerStyle">
      <header class="s-head">
        <div class="s-head-left">
          <span class="s-mark" aria-hidden="true"></span>
          <span class="s-title">{{ PRODUCT_NAME }}</span>
          <span class="s-sub">数据大屏</span>
        </div>
        <div class="s-head-right">
          <span class="ws" :class="{ on: notify.connected }">
            <i></i>{{ notify.connected ? '实时推送中' : '连接中' }}
          </span>
          <span class="clock tnum">{{ clock }}</span>
          <!-- 大屏同样支持光暗切换：大屏常驻显示在公共区域，
               白天在明亮环境里深色底反光严重，需要能切浅色。 -->
          <button class="s-theme" type="button" :aria-label="app.theme === 'dark' ? '切换到浅色大屏' : '切换到深色大屏'" @click="app.toggleTheme()">
            <el-icon :size="14"><Sunny v-if="app.theme === 'dark'" /><Moon v-else /></el-icon>
          </button>
          <button class="s-enter" type="button" @click="$router.push('/student/portrait')">进入系统</button>
        </div>
      </header>

      <!-- 降级说明：如实说明缺数，不显示估算值 -->
      <div v-if="degraded.length" class="s-degrade">
        <span>数据源降级：{{ degraded.join('、') }}不可用，对应板块显示占位而非估算值</span>
      </div>

      <!-- 首次加载：整屏骨架，形状是三列布局的几何简化（§4.6） -->
      <div v-if="firstLoading" class="s-skeleton" role="status" aria-label="大屏数据加载中">
        <div class="s-skeleton-row" v-for="n in 3" :key="n">
          <span class="s-skeleton-block"></span>
          <span class="s-skeleton-block"></span>
          <span class="s-skeleton-block"></span>
        </div>
      </div>

      <!-- 首屏失败：说清哪一块没拿到，并给重试；不留一屏空白 -->
      <div v-else-if="firstError" class="s-fail">
        <p class="s-fail-title">大屏数据没能加载出来</p>
        <p class="s-fail-desc">{{ firstError }}</p>
        <button class="s-fail-retry" type="button" :disabled="retrying" @click="reloadAll">{{ retrying ? '重新加载中…' : '重新加载' }}</button>
      </div>

      <!-- KPI：单行数字组，hairline 竖线分隔，无图标块 -->
      <section v-if="!firstLoading && !firstError" class="s-kpi">
        <StatStrip dark :items="kpis">
          <!-- 归因入口必须挂在产生疑问的那张卡上（预警数），
               放到页面角落会让人先去别处找入口 -->
          <template #action="{ item }">
            <button v-if="item.why" class="why-btn" type="button" @click="attributionOpen = true">为什么变</button>
          </template>
        </StatStrip>
      </section>

      <section v-if="!firstLoading && !firstError" class="s-body">
        <div class="s-col left">
          <div class="s-panel flex-1">
            <div class="s-panel-head">
              <span class="s-panel-title">{{ profile.growthTitle || '当前场景暂无该指标' }}</span>
              <span v-if="isDerived('growthTrend')" class="s-micro">推演</span>
              <AsOfTag v-if="hasBlock('growthTrend')" :value="overview.dataAsOf?.portrait" freshness="BATCH" />
            </div>
            <EChartsBase v-if="hasBlock('growthTrend')" :option="growthOption" height="100%" :theme="chartTheme" />
            <div v-else class="chart-empty">{{ profile.emptyHint }}</div>
          </div>

          <div class="s-panel flex-1">
            <div class="s-panel-head">
              <span class="s-panel-title">{{ deptTitle }}</span>
              <span v-if="isDerived('deptDistribution')" class="s-micro">推演</span>
              <AsOfTag v-if="hasBlock('deptDistribution')" :value="overview.dataAsOf?.portrait" freshness="BATCH" />
            </div>
            <EChartsBase v-if="hasBlock('deptDistribution')" :option="deptOption" height="100%" :theme="chartTheme" />
            <div v-else class="chart-empty">{{ profile.emptyHint }}</div>
          </div>
        </div>

        <div class="s-col center">
          <div class="s-panel flex-1">
            <div class="s-panel-head">
              <span class="s-panel-title">{{ realtimeTitle }}</span>
              <AsOfTag :value="realtimeAsOf" freshness="REALTIME" hint="由实时推送更新，端到端约 5 秒" />
            </div>
            <EChartsBase :option="realtimeOption" height="100%" :theme="chartTheme" />
          </div>

          <div class="s-panel flex-1">
            <div class="s-panel-head">
              <span class="s-panel-title">活跃度热力图</span>
              <span v-if="isDerived('activityHeatmap')" class="s-micro">推演</span>
              <AsOfTag v-if="hasBlock('activityHeatmap')" :value="overview.dataAsOf?.portrait" freshness="BATCH" />
            </div>
            <EChartsBase v-if="hasBlock('activityHeatmap')" :option="heatmapOption" height="100%" :theme="chartTheme" />
            <div v-else class="chart-empty">暂无活跃度数据</div>
          </div>
        </div>

        <div class="s-col right">
          <div class="s-panel rank-panel">
            <div class="s-panel-head">
              <span class="s-panel-title">{{ profile.rankTitle || '当前场景暂无该指标' }}</span>
              <AsOfTag v-if="hasBlock('hotCourses')" :value="overview.dataAsOf?.portrait" freshness="BATCH" />
            </div>
            <div v-if="hasBlock('hotCourses')" class="rank-list">
              <div v-for="(c, i) in (overview.hotCourses || []).slice(0, 6)" :key="c.courseName || c.projectName || c.doctorName || i" class="rank-row">
                <span class="rk tnum">{{ String(i + 1).padStart(2, '0') }}</span>
                <span class="rn">{{ c.courseName || c.projectName || c.doctorName || rankEntityName || '未命名' }}</span>
                <span class="rp">
                  <span class="rp-fill" :style="{ width: rankWidth(c) }"></span>
                </span>
                <span class="rv tnum">{{ c.studentCount ?? c.memberCount ?? c.caseCount ?? c.count ?? '-' }}</span>
              </div>
            </div>
            <div v-else class="chart-empty">{{ profile.emptyHint }}</div>
          </div>

          <div class="s-panel flex-1">
            <div class="s-panel-head">
              <span class="s-panel-title">{{ profile.warningTitle || '实时预警' }}</span>
              <span class="s-micro">{{ liveList.length }} 条</span>
              <AsOfTag :value="realtimeAsOf" freshness="REALTIME" />
            </div>
            <el-scrollbar class="warn-scroll">
              <div v-for="(w, i) in liveList" :key="w.warningId || i" class="warn-row" :class="{ fresh: i === 0 && flash }">
                <span class="warn-dot" :class="'lv-' + (w.level || 'HIGH').toLowerCase()" aria-hidden="true"></span>
                <!-- 预警对象的字段名随业务域不同：校园是学生，企业是员工，医院是患者。
                     只认 studentName 会让后两者整列空白，读者以为预警没有对象。 -->
                <span class="wn">{{ w.studentName || w.employeeName || w.patientName || w.name || w.title }}</span>
                <span class="wd">{{ w.content || '-' }}</span>
                <span class="wt">{{ relative(w.occurredAt) }}</span>
              </div>
              <div v-if="!liveList.length" class="empty">暂无预警</div>
            </el-scrollbar>
          </div>

          <div class="s-panel graph-summary">
            <template v-if="hasBlock('graphSummary')">
              <div class="gs-item">
                <span class="gs-v tnum">{{ num(overview.graphSummary?.nodeCount) }}</span>
                <span class="gs-k">图节点</span>
              </div>
              <span class="gs-sep" aria-hidden="true"></span>
              <div class="gs-item">
                <span class="gs-v tnum">{{ num(overview.graphSummary?.edgeCount) }}</span>
                <span class="gs-k">图关系</span>
              </div>
              <span class="gs-sep" aria-hidden="true"></span>
              <div class="gs-item">
                <span class="gs-v tnum">{{ num(overview.graphSummary?.communities) }}</span>
                <span class="gs-k">社群数</span>
              </div>
            </template>
            <div v-else class="gs-empty">图数据未就绪</div>
          </div>
        </div>
      </section>

      <footer v-if="!firstLoading && !firstError" class="s-foot">
        <span class="foot-item"><i class="dot batch"></i>批处理：{{ batchFoot }}</span>
        <span class="foot-item"><i class="dot real"></i>实时：{{ realtimeFoot }}</span>
        <span class="foot-right">数据截至 {{ overview.dataAsOf?.portrait || '—' }} · {{ overview.dataAsOf?.realtime || '—' }}</span>
      </footer>
    </div>

    <!-- 归因抽屉：el-drawer 会 teleport 到 body，放在模板末尾便于与页面状态一起管理 -->
    <WarningAttributionDrawer v-model="attributionOpen" :days="7" :theme="chartTheme" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import dayjs from 'dayjs'
import EChartsBase from '@/components/EChartsBase.vue'
import AsOfTag from '@/components/AsOfTag.vue'
import StatStrip from '@/components/StatStrip.vue'
import WarningAttributionDrawer from './WarningAttributionDrawer.vue'
import { analyticsApi, realtimeApi, sceneApi } from '@/api'
import { resolveSceneProfile, buildSceneKpis } from '@/utils/sceneScreenProfile'
import { DATA_MODE } from '@/utils/request'
import { useAppStore } from '@/stores/app'
import { Moon, Sunny } from '@element-plus/icons-vue'
import { useNotifyStore } from '@/stores/notify'
import { CHART_COLOR, PRODUCT_NAME } from '@/utils/constants'
import { num, relative } from '@/utils/format'
import { playOncePerSession } from '@/utils/motionSession'
import { chartDuration } from '@/utils/chartMotion'
import { connectWs } from '@/utils/websocket'
import { mockRealtimeTick } from '@/utils/mock'
import { heroAssemble } from '@/motion'

/**
 * 数据大屏：1920×1080 设计稿等比缩放，手机改纵向流式。
 * 视觉上与大屏同源同色（深色域 token + 光青），禁一切装饰性渐变与循环脉冲。
 * 数据口径：sources 标降级、derivedBlocks 标推演块，取不到就显示占位，不拿常量补齐。
 */
const app = useAppStore()
const notify = useNotifyStore()

// 场景口径取自 scene/current 与 scene/model；取不到时显示中性占位，不冒充校园口径。
const sceneCurrent = ref(null)
const sceneModel = ref(null)
const profile = computed(() => resolveSceneProfile(sceneCurrent.value, sceneModel.value))
const deptTitle = computed(() => {
  const term = sceneModel.value?.terminology || {}
  const unit = term.dept || term.department
  return unit ? unit + '分布' : (profile.value.business ? '成员分布' : profile.value.emptyHint)
})
/* 实时曲线标题与页脚口径都跟着场景走。
 * 早先这里写死成校园口径的入馆折线与入馆人数，
 * 切到企业或医院场景后，同一张图讲的是校园的事，读者会以为数据串了场景。 */
const realtimeTitle = computed(() =>
  (profile.value.seriesName || '活跃数') + '实时折线'
)
const batchFoot = computed(() =>
  [profile.value.growthTitle, deptTitle.value, '热力图', profile.value.rankTitle]
    .filter((s) => s && s !== profile.value.emptyHint)
    .join(' / ') || '画像 / 增长趋势 / 分布 / 排行'
)
const realtimeFoot = computed(() =>
  [profile.value.activeTitle, '消费监控', '预警'].filter(Boolean).join(' / ')
)
const rankEntityName = computed(() => {
  const term = sceneModel.value?.terminology || {}
  if (profile.value.business === 'campus') return term.course || ''
  if (profile.value.business === 'enterprise') return term.project || ''
  return term.doctor || ''
})

// 图表主题跟随全局光暗：大屏切浅色时图表必须一起换，
// 否则深色图表画在浅底上会糊成一片（网格线与文字都是浅色）。
const chartTheme = computed(() => (app.theme === 'dark' ? 'dark' : 'light'))

const overview = ref({ kpi: {}, growthTrend: [], deptDistribution: [], hotCourses: [], activityHeatmap: [], graphSummary: null, dataAsOf: {}, sources: {}, derivedBlocks: [] })

/* 只把 real/fallback 当降级信号。
 * memberTotalSource 用的是另一套取值（archive / graph），表示「这个数字取自哪一份数据」，
 * 不是「这一路取没取到」。不排除它的话，正常状态会被当成降级挂在页面上。 */
const degraded = computed(() =>
  Object.entries(overview.value.sources || {})
    .filter(([k, v]) => v === 'fallback' && k !== 'memberTotalSource')
    .map(([k]) => ({ user: '用户服务', graphOverview: '图总览', graphRank: '图计算排行', realtime: '实时预警' }[k] || k))
)
const hasBlock = (key) => {
  const o = overview.value
  if (key === 'graphSummary') return !!o.graphSummary && o.graphSummary.ready !== false
  return Array.isArray(o[key]) && o[key].length > 0
}
const isDerived = (key) => (overview.value.derivedBlocks || []).includes(key)
const realtimeAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm:ss'))
const clock = ref(dayjs().format('YYYY-MM-DD HH:mm:ss'))
const flash = ref(false)
const liveList = ref([])
const scale = ref(1)
// 归因抽屉开关：入口在预警数那张 KPI 卡的右下角
const attributionOpen = ref(false)

/* 成员总数按口径标注来源。
 *
 * 档案口径（archive）的数字来自 student_info，图口径（graph）来自节点计数。
 * 演示环境两者差很多（档案 2 条、图里 120 个学生），只写「学生总数」会让人以为大屏算错。
 * 标注只在 archive 时加：graph 是默认预期，每条都标反而变成噪音。 */
const kpis = computed(() => {
  const items = buildSceneKpis(overview.value.kpi, profile.value, num).map((it, i) =>
    /* 预警数是这组 KPI 的固定第三项（buildSceneKpis 的出参顺序）。
     * 在这里标记，而不是在模板里写死下标：以后调整 KPI 顺序时，
     * 「为什么变」会跟着预警数走，不会挂到别的卡上。 */
    i === 2 ? { ...it, why: true } : it
  )
  const src = overview.value.sources?.memberTotalSource
  if (src === 'archive' && items.length) {
    return [{ ...items[0], label: items[0].label + '（档案）' }, ...items.slice(1)]
  }
  return items
})

const rankWidth = (c) => {
  const value = (row) => row?.pagerank ?? row?.count ?? row?.studentCount ?? row?.memberCount ?? row?.caseCount ?? 0
  const top = value(overview.value.hotCourses?.[0] || {}) || 1
  return Math.min(100, Math.round((value(c) / top) * 100)) + '%'
}

const rootEl = ref(null)
const firstLoading = ref(true)
const firstError = ref('')
const retrying = ref(false)
const screenStyle = computed(() => {
  if (app.isMobile) return {}
  return { height: '100vh', overflow: 'hidden' }
})
const innerStyle = computed(() => {
  if (app.isMobile) return {}
  return {
    transform: 'scale(' + scale.value + ')',
    transformOrigin: 'center center',
    width: '1920px',
    height: '1080px',
    position: 'absolute',
    left: '50%',
    top: '50%',
    marginLeft: '-960px',
    marginTop: '-540px'
  }
})

function updateScale() {
  if (app.isMobile) return
  scale.value = Math.min(window.innerWidth / 1920, window.innerHeight / 1080)
}

// 深色域图表统一口径：坐标文字 snow-3，网格 void-700，主序列光青。
// 字号取 12：图内坐标是承载读数的文字，10px 在投影与大屏缩放下不可读（规范 §2.3）。
/* 图表配色按主题取：深色用 dark*，浅色用 screenLight*。
 * 必须做成计算属性而不是常量——常量在模块加载时求值一次，
 * 主题切换后不会更新，浅色下仍会画紫色（实测就是这个现象）。 */
/* 六个取色计算属性。
 * 注意：内部必须直接读 CHART_COLOR.dark*，不能读自身同名 .value——
 * 写成 cPrimary.value ? ... : ... 会形成自引用死循环，Vue 会抛递归警告且取值为空。 */
const cPrimary = computed(() => (app.theme === 'dark' ? CHART_COLOR.darkPrimary : CHART_COLOR.screenLightPrimary))
const cContrast = computed(() => (app.theme === 'dark' ? CHART_COLOR.darkContrast : CHART_COLOR.screenLightContrast))
const cGrid = computed(() => (app.theme === 'dark' ? CHART_COLOR.darkGrid : CHART_COLOR.screenLightGrid))
const cAxis = computed(() => (app.theme === 'dark' ? CHART_COLOR.darkAxis : CHART_COLOR.screenLightAxis))
const cPanel = computed(() => (app.theme === 'dark' ? CHART_COLOR.darkPanel : CHART_COLOR.screenLightPanel))
const axisLabel = computed(() => ({ color: cAxis.value, fontSize: 12 }))
const splitLine = computed(() => ({ lineStyle: { color: cGrid.value } }))

const growthOption = computed(() => ({
  grid: { left: 46, right: 16, top: 20, bottom: 26 },
  tooltip: { trigger: 'axis' },
  xAxis: {
    type: 'category',
    data: (overview.value.growthTrend || []).map((p) => String(p?.date || '').slice(5)),
    axisLine: { lineStyle: { color: cGrid.value } },
    axisLabel: { ...axisLabel.value, interval: 5 }
  },
  yAxis: { type: 'value', scale: true, axisLabel: axisLabel.value, splitLine: splitLine.value },
  series: [
    {
      type: 'line',
      smooth: true,
      symbol: 'none',
      data: (overview.value.growthTrend || []).map((p) => p.count),
      lineStyle: { width: 1.5, color: cPrimary.value },
      areaStyle: { opacity: 0.1, color: cPrimary.value }
    }
  ]
}))

const deptOption = computed(() => {
  const list = [...(overview.value.deptDistribution || [])].sort((a, b) => a.count - b.count)
  return {
    grid: { left: 92, right: 56, top: 8, bottom: 8 },
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    xAxis: { type: 'value', show: false },
    yAxis: {
      type: 'category',
      data: list.map((d) => d.deptName),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: axisLabel.value
    },
    series: [
      {
        type: 'bar',
        data: list.map((d) => d.count),
        barWidth: 9,
        itemStyle: { color: cPrimary.value, borderRadius: [0, 2, 2, 0], opacity: 0.75 },
        label: {
          show: true,
          position: 'right',
          color: cAxis.value,
          fontSize: 12,
          formatter: (p) => list[p.dataIndex].count + ' ' + (profile.value.deptUnit || '')
        }
      }
    ]
  }
})

const realtimeOption = computed(() => ({
  grid: { left: 46, right: 20, top: 24, bottom: 28 },
  tooltip: { trigger: 'axis' },
  xAxis: {
    type: 'category',
    boundaryGap: false,
    data: notify.series.x.map((x) => (x || '').slice(11, 16)),
    axisLine: { lineStyle: { color: cGrid.value } },
    axisLabel: axisLabel.value
  },
  yAxis: { type: 'value', axisLabel: axisLabel.value, splitLine: splitLine.value },
  series: [
    {
      name: profile.value.seriesName || '活跃数',
      type: 'line',
      smooth: true,
      symbol: 'none',
      data: notify.series.gate,
      lineStyle: { width: 1.5, color: cContrast.value },
      areaStyle: { opacity: 0.1, color: cContrast.value }
    }
  ],
  // 动画时长按档位取：EChartsBase 在降级档会整体关掉动画，这里给的时长
  // 只在 full 档生效，写死常量会让「策略改了但时长没改」变成新的分叉点。
  animationDuration: chartDuration(300)
}))

const heatmapOption = computed(() => {
  const arr = overview.value.activityHeatmap || []
  const depts = [...new Set(arr.map((a) => a.deptName))]
  const grades = [...new Set(arr.map((a) => a.grade))].sort()
  const data = arr.map((a) => [grades.indexOf(a.grade), depts.indexOf(a.deptName), a.value])
  return {
    grid: { left: 78, right: 16, top: 12, bottom: 46 },
    tooltip: { formatter: (p) => depts[p.value[1]] + ' · ' + grades[p.value[0]] + ' 级<br/>活跃度 ' + p.value[2] },
    xAxis: { type: 'category', data: grades.map((g) => g + ' 级'), axisLabel: axisLabel.value, splitArea: { show: false } },
    yAxis: { type: 'category', data: depts, axisLabel: axisLabel.value },
    visualMap: {
      min: 0,
      max: 1,
      calculable: false,
      orient: 'horizontal',
      left: 'center',
      bottom: 0,
      itemWidth: 10,
      itemHeight: 60,
      textStyle: { color: cAxis.value, fontSize: 12 },
      // 单色阶（深 → 光青）：不用彩虹系列色
      /* 色阶按主题取：深色底用深→亮，浅色底用浅→深。
         同一套色阶在两种底上必有一边糊掉，这是实测结论。 */
      inRange: { color: app.theme === 'dark' ? CHART_COLOR.darkScale : CHART_COLOR.lightScale }
    },
    series: [{ type: 'heatmap', data, label: { show: false }, itemStyle: { borderColor: cPanel.value, borderWidth: 1 } }]
  }
})

async function loadSceneModel() {
  try {
    const [cur, mdl] = await Promise.all([sceneApi.current(), sceneApi.model()])
    sceneCurrent.value = cur || null
    sceneModel.value = mdl || null
  } catch {
    // 场景接口降级时保留中性占位，不把其他场景的术语套到当前页。
    sceneCurrent.value = null
    sceneModel.value = null
  }
}

async function loadOverview(initial = false) {
  try {
    overview.value = await analyticsApi.screenOverview()
    firstError.value = ''
  } catch (e) {
    // 首屏失败清空走占位与横幅，不用演示数据掩盖故障；轮询失败保留上一次成功快照——
    // 服务抖一下就整屏空白，比短暂显示旧数据更容易被误读成「系统坏了」。
    console.warn('[screen] 大屏聚合加载失败', e?.message)
    if (DATA_MODE === 'real' && initial) {
      overview.value = { kpi: {}, growthTrend: [], deptDistribution: [], hotCourses: [], activityHeatmap: [], graphSummary: null, dataAsOf: {}, sources: {}, derivedBlocks: [] }
    }
    // 首屏失败要说清三件事：出了什么、点哪里重试、当前显示的是什么（降级口径）。
    if (initial) {
      firstError.value = '聚合数据暂时取不到：当前显示空占位，不会用估算值冒充。点「重新加载」立即重试；服务恢复后每 60 秒的自动刷新也会回填。'
    }
  } finally {
    firstLoading.value = false
  }
}

async function reloadAll() {
  if (retrying.value) return
  retrying.value = true
  firstLoading.value = true
  firstError.value = ''
  /* 重试失败也必须放开按钮：没有 finally 时，场景接口或 buildLiveList 抛错
   * 会让 retrying 永久为 true，用户只剩一个点不动的「重新加载中…」。 */
  try {
    await Promise.all([loadSceneModel(), loadOverview(true)])
    buildLiveList()
  } finally {
    retrying.value = false
  }
}

function buildLiveList() {
  const fromWs = notify.liveWarnings.map((w) => ({ ...w, studentName: w.title, content: w.content }))
  liveList.value = fromWs
  if (!fromWs.length) {
    liveList.value = (overview.value.realtimeWarnings || []).map((w) => ({
      warningId: w.warningId,
      studentName: w.studentName,
      content: w.content || '触发了预警规则',
      level: w.level,
      occurredAt: w.occurredAt
    }))
  }
}

let clockTimer = null
let tickTimer = null
let overviewTimer = null

onMounted(async () => {
  updateScale()
  window.addEventListener('resize', updateScale)

  notify.bind()
  connectWs()

  await Promise.all([loadSceneModel(), loadOverview(true)])
  buildLiveList()

  try {
    const gate = await realtimeApi.libGate(24)
    notify.seedSeries(gate.points || [])
    realtimeAsOf.value = gate.dataAsOf || realtimeAsOf.value
  } catch {
    notify.seedSeries([])
  }

  // 首屏组装：大屏是低频场景，允许用 --dur-4 级编排。
  // 只编排三段：顶栏 / KPI / 三列主体，超过三段就变成"逐块闪现"（规范 §5.7）。
  // 同一会话只播一次：来回切换路由属于高频操作，重放会让人以为数据刷新了。
  if (rootEl.value && playOncePerSession('screen-hero')) {
    heroAssemble(rootEl.value, {
      steps: [
        { selector: '.s-head', y: 8, delay: 0 },
        { selector: '.s-kpi', y: 8, delay: 80 },
        { selector: '.s-body', y: 12, delay: 160 }
      ]
    })
  }

  clockTimer = setInterval(() => {
    clock.value = dayjs().format('YYYY-MM-DD HH:mm:ss')
  }, 1000)

  overviewTimer = setInterval(() => {
    loadOverview()
    buildLiveList()
  }, 60000)

  // 实时点：推送静默时用轮询兜底，保证折线持续更新
  tickTimer = setInterval(async () => {
    const now = dayjs().format('YYYY-MM-DD HH:mm:ss')
    try {
      const m = await realtimeApi.metrics()
      notify.pushPoint({ x: now, gate: m.activeStudentCount % 300, consume: Number(m.todayConsumeTotal) })
      realtimeAsOf.value = m.dataAsOf || now
    } catch {
      if (DATA_MODE !== 'real') {
        const t = mockRealtimeTick()
        notify.pushPoint({ x: t.hour, gate: t.count, consume: t.consume })
      }
      realtimeAsOf.value = now
    }
  }, 5000)
})

onUnmounted(() => {
  window.removeEventListener('resize', updateScale)
  clearInterval(clockTimer)
  clearInterval(tickTimer)
  clearInterval(overviewTimer)
})
</script>

<style scoped>
.screen {
  width: 100vw;
  height: 100vh;
  /* 用 --screen-* 而不是写死 void：同一套布局要能在浅色大屏下复用。
     浅色由 .paper-scope 提供另一组值，深色由 .void-scope 提供。 */
  /* 不写 fallback：scoped 选择器会先命中 fallback 的深色，
     导致 .paper-scope 提供的 --screen-bg 用不上（实测切浅色后仍是深底）。
     变量由 .paper-scope / .void-scope 保证一定存在。 */
  background: var(--screen-bg);
  color: var(--screen-text);
  overflow: hidden;
  position: relative;
}
.screen-inner {
  display: flex;
  flex-direction: column;
  /* 四周留白加大到 28/32：参考 wope 大屏是「内容被大量深色空间包住」，
   * 20/24 让面板几乎贴住视口边缘，整屏显得挤。 */
  padding: 28px 32px 24px;
  gap: 20px;
}

/* ===== 顶栏 ===== */
.s-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 44px;
  border-bottom: 1px solid var(--screen-border, rgba(167, 139, 250, 0.14));
  padding-bottom: 8px;
}
.s-head-left {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
/* 品牌点：纯色 + 一圈柔和外晕，不叠多层发光（§1.3 第 4 条禁发光堆叠） */
.s-mark {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--glow);
  align-self: center;
}
/* 纯色标题：禁渐变字 */
.s-title {
  font-size: 20px;
  line-height: 28px;
  font-weight: 600;
  letter-spacing: 1px;
  color: var(--screen-text, var(--snow-1));
}
.s-sub {
  font-size: 12px;
  color: var(--screen-text-dim, var(--snow-3));
}
.s-head-right {
  display: flex;
  align-items: center;
  gap: 16px;
  font-size: 12px;
  color: var(--screen-text-dim, var(--snow-3));
}
.ws {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.ws i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--screen-text-dim, var(--snow-3));
  display: inline-block;
}
.ws.on i {
  background: var(--ok);
}
.clock {
  color: var(--screen-text-dim, var(--snow-2));
}
.s-theme {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 1px solid var(--screen-border, var(--void-600));
  background: transparent;
  color: var(--screen-text-dim, var(--snow-2));
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.s-theme:hover {
  border-color: var(--glow);
  color: var(--glow);
}
.s-enter {
  border: 1px solid var(--screen-border, var(--void-600));
  background: transparent;
  color: var(--screen-text-dim, var(--snow-2));
  font-size: 12px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.s-enter:hover {
  border-color: var(--glow);
  color: var(--screen-text, var(--snow-1));
}

/* ===== 首次加载骨架与首屏失败 ===== */
.s-skeleton {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 0;
}
.s-skeleton-row {
  display: grid;
  grid-template-columns: 5fr 6fr 5fr;
  gap: 16px;
  flex: 1;
  min-height: 0;
}
.s-skeleton-block {
  background: var(--screen-panel, var(--void-800));
  border: var(--line-glow);
  border-radius: var(--r-md);
}
.s-fail {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--screen-text-dim, var(--snow-2));
}
.s-fail-title {
  margin: 0;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--screen-text, var(--snow-1));
}
.s-fail-desc {
  margin: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--screen-text-dim, var(--snow-3));
}
.s-fail-retry {
  margin-top: 8px;
  border: 1px solid var(--screen-border, var(--void-600));
  background: transparent;
  color: var(--screen-text-dim, var(--snow-2));
  font-size: 12px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.s-fail-retry:hover {
  border-color: var(--glow);
  color: var(--screen-text, var(--snow-1));
}

/* ===== 降级说明 ===== */
.s-degrade {
  display: flex;
  align-items: center;
  padding: 8px 12px;
  border-radius: var(--r-sm);
  border: 1px solid var(--screen-border, var(--void-600));
  border-left: 2px solid var(--warn);
  color: var(--screen-text-dim, var(--snow-2));
  font-size: 12px;
  line-height: 18px;
}

/* ===== KPI 行 ===== */
/* KPI 现在是 Bento 卡片组（StatStrip 已改），这里只控制区块间距，
 * 不再画底部横线——卡片自身已有描边，再压一条横线会形成「双层框」。 */
.s-kpi {
  padding: 0;
}
/* 「为什么变」：卡片内的次要入口。描边不加填充色——
 * 它是入口不是主操作，抢眼会盖过卡片里的数值本身。 */
.why-btn {
  border: 1px solid var(--screen-border, var(--ink-200));
  background: transparent;
  color: var(--screen-text-dim, var(--ink-500));
  font-size: 12px;
  line-height: 16px;
  padding: 2px 8px;
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.why-btn:hover {
  border-color: var(--screen-accent, var(--accent));
  color: var(--screen-text, var(--snow-1));
}

/* ===== 三列非对称 5:6:5 ===== */
.s-body {
  display: grid;
  grid-template-columns: 5fr 6fr 5fr;
  gap: 20px;
  flex: 1;
  min-height: 0;
}
.s-col {
  display: flex;
  flex-direction: column;
  gap: 20px;
  min-height: 0;
}

/* 面板：void-800 底 + 中性细描边 + 16px 圆角。
 * 描边从青色 line-glow 换成中性半透明白：紫调底上青色描边偏冷，
 * 和面板内的暖色数据点打架；参考 wope 也是中性描边。
 * 圆角 10 → 16，与大屏外的后台卡片保持同一套圆角语言。 */
.s-panel {
  display: flex;
  flex-direction: column;
  background: var(--screen-panel, var(--void-800));
  border: 1px solid var(--screen-border, rgba(255, 255, 255, 0.07));
  border-radius: var(--r-lg);
  padding: 16px 20px;
  overflow: hidden;
  min-width: 0;
  /* 悬停时描边轻微提亮：面板不是可点对象，但「当前关注哪块」需要反馈 */
  transition: border-color var(--dur-2) var(--ease-out);
}
.s-panel:hover {
  border-color: rgba(255, 255, 255, 0.14);
}
.s-panel.flex-1 {
  flex: 1;
  min-height: 0;
}
.s-panel :deep(.echarts-base) {
  flex: 1;
  min-height: 0;
}
.s-panel-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.s-panel-title {
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
  color: var(--screen-text, var(--snow-1));
  flex: 1;
  min-width: 0;
}
/* 推演 / 计数：面板右上角 micro 灰字，不用 tag */
.s-micro {
  /* micro：推演标记与计数角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--screen-text-dim, var(--snow-3));
  border: 1px solid var(--screen-border, var(--void-700));
  border-radius: var(--r-sm);
  padding: 0 4px;
}
.s-panel-head :deep(.as-of) {
  color: var(--screen-text-dim, var(--snow-3));
  /* micro：面板内数据截至时间戳 */
  font-size: 11px;
}
.s-panel-head :deep(.as-of .dot) {
  background: var(--screen-accent, var(--void-600));
}
.s-panel-head :deep(.as-of.realtime .dot) {
  background: var(--ok);
}

/* ===== 排行：细条代替进度条组件 ===== */
.rank-panel {
  flex: 0 0 auto;
}
.rank-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rank-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  line-height: 18px;
}
.rk {
  width: 16px;
  flex: 0 0 16px;
  color: var(--screen-text-dim, var(--snow-3));
  /* micro：排行序号角标 */
  font-size: 11px;
  line-height: 16px;
}
.rn {
  width: 96px;
  flex: 0 0 96px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--screen-text, var(--snow-1));
}
.rp {
  flex: 1;
  height: 2px;
  /* 轨道底色跟随主题：浅色下用 ink-100，否则白底上是一条深紫横杠 */
  background: var(--screen-grid, var(--void-700));
  border-radius: var(--r-full);
  overflow: hidden;
}
.rp-fill {
  display: block;
  height: 100%;
  /* 跟随主题：浅色墨黑、深色紫。写死 --glow 会让浅色下出现紫色条。 */
  background: var(--screen-accent, var(--glow));
  border-radius: var(--r-full);
  opacity: 0.7;
}
.rv {
  width: 44px;
  flex: 0 0 44px;
  text-align: right;
  color: var(--screen-text-dim, var(--snow-3));
}

/* ===== 预警流：语义圆点 + 单行截断，单次高亮淡出 ===== */
.warn-scroll {
  flex: 1;
  min-height: 0;
}
.warn-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
  font-size: 12px;
  line-height: 18px;
  border-bottom: 1px solid var(--screen-border, var(--void-700));
}
.warn-row:last-child {
  border-bottom: none;
}
.warn-row.fresh {
  animation: warnFade 1.2s var(--ease) 1;
}
@keyframes warnFade {
  from {
    background: rgba(193, 75, 58, 0.22);
  }
  to {
    background: transparent;
  }
}
.warn-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: 0 0 6px;
  background: var(--screen-text-dim, var(--snow-3));
}
.warn-dot.lv-high {
  background: var(--danger);
}
.warn-dot.lv-medium {
  background: var(--warn);
}
.wn {
  width: 64px;
  flex: 0 0 64px;
  color: var(--screen-text, var(--snow-1));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wd {
  flex: 1;
  min-width: 0;
  color: var(--screen-text-dim, var(--snow-3));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wt {
  flex: 0 0 auto;
  color: var(--screen-text-dim, var(--snow-3));
  /* micro：相对时间戳 */
  font-size: 11px;
  line-height: 16px;
}

/* ===== 图规模汇总 ===== */
.graph-summary {
  flex: 0 0 auto;
  flex-direction: row;
  align-items: center;
  justify-content: space-around;
  padding: 16px 12px;
}
.gs-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.gs-v {
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  /* 跟随主题：浅色墨黑、深色紫。写死 --glow 会让浅色下数字变紫。 */
  color: var(--screen-accent, var(--glow));
}
.gs-k {
  /* micro：图规模指标角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--screen-text-dim, var(--snow-3));
}
.gs-sep {
  width: 1px;
  height: 24px;
  /* 分隔线跟随主题：浅色用 ink-200，深色用 void-700 */
  background: var(--screen-border, var(--void-700));
}
.gs-empty,
.chart-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--screen-text-dim, var(--snow-3));
  font-size: 12px;
  min-height: 32px;
  width: 100%;
  flex: 1;
}

/* ===== 底栏 ===== */
.s-foot {
  display: flex;
  align-items: center;
  gap: 24px;
  /* micro：底栏口径角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--screen-text-dim, var(--snow-3));
  border-top: var(--line-glow);
  padding-top: 12px;
  flex-wrap: wrap;
}
.foot-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.dot {
  display: inline-block;
  width: 5px;
  height: 5px;
  border-radius: 50%;
}
.dot.batch {
  background: var(--screen-accent, var(--void-600));
}
.dot.real {
  background: var(--ok);
}
.foot-right {
  margin-left: auto;
}

/* ===== 手机：纵向流式，取消缩放 ===== */
.screen.is-mobile {
  width: 100%;
  height: auto;
  min-height: 100vh;
  overflow: visible;
}
.screen.is-mobile .screen-inner {
  position: static !important;
  transform: none !important;
  width: 100% !important;
  height: auto !important;
  margin: 0 !important;
  padding: 12px;
  gap: 12px;
}
.screen.is-mobile .s-body {
  grid-template-columns: 1fr;
}
.screen.is-mobile .s-title {
  font-size: 15px;
  letter-spacing: 0;
}
.screen.is-mobile .s-head {
  height: auto;
  flex-wrap: wrap;
  gap: 8px;
}
.screen.is-mobile .s-col {
  gap: 12px;
}
.screen.is-mobile .s-panel {
  min-height: 220px;
}
</style>
