<template>
  <div ref="rootEl" class="graph-page void-scope">
    <!-- 左上查询浮层：一行紧凑排布 -->
    <div class="g-query">
      <el-select
        v-model="centerType"
        size="small"
        class="q-type"
        filterable
        allow-create
        default-first-option
        :placeholder="entityOptions.length ? '节点类型' : '节点类型（配置加载失败）'"
        @change="onCenterTypeChange"
      >
        <el-option
          v-for="opt in entityOptions"
          :key="opt.value"
          :label="opt.label + (nodeStatsHint(opt.value) ? '（' + nodeStatsHint(opt.value) + '）' : '')"
          :value="opt.value"
        />
      </el-select>
      <el-input v-model="centerId" size="small" class="q-id" :placeholder="centerIdHint" @keyup.enter="load" />
      <div class="q-depth">
        <button
          v-for="d in [1, 2]"
          :key="d"
          type="button"
          class="depth-btn"
          :class="{ on: Number(depth) === d }"
          @click="setDepth(d)"
        >{{ d }} 跳</button>
      </div>
      <button type="button" class="q-go" :disabled="loading" @click="load">
        {{ loading ? '查询中' : '查询' }}
      </button>
    </div>

    <!-- 第二行：时间轴 -->
    <div class="g-asof">
      <button type="button" class="asof-toggle" :class="{ on: asOfOn }" @click="onAsOfToggle">
        {{ asOfOn ? '看历史' : '看当前' }}
      </button>
      <input
        v-model.number="asOfDaysAgo"
        type="range"
        min="0"
        max="365"
        step="1"
        class="asof-slider"
        :disabled="!asOfOn"
        @change="onAsOfChange"
      />
      <button
        v-if="asOfOn"
        type="button"
        class="asof-play"
        :class="{ on: playing }"
        @click="togglePlay"
      >
        {{ playing ? '暂停' : '回放' }}
      </button>
      <span v-if="asOfOn" class="asof-day">{{ asOfDay }}</span>
      <span v-if="asOfOn && growthNote" class="asof-growth">{{ growthNote }}</span>
      <span v-if="asOfOn && asOfApplied === false" class="asof-warn">当前存储不支持时间窗，展示的是实时图</span>
    </div>

    <!-- 右上：数据截至 + 计数 -->
    <div class="g-meta">
      <span class="meta-line">数据截至 {{ dataAsOf }}</span>
      <span class="meta-line tnum">{{ graphData.stats?.nodeCount ?? 0 }} 节点 · {{ graphData.stats?.edgeCount ?? 0 }} 关系</span>
      <span v-if="asOfOn" class="meta-history">历史视图 · {{ asOfDay }}</span>
    </div>

    <!-- 画布 -->
    <StarMap3D
      class="g-canvas"
      :data="starData"
      height="100%"
      :show-meta="false"
      :blocked-rects="blockedRects"
      @node-click="onNodeClick"
    />

    <!-- 加载态：画布上的一次性提示，不盖住画布本身（沉浸页保留视觉主体） -->
    <div v-if="loading" class="g-hint g-loading">正在查询关系，最多两层</div>
    <div v-else-if="loadError" class="g-hint g-error">
      {{ loadError }}
      <button type="button" class="g-retry" @click="load">重试</button>
    </div>
    <div v-else-if="limitHint" class="g-hint">{{ limitHint }}</div>
    <p v-if="entityLoadError" class="g-hint g-error">{{ entityLoadError }}</p>

    <!-- 右浮层：节点详情 -->
    <transition name="slide">
      <aside v-if="detail" class="g-detail">
        <header class="d-head">
          <h2 class="d-name">{{ detail.name || detail.id }}</h2>
          <button type="button" class="d-close" @click="detail = null">关闭</button>
        </header>
        <p class="d-type">{{ typeLabel(detail.label) }}<span class="d-id">{{ detail.id }}</span></p>

        <dl class="d-kv">
          <template v-for="(v, k) in detail.props || {}" :key="k">
            <dt>{{ propLabel(k) }}</dt>
            <dd>{{ formatAttr(v) }}</dd>
          </template>
        </dl>

        <div class="d-group">
          <div class="d-group-title">一跳邻居（{{ neighbors.length }}）</div>
          <ul class="d-list">
            <li v-for="n in neighbors" :key="n.id" class="d-row" @click="focusNode(n.id)">
              <span class="d-dot" :style="{ background: typeColors[n.label] || GRAPH_FALLBACK_COLOR }"></span>
              <span class="d-row-name">{{ n.name || n.id }}</span>
              <span class="d-row-type">{{ typeLabel(n.label) }}</span>
            </li>
            <li v-if="!neighbors.length" class="d-empty">这个节点没有相邻关系</li>
          </ul>
        </div>

        <!-- 供需匹配与接单闭环只属于校园的服务接单业务：企业/医院，以及任务与接单者之外的节点都不显示 -->
        <div v-if="canUseOrderTabs" class="d-tabs">
          <button
            v-for="t in TABS"
            :key="t.key"
            type="button"
            class="d-tab"
            :class="{ on: tab === t.key }"
            @click="tab = t.key"
          >{{ t.label }}</button>
        </div>

        <div v-if="canUseOrderTabs && tab === 'publish'" class="d-panel">
          <div class="d-inline">
            <el-input v-model="publishForm.title" size="small" class="d-form-input" placeholder="任务名称" />
            <el-input v-model="publishForm.skillCode" size="small" class="d-form-input" placeholder="需要的技能" />
          </div>
          <div class="d-inline">
            <el-input v-model="publishForm.budget" size="small" class="d-form-input" placeholder="预算（元）" />
            <el-input v-model="publishForm.areaCode" size="small" class="d-form-input" placeholder="服务区域" />
          </div>
          <p class="d-note">预算填 10–500 的整数。发布后会写入一条发布关系与一条技能需求关系。</p>
          <p v-if="publishError" class="d-note d-note-warn">{{ publishError }}</p>
          <button type="button" class="d-btn d-btn-wide" :disabled="publishing" @click="submitPublish">
            {{ publishing ? '发布中' : '发布任务' }}
          </button>
          <p v-if="publishReceipt" class="d-note">{{ publishReceipt }}</p>
        </div>

        <div v-if="canUseOrderTabs && tab === 'match'" class="d-panel">
          <div class="d-inline">
            <el-input v-model="matchTaskId" size="small" placeholder="任务 ID" @keyup.enter="loadMatch" />
            <button type="button" class="d-btn" :disabled="matchLoading" @click="loadMatch">匹配</button>
          </div>
          <p v-if="matches.taskName" class="d-note">{{ matches.taskName }}</p>
          <p class="d-note">总分取两侧评分的较小值：一侧极低分被另一侧高分掩盖，会推出对方明显不愿接的单。</p>
          <ul class="d-list">
            <li v-for="m in matches.items" :key="m.workerId" class="d-match">
              <div class="d-match-head">
                <span class="d-row-name">{{ m.workerName }}</span>
                <span class="d-score tnum">{{ (m.finalScore * 100).toFixed(0) }}</span>
              </div>
              <div class="d-bars">
                <span class="bar-label">需求方</span>
                <span class="bar"><span class="bar-fill" :style="{ width: Math.round(m.demandSideScore * 100) + '%' }"></span></span>
                <span class="bar-val tnum">{{ (m.demandSideScore * 100).toFixed(0) }}</span>
              </div>
              <div class="d-bars">
                <span class="bar-label">接单者</span>
                <span class="bar"><span class="bar-fill alt" :style="{ width: Math.round(m.supplySideScore * 100) + '%' }"></span></span>
                <span class="bar-val tnum">{{ (m.supplySideScore * 100).toFixed(0) }}</span>
              </div>
              <div v-if="reputationMap[m.workerId] && reputationMap[m.workerId].dimensions.length" class="d-dims">
                <span v-for="d in reputationMap[m.workerId].dimensions" :key="d.key" class="d-dim">
                  {{ d.label }} {{ Math.round(d.value * 100) }}
                </span>
              </div>
              <p v-if="reputationMap[m.workerId]?.missing" class="d-note">信誉未记录</p>
              <ul class="d-reasons">
                <li v-for="(r, i) in m.reasons" :key="i">{{ r }}</li>
              </ul>
            </li>
            <li v-if="!matches.items.length && !matchLoading" class="d-empty">换个任务 ID 试试；没有匹配结果时不会编造候选</li>
          </ul>
        </div>

        <div v-else-if="canUseOrderTabs && tab === 'accept'" class="d-panel">
          <div class="d-inline">
            <StatusDot :tone="statusTone(orderStatus)" :text="statusText(orderStatus)" />
            <span class="d-note">历史接单 {{ acceptCount }} 次</span>
          </div>
          <p v-if="orderStatus === 'accepted'" class="d-note">接单者 {{ acceptedWorkerName }}<span v-if="acceptAt"> · {{ acceptAt }} 接单</span></p>
          <p v-else-if="orderStatus === 'completed'" class="d-note">履约已完成，可以去评价这一段</p>
          <p v-else-if="orderStatus === 'cancelled'" class="d-note">这一单已取消，不再占用任何接单者</p>
          <p v-else-if="orderStatus === 'published'" class="d-note">还没有接单关系。候选名单给出的是人选，接不接取决于接单者本人。</p>
          <p v-else class="d-note">这张任务还没有发布记录，先在发布里建一单。</p>
          <button
            v-if="orderStatus === 'published'"
            type="button"
            class="d-btn d-btn-wide"
            :disabled="ordering"
            @click="confirmAccept"
          >{{ ordering ? '处理中' : '接下此单' }}</button>
          <button
            v-if="orderStatus === 'accepted'"
            type="button"
            class="d-btn d-btn-wide"
            :disabled="ordering"
            @click="submitComplete"
          >{{ ordering ? '处理中' : '标记履约完成' }}</button>
          <p v-if="orderError" class="d-note d-note-warn">{{ orderError }}</p>
          <p v-if="orderReceipt" class="d-note">{{ orderReceipt }}</p>
        </div>

        <div v-else-if="canUseOrderTabs" class="d-panel">
          <p class="d-note">评价按履约结果打分：星级、准时、态度各 1–5。提交后不可撤回与覆盖。</p>
          <div class="d-inline">
            <el-input v-model="reviewForm.workerId" size="small" class="d-form-input" placeholder="接单者编号" />
          </div>
          <div class="d-score-row">
            <span class="bar-label">星级</span>
            <button v-for="n in 5" :key="'s' + n" type="button" class="d-star" :class="{ on: reviewForm.stars >= n }" @click="reviewForm.stars = n">●</button>
            <span class="d-note tnum">{{ reviewForm.stars }}</span>
          </div>
          <div class="d-score-row">
            <span class="bar-label">准时</span>
            <button v-for="n in 5" :key="'p' + n" type="button" class="d-star" :class="{ on: reviewForm.punctual >= n }" @click="reviewForm.punctual = n">●</button>
            <span class="d-note tnum">{{ reviewForm.punctual }}</span>
          </div>
          <div class="d-score-row">
            <span class="bar-label">态度</span>
            <button v-for="n in 5" :key="'a' + n" type="button" class="d-star" :class="{ on: reviewForm.attitude >= n }" @click="reviewForm.attitude = n">●</button>
            <span class="d-note tnum">{{ reviewForm.attitude }}</span>
          </div>
          <p v-if="reviewError" class="d-note d-note-warn">{{ reviewError }}</p>
          <button type="button" class="d-btn d-btn-wide" :disabled="reviewing" @click="submitReview">
            {{ reviewing ? '提交中' : '提交评价' }}
          </button>
          <p v-if="reviewReceipt" class="d-note">{{ reviewReceipt }}</p>
        </div>
      </aside>
    </transition>

    <!-- 当前场景不支持任务类型时常驻提示：接单区块整组隐藏，但必须说明去哪儿开，
         否则用户只会以为接单功能坏了（第十一轮 D-01） -->
    <p v-if="campusScene && sceneTaskCapable === false" class="g-scene-note">
      当前场景没有任务类型，供需匹配与接单闭环只在服务接单场景下提供；到「场景与跨场景」页切到接单场景后再回来。
    </p>

    <!-- 左下：图分析摘要 -->
    <div ref="sideEl" class="g-side">
      <div class="side-title">图分析</div>
      <dl class="side-kv">
        <dt>社群</dt><dd>{{ tags.communityLabel || '-' }}</dd>
        <dt>影响力</dt><dd class="tnum">{{ tags.influence ?? '-' }}</dd>
        <!-- 课程维度的两行只在当前场景有课程实体时出现：
             企业/医院场景里既没有课程数也没有跨院系，固定显示只会是一排「-」 -->
        <template v-if="hasCourseEntity">
          <dt>课程数</dt><dd class="tnum">{{ tags.connectivity?.courseCount ?? '-' }}</dd>
          <dt>跨院系</dt><dd class="tnum">{{ tags.connectivity?.crossDeptCourses ?? '-' }}</dd>
        </template>
      </dl>
      <template v-if="hasCourseEntity">
        <div class="side-title">课程影响力</div>
        <ul class="side-list">
          <li v-for="c in rank.slice(0, 5)" :key="c.courseId" class="side-row">
            <span class="side-no tnum">{{ String(c.rank).padStart(2, '0') }}</span>
            <span class="side-name">{{ c.courseName }}</span>
            <span class="side-val tnum">{{ formatAttr(c.pagerank) }}</span>
          </li>
          <li v-if="!rank.length" class="side-empty">暂无排行</li>
        </ul>
      </template>
      <div class="side-title">社群分布</div>
      <ul class="side-list">
        <li v-for="c in communities" :key="c.label" class="side-row">
          <span class="side-name">{{ c.label }}</span>
          <span class="side-val tnum">{{ num(c.studentCount) }} 人</span>
        </li>
        <li v-if="!communities.length" class="side-empty">暂无社群</li>
      </ul>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import StarMap3D from '@/components/StarMap3D.vue'
import { graphApi, sceneApi, userApi } from '@/api'
import { useUserStore } from '@/stores/user'
import { useSceneUi } from '@/stores/sceneUi'
import { CODE, GRAPH_FALLBACK_COLOR, graphTypeColors } from '@/utils/constants'
import { enterStagger, fadeIn } from '@/motion'
import { resolveSceneCapability } from '@/utils/sceneCapability'
import { entityOptions as parseEntityOptions, nodeCountOf, typeLabelMap, graphLabelOf } from '@/utils/sceneX'
import { settleSection } from '@/utils/settle'
import { PROP_LABEL } from '@/utils/propLabels'
import { orderApi } from '@/api'
import StatusDot from '@/components/StatusDot.vue'
import {
  statusText,
  statusTone,
  validatePublish,
  validateScore,
  newTaskId
} from '@/utils/orderStory'
import { num } from '@/utils/format'
import {
  ACCEPT_STAGE,
  acceptStageOf,
  ongoingAcceptWorkers,
  acceptCountOf,
  acceptAtOf,
  reputationViewOf
} from '@/utils/acceptFlow'
import dayjs from 'dayjs'

/**
 * 知识图谱：全屏 3D 星图 + 浮层。
 * 交互由星图组件自研（拖拽旋转 / 滚轮缩放 / 双击聚焦），避免旧 2D 画布的拖拽幻影与节点堆叠。
 */
const user = useUserStore()
const sceneUi = useSceneUi()
const rootEl = ref(null)

// 谁在操作：发布/接单都按会话身份记录，不让前端自己编一个人
function currentUserId() {
  const u = user.user || {}
  return String(u.studentId || u.account || u.userId || 'anonymous')
}

// 写操作失败时给一句「发生了什么 + 现在能做什么」，错误码只进 console。
// 场景不匹配是 40001 且消息里带当前场景名，这一条要单独翻译成可执行动作。
function orderErrorText(err, fallback) {
  if (err?.code) console.warn('[order] ' + fallback + ' code=' + err.code)
  const msg = String(err?.message || '')
  if (msg.includes('不支持接单闭环') || msg.includes('service-dispatch')) {
    return '当前场景不支持接单闭环，先切到服务接单场景再试'
  }
  if (Number(err?.code) === 404 || Number(err?.code) === 40002) return '这张任务还没发布，先在发布里建一单'
  return fallback + '，稍后重试；已经写入的不受影响'
}
const loading = ref(false)
const loadError = ref('')
// 默认类型由当前场景的实体清单决定，不写死 STUDENT；配置没来时保持空，页面给提示。
const centerType = ref('')
// 中心节点是图里的业务学号（S:20210001 这类），不是登录账号的自增主键。
// 拿 user.user.userId 直接当学号查，学生拿到的是 1、管理员拿到的是 4，图库查不到必空。
const centerId = ref('')
const entityOptions = ref([])
/* 当前场景有没有课程实体：课程排行与课程维度指标只属于校园域，
 * 企业/医院场景里这些区块不该出现（请求也不该发）。 */
const hasCourseEntity = computed(() => !!graphLabelOf(entityOptions.value, 'course'))
const entityLoadError = ref('')
const catalogStats = ref(null)
/* 中心 ID 提示：有配置下发的示例编号就直接写出来（那是图上真实存在的业务主键），
 * 没有就说清楚要手填。不能拿节点类型的中文名当示例——「员工」不是可查询的编号。 */
const centerIdHint = computed(() => {
  const opt = entityOptions.value.find((o) => o.value === centerType.value)
  if (!centerType.value) return '中心 ID'
  if (opt?.centerId) return '中心 ID（示例 ' + opt.centerId + '，留空即用它）'
  const count = nodeCountOf(catalogStats.value, centerType.value)
  if (count === 0) return '中心 ID（当前类型图上还没有节点）'
  return '中心 ID（必填，填图上已有的编号）'
})
const depth = ref(1)

/* 浮层禁区：图分析面板与底部工具条会压住图谱标签。
 * 用 ref 存矩形，resize / 滚动后重算；标签避让据此绕开。
 * 只登记「真正会盖住画布」的浮层，右上角的元信息不算——
 * 它在画布外，不该影响标签分布。 */
const sideEl = ref(null)
const blockedRects = ref([])
function refreshBlocked() {
  const el = sideEl.value
  if (!el) { blockedRects.value = []; return }
  const r = el.getBoundingClientRect()
  blockedRects.value = r.width ? [{ left: r.left, right: r.right, top: r.top, bottom: r.bottom }] : []
}
const graphData = ref({ nodes: [], edges: [], stats: {} })
/* 星图数据 = 图数据 + 当前场景的实体类型顺序。
 * 布局与配色都按这份顺序分区：静态六类只覆盖校园域，企业/医院场景的
 * Employee、Department、Project、Patient、Doctor 会被挤进同一档、同一色。
 * 类型清单来自 /scene/current，与下拉、详情浮层同一口径。 */
const sceneTypes = computed(() => entityOptions.value.map((o) => o.value).filter(Boolean))
const starData = computed(() => ({ ...graphData.value, types: sceneTypes.value }))
// 详情浮层的邻居色点与星图同源，否则同一节点在两处显示两种颜色
const typeColors = computed(() => graphTypeColors(sceneTypes.value))
const tags = ref({})
const rank = ref([])
const communities = ref([])
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const limitHint = ref('')
const detail = ref(null)
const tab = ref('publish')

// 四段 Tab 的顺序就是业务发生顺序：先发布，再看人选，再交接，最后评价
const TABS = [
  { key: 'publish', label: '发布' },
  { key: 'match', label: '候选' },
  { key: 'accept', label: '闭环' },
  { key: 'review', label: '评价' }
]

/* 接单闭环是校园场景自带的业务包（campus.json 里 compose 了 service-dispatch）。
 * 企业/医院没有任务实体，把这组 Tab 挂到处方、患者节点上，会让人以为这些节点也能发布接单。
 * 场景信息没取到时按默认的校园场景处理：宁可校园多显示，也不该把真功能藏掉。 */
const campusScene = computed(() => !sceneUi.sceneId.value || sceneUi.sceneId.value === 'campus')

/* 接单操作只有任务与接单者两类节点用得上。类型清单优先取当前场景的实体配置，
 * 配置里没有接单包时退回图谱的历史标签。 */
const ORDER_NODE_LABELS = ['Task', 'Worker']
const orderNodeLabels = computed(() => {
  const fromConfig = [
    graphLabelOf(entityOptions.value, 'task'),
    graphLabelOf(entityOptions.value, 'worker')
  ].filter(Boolean)
  return fromConfig.length ? fromConfig : ORDER_NODE_LABELS
})
const canUseOrderTabs = computed(
  () => campusScene.value && orderNodeLabels.value.includes(detail.value?.label)
)

/* 历史标签兜底：只在场景配置里查不到该类型时使用。
 * 主口径来自当前场景的实体清单（typeLabelMap），否则切到企业/医院场景后
 * 详情浮层只会显示 Employee/Patient 这类英文标签。 */
const LEGACY_TYPE_LABEL = { Student: '学生', Course: '课程', Club: '社团', Dept: '学院', Teacher: '教师', Dorm: '宿舍', Task: '任务', Worker: '接单者' }
const typeLabelOf = computed(() => typeLabelMap(entityOptions.value, LEGACY_TYPE_LABEL))
const typeLabel = (label) => typeLabelOf.value[label] || label
/* 「学生」这一类的判定：以场景配置里 key=student 的标签为准，
 * 配置没来时退回历史标签 Student。不要拿 'STUDENT' 去比——
 * 图上的标签是 Student，比法写错会让标签区块永远不刷新。 */
function isStudentLabel(label) {
  const fromConfig = graphLabelOf(entityOptions.value, 'student')
  return fromConfig ? label === fromConfig : label === 'Student'
}
/* 属性中文名走共用模块（utils/propLabels.js）：三个场景的图谱页共用一份，
 * 避免各页各补各的、漏了就是一处英文一处中文。 */
const propLabel = (k) => PROP_LABEL[k] || k

// 时间轴：开关打开时才按天数换算查询时刻，0 表示当前图
const asOfOn = ref(false)
const asOfDaysAgo = ref(0)
const asOfApplied = ref(null)
const asOfDay = computed(() => dayjs().subtract(asOfDaysAgo.value, 'day').format('YYYY-MM-DD'))
const asOfHint = computed(() =>
  asOfOn.value ? '按该日期的有效边过滤' : '读取实时关系数据'
)

/* 回放：从一年前推到今天，看关系网怎么长出来。
 *
 * 为什么要有播放而不是只给滑块：滑块只能一格格拖，
 * 很难看出「这个人的圈子是哪几个月扩起来的」。
 * 播一遍能看出增长集中在哪段，这是时间轴真正的用处。
 */
const playing = ref(false)
let playTimer = null

function togglePlay() {
  if (playing.value) {
    stopPlay()
    return
  }
  // 从最老一天开始推：直接在当前位置续播会让人不知道播到哪了
  if (asOfDaysAgo.value < 30) asOfDaysAgo.value = 365
  playing.value = true
  playTimer = setInterval(() => {
    if (asOfDaysAgo.value <= 5) {
      asOfDaysAgo.value = 0
      stopPlay()
      load()
      return
    }
    // 每次跨 15 天：逐天播太慢，一年要拖 365 次
    asOfDaysAgo.value = Math.max(0, asOfDaysAgo.value - 15)
    load()
  }, 700)
}

function stopPlay() {
  playing.value = false
  if (playTimer) {
    clearInterval(playTimer)
    playTimer = null
  }
}

// 组件卸载时停掉定时器：不停会在页面离开后继续打后端
onUnmounted(stopPlay)

/* 增长对比：一年内新增了多少条关系。
 *
 * 关键：右边那个数必须是「实时图」的边数，不能用当前显示的图。
 * 在历史视图里 graphData 已经是历史数据，拿它减一年前的基线，
 * 算出来的是「历史视图比一年前多几条」，跟「一年来长了多少」是两回事——
 * 拖动滑块这个数还会跟着变，看着像在实时统计，其实是拿错了两端。
 * 所以打开历史视图时单独量一次实时边数，之后固定不变。 */
const baselineEdges = ref(null)
const liveEdges = ref(null)
const growthNote = computed(() => {
  if (!asOfOn.value || baselineEdges.value == null || liveEdges.value == null) return ''
  const diff = liveEdges.value - baselineEdges.value
  if (diff <= 0) return ''
  return `一年内新增 ${diff} 条关系`
})

const matches = ref({ items: [], scorer: '', asOf: '', taskName: '' })
/* 任务 ID 默认留空，由 ensureTaskId() 从图里挑一个真实存在的任务。
 * 原来写死 'TK:9001'：演示例子里根本没有这个编号（图里是 TK:0001..0062），
 * 一进页面就弹「目标不存在：任务 TK:9001 不存在（40002）」，
 * 看起来像接单功能坏了，实际只是默认值指了个不存在的对象。 */
const matchTaskId = ref('')
const matchLoading = ref(false)

const taskView = ref({ nodes: [], edges: [] })
// 当前场景是否认得任务类型：null 表示判不出来（图未就绪/网络异常），此时保持可见，
// 不能因为一次失败就把接单区块藏掉——那会让「后端抖动」看起来像「功能被删」
const sceneTaskCapable = ref(null)
const reputationMap = ref({})

// 接单闭环的写侧状态：以后端 currentTaskStatus 为准，不用图上边的开闭去猜。
// 图上边反映的是关系，状态机反映的是业务进展；两者在取消/重发时会短暂不一致，
// 拿关系去推断状态会给出错误的可操作按钮。
const orderStatus = ref('')
const ordering = ref(false)
const orderError = ref('')
const orderReceipt = ref('')
const publishForm = reactive({ title: '', skillCode: '', budget: '', areaCode: '' })
const publishing = ref(false)
const publishError = ref('')
const publishReceipt = ref('')
const reviewForm = reactive({ workerId: '', stars: 5, punctual: 5, attitude: 5 })
const reviewing = ref(false)
const reviewError = ref('')
const reviewReceipt = ref('')

async function refreshOrderStatus() {
  /* taskId 还没就绪（ensureTaskId 未返回）时直接跳过：空 ID 会拼出
   * /order//status，后端 404→50000「服务内部错误」，看着像图服务挂了。 */
  if (!matchTaskId.value) return
  try {
    const s = await orderApi.status(matchTaskId.value)
    orderStatus.value = s?.status || ''
  } catch {
    // 状态读不到不等于没发布：留着上一次的值，避免界面在"有单/无单"之间闪
  }
}

async function submitPublish() {
  publishError.value = ''
  publishReceipt.value = ''
  const problem = validatePublish(publishForm)
  if (problem) {
    publishError.value = problem
    return
  }
  publishing.value = true
  try {
    const taskId = newTaskId()
    const res = await orderApi.publish({
      taskId,
      requesterId: currentUserId(),
      skillCode: publishForm.skillCode.trim(),
      budget: Number(publishForm.budget),
      areaCode: publishForm.areaCode.trim(),
      lng: 116.3975,
      lat: 39.9087
    })
    matchTaskId.value = taskId
    orderStatus.value = res?.status || 'published'
    publishReceipt.value = res?.duplicate
      ? '这条任务已经在图上了，没有重复写入'
      : '已发布，编号自动生成'
    publishForm.title = ''
    publishForm.skillCode = ''
    publishForm.budget = ''
    publishForm.areaCode = ''
    await loadTaskView()
    await loadMatchesOnly()
  } catch (err) {
    publishError.value = orderErrorText(err, '发布没成功')
  } finally {
    publishing.value = false
  }
}

async function confirmAccept() {
  orderError.value = ''
  orderReceipt.value = ''
  try {
    await ElMessageBox.confirm(
      '接单记录与你的姓名会出现在这张任务卡上，之后可以在闭环里标记完成。',
      '接下此单',
      { confirmButtonText: '接下此单', cancelButtonText: '再想想', type: 'info' }
    )
  } catch {
    return
  }
  ordering.value = true
  try {
    const res = await orderApi.accept({ taskId: matchTaskId.value, workerId: currentUserId(), quotePrice: 0 })
    orderStatus.value = res?.status || 'accepted'
    orderReceipt.value = '已接单，履约后记得标记完成'
    await loadTaskView()
  } catch (err) {
    orderError.value = orderErrorText(err, '接单没成功')
  } finally {
    ordering.value = false
  }
}

async function submitComplete() {
  orderError.value = ''
  orderReceipt.value = ''
  ordering.value = true
  try {
    const res = await orderApi.complete({
      taskId: matchTaskId.value,
      workerId: currentUserId(),
      costSeconds: 600
    })
    orderStatus.value = res?.status || 'completed'
    orderReceipt.value = '已标记完成，可以去评价'
    await loadTaskView()
  } catch (err) {
    orderError.value = orderErrorText(err, '标记完成没成功')
  } finally {
    ordering.value = false
  }
}

async function submitReview() {
  reviewError.value = ''
  reviewReceipt.value = ''
  const problem = validateScore(reviewForm.stars, '星级') || validateScore(reviewForm.punctual, '准时') ||
    validateScore(reviewForm.attitude, '态度') || (reviewForm.workerId.trim() ? '' : '填写接单者编号')
  if (problem) {
    reviewError.value = problem
    return
  }
  reviewing.value = true
  try {
    await orderApi.review({
      taskId: matchTaskId.value,
      reviewerRole: 'requester',
      reviewerId: currentUserId(),
      workerId: reviewForm.workerId.trim(),
      stars: reviewForm.stars,
      punctual: reviewForm.punctual,
      attitude: reviewForm.attitude
    })
    reviewReceipt.value = '评价已记录'
  } catch (err) {
    reviewError.value = orderErrorText(err, '评价没提交上')
  } finally {
    reviewing.value = false
  }
}

const acceptStage = computed(() => acceptStageOf(taskView.value.edges, matchTaskId.value))
const acceptCount = computed(() => acceptCountOf(taskView.value.edges, matchTaskId.value))
const acceptAt = computed(() => acceptAtOf(taskView.value.edges, matchTaskId.value))
const acceptedWorkerName = computed(() => {
  const ids = ongoingAcceptWorkers(taskView.value.edges, matchTaskId.value)
  if (!ids.length) return '-'
  const node = taskView.value.nodes.find((n) => n.id === ids[0])
  return node?.name || ids[0]
})

const neighbors = computed(() => {
  if (!detail.value) return []
  const id = detail.value.id
  const ids = new Set()
  for (const e of graphData.value?.edges || []) {
    if (e.source === id) ids.add(e.target)
    if (e.target === id) ids.add(e.source)
  }
  return (graphData.value?.nodes || []).filter((n) => ids.has(n.id))
})

function setDepth(d) {
  depth.value = d
  load()
}

// 中心节点解析：显式配置 > 本人档案学号 > 可见范围内第一个学生 > 留空由用户手填
async function resolveCenter() {
  const configured = import.meta.env.VITE_GRAPH_CENTER_ID
  if (configured) return String(configured)

  if (user.roles.includes('STUDENT')) {
    try {
      const me = await userApi.me()
      if (me?.studentId) return String(me.studentId)
    } catch {
      /* 档案读不到时继续往下找 */
    }
  }

  // 教师/辅导员/管理员没有自己的学号，取自己数据范围内能看到的第一个学生
  try {
    const page = await userApi.students({ page: 1, size: 1 })
    const first = page?.records?.[0]?.studentId
    if (first) return String(first)
  } catch {
    /* 没有可见学生时留空，由界面提示手填 */
  }
  return ''
}

/* 中心 ID 由当前选中的实体类型决定。
 * 配置带来的示例值优先；没有示例时，本人档案只适用于学生标签，其它类型留给用户手填。 */
async function onCenterTypeChange() {
  const opt = entityOptions.value.find((o) => o.value === centerType.value)
  if (opt?.centerId) {
    centerId.value = opt.centerId
  } else if (nodeCountOf(catalogStats.value, centerType.value) !== 0) {
    /* 本人档案只对「学生」这一类实体成立：企业员工与医院患者没有学号，
     * 套用同一个解析会把错误的学生编号填进中心节点。 */
    centerId.value = isStudentLabel(centerType.value) ? await resolveCenter() : ''
  } else {
    centerId.value = ''
  }
  load()
}

/* 统计读不到时返回空串，由下拉统一标注「数据未知」。
     * 不能写「暂无数据」：那是查到了等于 0 的结论，与没查到不是一回事。 */
/**
 * 属性值展示格式。
 *
 * <p>原来一律 toFixed(4)，把「社团人数」显示成 13.0000、「不及格门数」显示成
 * 2.0000 —— 人数/次数/门数这类计量值不可能带小数，四个人看就知道是界面没处理，
 * 而不是数据有问题。
 *
 * <p>规则：整数原样输出；小数最多保留 4 位并去掉末尾的 0
 * （0.001771 → 0.0018、7.2100 → 7.21、3.05 → 3.05）。
 * 不做四舍五入到整数：那会把 3.05 的 GPA 显示成 3，反而丢精度。
 */
function formatAttr(v) {
  if (typeof v !== 'number' || !Number.isFinite(v)) return v
  if (Number.isInteger(v)) return String(v)
  /* 极小的分数（PageRank 常见 0.0017）四舍五入到 4 位会变成 0.0018 甚至 0.0000。
   * 这里保留 4 位有效数字而不是 4 位小数：0.001771 → 0.001771 的近似值，
   * 先按数量级放大再缩回，避免「同一屏里三个课程都显示 0.0000」，
   * 也避免用科学计数法（1.77e-3）——那是日志的写法，不是界面的写法。 */
  const abs = Math.abs(v)
  if (abs > 0 && abs < 0.001) return v.toPrecision(3)
  return String(Number(v.toFixed(4)))
}

function nodeStatsHint(type) {
  const count = nodeCountOf(catalogStats.value, type)
  return count == null ? '' : count + ' 个节点'
}

/* 下拉与数据标注都来自配置，不用 sceneId 判场景。
 * 实体清单取不到时明确告诉用户「配置没来」，而不是留一个空下拉让人以为场景没有类型。 */
async function loadEntityOptions() {
  try {
    const model = await sceneApi.sceneEntityTypes()
    entityOptions.value = parseEntityOptions(model)
    entityLoadError.value = entityOptions.value.length ? '' : '节点类型配置是空的，检查场景包里的实体类型定义。'
  } catch (err) {
    entityOptions.value = []
    entityLoadError.value = (err?.userMessage || '节点类型配置读取失败') + '；可手输实体标签查询。'
  }
  if (entityOptions.value.length && !entityOptions.value.some((o) => o.value === centerType.value)) {
    centerType.value = entityOptions.value[0].value
    await onCenterTypeChange()
  }
}

async function loadCatalogStats() {
  try {
    catalogStats.value = await graphApi.nodeCatalogStats()
  } catch {
    // 标注是辅助信息：读不到只不显示「有数据」，不影响查询本身
    catalogStats.value = null
  }
}

async function load() {
  if (Number(depth.value) > 2) {
    depth.value = 2
    limitHint.value = '关系查询最多两层，已自动收敛到两层。'
  } else {
    limitHint.value = ''
  }
  if (!centerType.value) {
    limitHint.value = entityLoadError.value || '当前场景没有可用的节点类型，先确认场景配置。'
    return
  }
  if (!centerId.value) {
    limitHint.value = '还没有可展示的中心节点，请在上方填写 ' + (entityOptions.value.find((o) => o.value === centerType.value)?.label || '中心 ID') + ' 的编号后查询。'
    return
  }
  loading.value = true
  loadError.value = ''
  limitHint.value = ''
  try {
    const asOf = asOfOn.value && asOfDaysAgo.value > 0 ? dayjs().subtract(asOfDaysAgo.value, 'day').toISOString() : ''
    const g = await graphApi.graph({ centerType: centerType.value, centerId: centerId.value, depth: depth.value, limit: 200, asOf })
    graphData.value = g || { nodes: [], edges: [], stats: {} }
    asOfApplied.value = g?.stats?.asOfApplied ?? null
    dataAsOf.value = asOf ? asOfDay.value + ' 23:59:59' : dayjs().format('YYYY-MM-DD HH:mm')
    detail.value = null
    if (isStudentLabel(centerType.value)) {
      tags.value = (await graphApi.studentTags(centerId.value)) || {}
    }
  } catch (err) {
    if (err?.code) console.warn('[graph] 查询失败 code=' + err.code)
    // 画布失败是区块级错误：就地给结论与重试，不弹 toast（§4.7）。
    // 「数据还没准备好」是正常等待，与真的失败分开写。
    if (err?.code === CODE.PORTRAIT_NOT_READY) {
      limitHint.value = '关系数据还没准备好，等这一轮图计算跑完再刷新。'
    } else if (err?.code === CODE.TYPE_NOT_IN_CATALOG) {
      loadError.value = err?.message || '当前场景不支持这个节点类型，换一个类型再查。'
    } else if (err?.code === CODE.PARAM_INVALID) {
      loadError.value = '查询条件不合法，检查中心节点与跳数后再试。'
    } else {
      loadError.value = err?.userMessage || '关系没能查出来，请稍后重试。'
    }
  } finally {
    loading.value = false
  }
}

/* 开关时间轴。
 *
 * 之前这里只判断不翻转：asOfOn 全程停在 false，
 * 点按钮既不出日期也不发带 asOf 的请求，整个时间轴是死的。
 * 修的时候顺手把「关掉就复位」也补上，否则下次打开还停在很久以前，
 * 用户会以为图本来就那么小。
 */
function onAsOfToggle() {
  asOfOn.value = !asOfOn.value
  if (!asOfOn.value) {
    asOfDaysAgo.value = 0
    stopPlay()
  }
  load()
  loadTaskView()
  // 打开历史视图时顺手量一次一年前的边数，作为增长对比的基线
  if (asOfOn.value) sampleBaseline()
}

/* 量一年前的边数。只量一次、失败就不显示对比——
 * 对比数字算不出来时不显示，比显示一个错的差值好。 */
async function sampleBaseline() {
  if (baselineEdges.value != null && liveEdges.value != null) return
  try {
    const base = { centerType: centerType.value, centerId: centerId.value, depth: 1, limit: 200 }
    const [old, live] = await Promise.all([
      graphApi.graph({ ...base, asOf: dayjs().subtract(365, 'day').toISOString() }),
      graphApi.graph(base),
    ])
    baselineEdges.value = old?.stats?.edgeCount ?? 0
    liveEdges.value = live?.stats?.edgeCount ?? 0
  } catch {
    // 量不出来就不显示对比：显示一个错的差值比不显示更糟
    baselineEdges.value = null
    liveEdges.value = null
  }
}

function onAsOfChange() {
  if (!asOfOn.value) return
  load()
  loadTaskView()
}

/* 图里没有指定任务时，从当前任务视图里挑第一个可用编号。
 * 只在用户没填过、且当前值确实不存在时才改，避免覆盖用户手输的 ID。 */
async function ensureTaskId() {
  if (matchTaskId.value) return
  try {
    const res = await graphApi.graph({ centerType: 'TASK', depth: 1, limit: 1 })
    const node = (res?.nodes || []).find((n) => n && n.id)
    if (node) {
      matchTaskId.value = String(node.id)
      return
    }
  } catch {
    /* 图未就绪或当前场景不支持 TASK 类型时保持空：
     * 兜底写死 TK:0001 在企业/医院场景必然 40001（那些场景没有 Task 实体），
     * 空值让接单区块走「当前场景没有任务类型」的如实提示。 */
    matchTaskId.value = ''
    return
  }
  matchTaskId.value = ''
}

async function loadMatch() {
  await ensureTaskId()
  if (!matchTaskId.value) return
  matchLoading.value = true
  try {
    await Promise.all([loadTaskView(), loadMatchesOnly()])
    await loadReputations()
  } finally {
    matchLoading.value = false
  }
}

async function loadTaskView() {
  if (!matchTaskId.value) return
  try {
    const g = await graphApi.graph({
      centerType: 'TASK',
      centerId: matchTaskId.value,
      depth: 1,
      limit: 200,
      asOf: asOfOn.value && asOfDaysAgo.value > 0 ? dayjs().subtract(asOfDaysAgo.value, 'day').toISOString() : ''
    })
    taskView.value = g || { nodes: [], edges: [] }
    sceneTaskCapable.value = true
  } catch (err) {
    // 查不到任务时清空：留着上一次的任务数据比空着更容易误判
    taskView.value = { nodes: [], edges: [] }
    sceneTaskCapable.value = resolveSceneCapability({ ok: false, error: err })
    /* 不再弹全局 ElMessage。
     * 「当前场景没有任务类型」是一件**稳定的页面属性**，不是一次操作的结果：
     * 页面上已经有一条常驻说明（.g-scene-note）讲同一件事，再弹一次全局提示，
     * 用户看到的是「进页面就冒出一条消息」，与真正报错混在一起分不清。
     * 探针请求本身也会在开发者工具里留下一条 40001，那条是探针的设计使然，
     * 界面上不该重复放大它。 */
  }
}

async function loadMatchesOnly() {
  try {
    matches.value = (await graphApi.bilateralMatch(matchTaskId.value, 8)) || { items: [], scorer: '', asOf: '', taskName: '' }
  } catch (err) {
    if (err?.code === CODE.PORTRAIT_NOT_READY) ElMessage.warning('关系数据未就绪，暂时没有可匹配的接单者')
    else if (err?.code === CODE.STUDENT_NOT_FOUND) ElMessage.warning('任务不存在，换个任务 ID 试试')
    else ElMessage.error(err?.userMessage || '匹配失败')
    matches.value = { items: [], scorer: '', asOf: '', taskName: '' }
  }
}

async function loadReputations() {
  const items = matches.value.items || []
  const entries = await Promise.all(
    items.map(async (m) => {
      try {
        return [m.workerId, reputationViewOf(await graphApi.reputationOne(m.workerId))]
      } catch {
        return [m.workerId, reputationViewOf(null)]
      }
    })
  )
  reputationMap.value = Object.fromEntries(entries)
}

function onNodeClick(node) {
  detail.value = node
  if (node?.id && isStudentLabel(node.label)) {
    // 编号前缀取自场景配置的 idPrefix 习惯（S:20210001），不是图上标签
    const sid = String(node.id).replace(/^S:/, '')
    graphApi.studentTags(sid).then((t) => (tags.value = t || {})).catch(() => {})
  }
  // 详情浮层落位：单元素 200ms 淡入，不用位移——画布本身已经在动，
  // 浮层再滑一次会让「哪个在动」变得分不清（规范 §5.3 单一编排者）
  nextTick(() => {
    const el = document.querySelector('.g-detail')
    if (el) fadeIn(el, { duration: 200, y: 0 })
  })
}

function focusNode(id) {
  const node = (graphData.value?.nodes || []).find((n) => n.id === id)
  if (node) detail.value = node
}

// 场景能力探测：进页面就问一次「本场景认不认任务类型」，而不是等用户点开某个节点才知道。
// 用最小查询（depth=1、limit=1）：判定只依赖后端的一个错误码，不需要真实任务数据。
async function probeSceneTaskCapability() {
  // silent：这次请求是探测，失败是预期结果，不该弹全局错误
  const res = await settleSection(() =>
    graphApi.graph({ centerType: 'TASK', centerId: 'TK:1', depth: 1, limit: 1, silent: true })
  )
  sceneTaskCapable.value = resolveSceneCapability(res)
}

onMounted(async () => {
  await loadEntityOptions()
  await Promise.all([load(), loadCatalogStats(), probeSceneTaskCapability()])
  /* 接单相关请求只在场景支持任务类型时才发。
   * 早先这里无条件调 loadMatch()/refreshOrderStatus()，在 campus 场景下
   * 每次进图谱页都会打三条「当前场景不支持 Task 类型」的 40001 错误，
   * 界面上叠成一片红色提示——用户看到的是「系统到处报错」，
   * 而实际情况是「本场景本来就没有接单能力」。不该做的请求不发，比发了再解释更好。 */
  if (sceneTaskCapable.value === true) {
    loadMatch()
    refreshOrderStatus()
  }
  try {
    // 课程排行只在有课程实体的场景里取：没有这门实体时接口只会报「类型不存在」
    rank.value = hasCourseEntity.value ? (await graphApi.courseRank(10)) || [] : []
    communities.value = (await graphApi.communities()) || []
  } catch {
    /* 辅助数据失败不阻断主图 */
  }
  // 首屏唯一一处编排：三块浮层按 40ms 步长落位（规范 §5.7 每屏 ≤3 个入场元素）。
  // 画布本身不动——星图的相机缓动由星图组件自己按 --dur-4 承担，同屏不能有第二条编排链。
  if (rootEl.value) {
    enterStagger(rootEl.value, { selector: '.g-query, .g-meta, .g-side' })
  }
  /* 浮层禁区：等布局稳定后再量一次，并跟随窗口尺寸变化。
   * 面板位置会随视口与侧栏折叠变化，只在挂载时量一次会漏。 */
  await nextTick()
  refreshBlocked()
  window.addEventListener('resize', refreshBlocked)
})

onUnmounted(() => {
  window.removeEventListener('resize', refreshBlocked)
})
</script>

<style scoped>
/* 沉浸页：画布铺满主区，浮层压在上面 */
.graph-page {
  position: relative;
  /* 父级主区是 flex 列时按剩余空间铺满，横幅出现时自动少掉横幅高度；
     下方视口算式只是 :has 不可用时的退路，两者在无横幅时结果一致。 */
  flex: 1 1 auto;
  height: calc(100vh - 96px);
  min-height: 520px;
  background: var(--void-950);
  border-radius: var(--r-md);
  overflow: hidden;
}
.g-canvas {
  position: absolute;
  inset: 0;
  border-radius: 0;
}
.d-form-input {
  flex: 1;
  min-width: 0;
}
.d-btn-wide {
  width: 100%;
  margin-top: 8px;
}
.d-note-warn {
  color: var(--warn);
}
.d-score-row {
  display: flex;
  align-items: center;
  gap: 4px;
  margin: 8px 0;
}
.d-star {
  padding: 0 2px;
  border: none;
  background: transparent;
  /* 星标未选中态仍是可点击控件：图形对比度需 3:1，2.61:1 不达标（§2.2） */
  color: var(--ink-500);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
  transition: color var(--dur-1) var(--ease-out);
}
.d-star.on {
  color: var(--accent);
}
.g-scene-note {
  position: absolute;
  top: 72px;
  left: 16px;
  z-index: var(--z-popper);
  max-width: 420px;
  margin: 0;
  padding: 8px 12px;
  font-size: 12px;
  line-height: 18px;
  /* 场景提示是可读文字（深色浮层上尤甚），不按占位处理（§2.2） */
  color: var(--ink-500);
  background: rgba(17, 21, 29, 0.86);
  border: var(--line-glow);
  border-radius: var(--r-full);
  backdrop-filter: blur(8px);
}

/* ===== 左上查询浮层 ===== */
.g-query {
  position: absolute;
  top: 16px;
  left: 16px;
  z-index: var(--z-popper);
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px;
  background: rgba(17, 21, 29, 0.86);
  border: var(--line-glow);
  border-radius: var(--r-full);
  backdrop-filter: blur(8px);
}
.q-type {
  width: 104px;
}
.q-id {
  width: 140px;
}
.q-depth {
  display: flex;
  padding: 2px;
  background: var(--void-900);
  border-radius: var(--r-full);
}
.depth-btn {
  border: none;
  background: transparent;
  color: var(--snow-3);
  font-size: 12px;
  line-height: 18px;
  padding: 2px 8px;
  border-radius: var(--r-full);
  cursor: pointer;
  transition: color var(--dur-1) var(--ease-out), background-color var(--dur-1) var(--ease-out);
}
.depth-btn.on {
  background: var(--void-700);
  color: var(--snow-1);
}
.q-go {
  border: none;
  background: var(--accent);
  color: var(--on-accent);
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-full);
  cursor: pointer;
}
.q-go:disabled {
  opacity: 0.6;
  cursor: default;
}

/* ===== 时间轴 ===== */
.g-asof {
  position: absolute;
  top: 64px;
  left: 16px;
  z-index: var(--z-popper);
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 12px;
  background: rgba(17, 21, 29, 0.82);
  border: var(--line-glow);
  border-radius: var(--r-full);
  backdrop-filter: blur(8px);
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
}
.asof-toggle {
  border: none;
  background: transparent;
  color: var(--snow-3);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
  transition: color var(--dur-1) var(--ease-out);
}
.asof-toggle.on {
  color: var(--glow);
}
.asof-slider {
  width: 140px;
  accent-color: var(--glow);
}
.asof-play {
  padding: 0 12px;
  height: 24px;
  line-height: 22px;
  border: 1px solid var(--line);
  border-radius: 4px;
  background: transparent;
  color: var(--ink-700);
  font-size: 12px;
  cursor: pointer;
  transition: border-color 160ms ease, color 160ms ease;
}

.asof-play:hover {
  border-color: var(--ink-400);
  color: var(--ink-900);
}

.asof-play.on {
  border-color: var(--ink-900);
  color: var(--ink-900);
  font-weight: 600;
}

.asof-day {
  color: var(--snow-2);
  font-variant-numeric: tabular-nums;
}
.asof-warn {
  color: var(--warn);
}

/* ===== 右上元信息 ===== */
.g-meta {
  position: absolute;
  top: 16px;
  right: 16px;
  z-index: var(--z-popper);
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
  /* micro：数据截至与节点计数角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--snow-3);
  pointer-events: none;
}
.meta-history {
  color: var(--warn);
}

.g-hint {
  position: absolute;
  top: 100px;
  left: 16px;
  z-index: var(--z-popper);
  max-width: 420px;
  padding: 8px 12px;
  background: rgba(17, 21, 29, 0.9);
  border-left: 2px solid var(--warn);
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-2);
}
/* 错误态用危险色竖线，与提示的 warn 竖线区分开：一个是「注意」，一个是「没成」 */
.g-error {
  border-left-color: var(--danger);
}
.g-loading {
  border-left-color: var(--glow);
  color: var(--snow-3);
}
.g-retry {
  margin-left: 8px;
  border: none;
  background: transparent;
  color: var(--glow);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
  text-decoration: underline;
  text-underline-offset: 2px;
}

/* ===== 右浮层：节点详情 ===== */
.g-detail {
  position: absolute;
  top: 16px;
  right: 16px;
  bottom: 16px;
  z-index: var(--z-layer);
  width: 360px;
  overflow-y: auto;
  padding: 16px;
  background: var(--void-800);
  border: var(--line-glow);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-void);
}
.d-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}
.d-name {
  margin: 0;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--snow-1);
}
.d-close {
  border: none;
  background: transparent;
  color: var(--snow-3);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
  transition: color var(--dur-1) var(--ease-out);
}
.d-close:hover {
  color: var(--snow-1);
}
.d-type {
  margin: 4px 0 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
  display: flex;
  gap: 8px;
}
.d-id {
  font-family: var(--font-mono);
}
.d-kv {
  display: grid;
  grid-template-columns: 88px 1fr;
  gap: 4px 8px;
  margin: 0 0 16px;
  font-size: 12px;
  line-height: 18px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--void-700);
}
.d-kv dt {
  color: var(--snow-3);
}
.d-kv dd {
  margin: 0;
  color: var(--snow-1);
  font-variant-numeric: tabular-nums;
}
.d-group {
  margin-bottom: 16px;
}
.d-group-title {
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
  margin-bottom: 8px;
}
.d-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.d-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
  border-bottom: 1px solid var(--void-700);
  cursor: pointer;
  font-size: 12px;
  line-height: 18px;
}
.d-row:last-child {
  border-bottom: none;
}
.d-row:hover {
  background: rgba(42, 49, 64, 0.4);
}
.d-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: 0 0 6px;
}
.d-row-name {
  flex: 1;
  min-width: 0;
  color: var(--snow-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.d-row-type {
  font-size: 12px;
  color: var(--snow-3);
}
.d-empty {
  padding: 12px 0;
  font-size: 12px;
  color: var(--snow-3);
  text-align: center;
}
.d-tabs {
  display: flex;
  gap: 4px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--void-700);
  margin-bottom: 12px;
}
.d-tab {
  border: none;
  background: transparent;
  color: var(--snow-3);
  font-size: 12px;
  line-height: 18px;
  padding: 4px 12px;
  border-radius: var(--r-full);
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.d-tab.on {
  background: var(--void-700);
  color: var(--snow-1);
}
.d-inline {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.d-btn {
  border: 1px solid var(--void-600);
  background: transparent;
  color: var(--snow-2);
  font-size: 12px;
  padding: 4px 12px;
  border-radius: var(--r-sm);
  cursor: pointer;
  white-space: nowrap;
  transition: border-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.d-note {
  margin: 0 0 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
}
.d-match {
  padding: 8px 0;
  border-bottom: 1px solid var(--void-700);
}
.d-match:last-child {
  border-bottom: none;
}
.d-match-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}
.d-score {
  font-size: 15px;
  font-weight: 600;
  color: var(--glow);
}
.d-bars {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
}
.bar-label {
  width: 48px;
  flex: 0 0 48px;
  font-size: 12px;
  color: var(--snow-3);
}
.bar {
  flex: 1;
  height: 2px;
  background: var(--void-700);
  border-radius: var(--r-full);
  overflow: hidden;
}
.bar-fill {
  display: block;
  height: 100%;
  background: var(--glow);
  border-radius: var(--r-full);
  opacity: 0.8;
}
.bar-fill.alt {
  background: var(--ok);
}
.bar-val {
  width: 24px;
  text-align: right;
  font-size: 12px;
  color: var(--snow-3);
}
.d-dims {
  display: flex;
  gap: 8px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--snow-3);
}
.d-reasons {
  margin: 4px 0 0;
  padding-left: 16px;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
}
.d-stage {
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-1);
}
.stage-success {
  color: var(--ok);
}
.stage-warning {
  color: var(--warn);
}
.stage-info {
  color: var(--snow-2);
}

/* ===== 左下：图分析摘要 ===== */
.g-side {
  position: absolute;
  left: 16px;
  bottom: 16px;
  z-index: var(--z-popper);
  width: 220px;
  padding: 12px;
  background: rgba(17, 21, 29, 0.86);
  border: var(--line-glow);
  border-radius: var(--r-md);
  backdrop-filter: blur(8px);
}
.side-title {
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
  margin: 8px 0 4px;
}
.side-title:first-child {
  margin-top: 0;
}
.side-kv {
  display: grid;
  grid-template-columns: 56px 1fr;
  gap: 4px 8px;
  margin: 0;
  font-size: 12px;
  line-height: 18px;
}
.side-kv dt {
  color: var(--snow-3);
}
.side-kv dd {
  margin: 0;
  color: var(--snow-1);
}
.side-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.side-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  line-height: 18px;
  padding: 2px 0;
}
.side-no {
  width: 16px;
  color: var(--snow-3);
}
.side-name {
  flex: 1;
  min-width: 0;
  color: var(--snow-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.side-val {
  color: var(--snow-3);
}
.side-empty {
  font-size: 12px;
  color: var(--snow-3);
  padding: 2px 0;
}

/* 详情浮层进出：入 200ms / 出 150ms，退出快于入场（§5.2） */
.slide-enter-active {
  transition: opacity var(--dur-2) var(--ease-out), transform var(--dur-2) var(--ease-out);
}
.slide-leave-active {
  transition: opacity 150ms var(--ease-out), transform 150ms var(--ease-out);
}
.slide-enter-from,
.slide-leave-to {
  opacity: 0;
  transform: translateX(8px);
}

@media (max-width: 1199px) {
  .graph-page {
    /* 交给 flex 分配；写死高度会与父级的剩余空间打架 */
    height: auto;
  }
  .g-side {
    display: none;
  }
  .g-detail {
    width: 320px;
  }
}
@media (max-width: 767px) {
  .graph-page {
    /* 不按视口算：移动端有地址栏收放，还有演示横幅占掉文档流。
       按视口算的溢出量正好等于横幅高度，底部工具条因此出视口。 */
    height: auto;
    /* 桌面的 520px 下限在手机上撑破可用空间：横幅展开时主区只剩 496px，
       下限会把内容顶出视口。这里交给 flex 分配，实际高度由剩余空间决定。 */
    min-height: 0;
  }
  .g-query {
    right: 16px;
    flex-wrap: wrap;
    border-radius: var(--r-md);
  }
  /* 时间轴不再钉在容器底部：底部区已被 .sm-tools 占用，且页面高度按视口算，
     横幅出现时任何"贴底"的绝对定位都会被推出可视区。
     改为贴查询条下方，位置由内容流决定，不受横幅高度影响。 */
  .g-asof {
    top: 84px;
    bottom: auto;
    left: 16px;
    right: 16px;
  }
  /* 元信息从右上移到下方：换行后的查询条会占两行，
     右上角正好压在第二行的跳数按钮上（t51 实测重叠 132x34）。 */
  .g-meta {
    top: auto;
    bottom: 12px;
    left: 16px;
    right: auto;
    flex-direction: row;
    gap: 12px;
  }
  .g-detail {
    left: 16px;
    right: 16px;
    width: auto;
    top: auto;
    height: 52%;
  }
}
</style>
