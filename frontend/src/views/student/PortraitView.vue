<template>
  <div ref="rootEl" class="portrait page">
    <!-- 无权限 / 无档案：给明确说明，不发注定失败的查询（§4.8 区块级） -->
    <div v-if="notStudent" class="state-block">
      <h1 class="state-title">当前账号没有个人画像</h1>
      <p class="state-desc">画像按学生档案生成。管理员、教师与辅导员的账号不对应学生，所以这里没有可展示的画像。</p>
      <p class="state-desc">要看某个学生的画像，请到学生管理里搜索并打开他的档案。</p>
      <div class="state-actions">
        <el-button @click="$router.push('/admin/students')">去学生管理</el-button>
      </div>
    </div>

    <!-- 加载态：骨架的形状是真实档案的几何简化（§4.6） -->
    <div v-else-if="loading" class="portrait-skeleton">
      <div class="skeleton-head">
        <span class="skeleton-line w-40"></span>
        <span class="skeleton-line w-24"></span>
      </div>
      <div class="skeleton-row" v-for="n in 4" :key="n">
        <span class="skeleton-line w-16"></span>
        <span class="skeleton-line w-32"></span>
      </div>
    </div>

    <!-- 错误态：发生了什么 + 现在能做什么 -->
    <div v-else-if="loadError" class="state-block">
      <h1 class="state-title">画像没能加载出来</h1>
      <p class="state-desc">{{ loadError }}</p>
      <div class="state-actions">
        <el-button type="primary" @click="load">重新加载</el-button>
      </div>
    </div>

    <template v-else>
      <!-- 档案头：通栏、无卡片包裹，靠字号与留白分层 -->
      <header class="archive-head">
        <div class="archive-left">
          <h1 class="archive-name">
            {{ profile?.name || '-' }}
            <span class="archive-id mono">{{ profile?.studentId || '-' }}</span>
          </h1>
          <p class="archive-meta">
            <span>{{ profile?.deptName || '-' }}</span>
            <span class="sep">/</span>
            <span>{{ profile?.majorName || '-' }}</span>
            <span class="sep">/</span>
            <span>{{ profile?.className || '-' }}</span>
            <span class="sep">/</span>
            <span>{{ profile?.grade || '-' }} 级</span>
          </p>
        </div>

        <div class="archive-right">
          <div class="score">
            <span class="score-num tnum">{{ potential }}</span>
            <span class="score-label">潜力分</span>
          </div>
          <div class="score-arc" aria-hidden="true">
            <!-- 进度条用 scaleX：宽度动画每帧触发布局，与相邻元素一起重排（§5.7） -->
            <span class="score-arc-fill" :style="{ transform: 'scaleX(' + potential / 100 + ')' }"></span>
          </div>
          <div class="score-foot">
            <StatusDot :tone="activityTone" :text="ACTIVITY_LABEL[portrait?.activityLevel] || '活跃度未知'" />
            <AsOfTag :value="portrait?.dataAsOf" freshness="BATCH" hint="画像由每日批处理产出，当天数据次日可见" />
          </div>
        </div>
      </header>

      <!-- 关键指标：单行数字组，hairline 分隔 -->
      <StatStrip class="stat-line" :items="stats" />

      <div class="portrait-grid">
        <ChartCard title="画像分项" :as-of="portrait?.dataAsOf" freshness="BATCH" as-of-hint="五项加权得出潜力分">
          <EChartsBase :option="radarOption" height="280px" :empty="!hasComponents" empty-text="画像分项还没生成" empty-hint="等每日批处理跑完，这里会出现五项得分。" />
        </ChartCard>

        <Panel title="兴趣权重">
          <template #meta>
            <span class="panel-note">按影响程度排序</span>
          </template>
          <DataList :items="tagItems" :indexed="false" empty="还没有足够的兴趣数据" />
        </Panel>

        <Panel title="推荐课程">
          <template #meta>
            <router-link class="more" to="/student/recommend">全部</router-link>
          </template>
          <DataList :items="courseItems" empty="推荐还没生成，稍后刷新即可" />
        </Panel>

        <Panel title="可能认识的同学">
          <template #meta>
            <span class="panel-note">按共同选课与社群重合度</span>
          </template>
          <DataList :items="mateItems" :indexed="false" empty="暂无重合度较高的同学" />
        </Panel>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import Panel from '@/components/Panel.vue'
import ChartCard from '@/components/ChartCard.vue'
import EChartsBase from '@/components/EChartsBase.vue'
import DataList from '@/components/DataList.vue'
import StatStrip from '@/components/StatStrip.vue'
import StatusDot from '@/components/StatusDot.vue'
import AsOfTag from '@/components/AsOfTag.vue'
import { userApi, graphApi } from '@/api'
import { useUserStore } from '@/stores/user'
import { ACTIVITY_LABEL, CODE, CHART_COLOR } from '@/utils/constants'
import { money } from '@/utils/format'
import { countUp, enterStagger } from '@/motion'

/**
 * 我的画像：操作型页面，档案头 + 单行指标 + 两栏面板。
 *
 * 动效（规范 §5.1）：首屏只编排一处 enterStagger（档案头 → 指标行），
 * 面板内容不参与——它们在滚动下方，等用户滚到那里时再动就是噪音。
 * 潜力分走 countUp 一次，之后数据刷新不再重跑（数字永远在跳会让人读不准）。
 */
const user = useUserStore()
const loading = ref(true)
const rootEl = ref(null)
const scoreEl = ref(null)
const profile = ref(null)
// 非学生判定要有两个来源：
//   1. /users/me 成功但返回里没有 studentId（真实后端对管理员会这样返回）
//   2. /users/me 直接抛「学生不存在」，profile 从未赋值（也是管理员/教师的实际路径）
// 只看 profile 是否有 studentId 会漏掉第二种，页面就会退化成满屏占位符 + 一句网络异常。
const noStudentProfile = ref(false)
const portrait = ref(null)
const tags = ref([])
const courses = ref([])
const mates = ref([])
const loadError = ref('')

// 只有学生账号才有个人画像：拿登录主键去查画像，管理员会查到 1 号记录，
// 那不是他的画像，是另一个学生的。没有 studentId 就直接判为非学生。
const studentId = computed(() => profile.value?.studentId || '')
const notStudent = computed(() => noStudentProfile.value || (!!profile.value && !profile.value.studentId))

// 活跃度只用语义色圆点表达：极高/高为正常，中为注意，低为需要关注
const ACTIVITY_TONE = { VERY_HIGH: 'ok', HIGH: 'ok', MEDIUM: 'warn', LOW: 'danger' }
const activityTone = computed(() => ACTIVITY_TONE[portrait.value?.activityLevel] || 'neutral')

const potential = computed(() => Math.round(Number(portrait.value?.potentialScore || 0)))
const hasComponents = computed(() => Object.keys(portrait.value?.components || {}).length > 0)

const stats = computed(() => [
  { label: 'GPA', value: portrait.value?.metrics?.gpa ?? '-' },
  { label: '不及格门数', value: portrait.value?.metrics?.failCourseCount ?? '-' },
  { label: '近 30 天日均消费（元）', value: money(portrait.value?.metrics?.consumeAvg30d) },
  { label: '近 90 天借阅', value: portrait.value?.metrics?.borrowCount90d ?? '-' }
])

const tagItems = computed(() =>
  (tags.value || []).slice(0, 8).map((t) => ({
    key: t.tagName,
    title: t.tagName,
    value: Number(t.weight || 0).toFixed(2),
    weight: Number(t.weight || 0)
  }))
)

const courseItems = computed(() =>
  (courses.value || []).map((c) => ({
    key: c.courseId,
    title: c.courseName,
    sub: c.reason,
    value: Number(c.score || 0).toFixed(2),
    weight: Number(c.score || 0)
  }))
)

const mateItems = computed(() =>
  (mates.value || []).map((m) => ({
    key: m.studentId,
    title: m.name,
    sub: m.reason,
    value: Number(m.similarity || 0).toFixed(2)
  }))
)

const COMPONENT_LABEL = { score: '学业成绩', borrow: '借阅', courseBreadth: '选课广度', club: '社团', honor: '荣誉' }

const radarOption = computed(() => {
  const c = portrait.value?.components || {}
  const keys = ['score', 'borrow', 'courseBreadth', 'club', 'honor']
  return {
    tooltip: {},
    radar: {
      radius: '62%',
      indicator: keys.map((k) => ({ name: COMPONENT_LABEL[k], max: 100 })),
      splitLine: { lineStyle: { color: CHART_COLOR.grid } },
      splitArea: { areaStyle: { color: ['transparent', 'transparent'] } },
      axisLine: { lineStyle: { color: CHART_COLOR.grid } },
      axisName: { color: CHART_COLOR.axis, fontSize: 12 }
    },
    series: [
      {
        type: 'radar',
        data: [
          {
            value: keys.map((k) => Number(c[k] || 0)),
            name: '分项得分',
            areaStyle: { opacity: 0.12, color: CHART_COLOR.primary },
            lineStyle: { color: CHART_COLOR.primary, width: 1.5 },
            itemStyle: { color: CHART_COLOR.primary },
            symbolSize: 4
          }
        ]
      }
    ]
  }
})

async function load() {
  loading.value = true
  noStudentProfile.value = false
  loadError.value = ''
  try {
    /* me() 必须单独先拿：其余四个都以学号为键，没有学号就查不出东西。
     * 但拿到学号之后，那四个请求彼此没有依赖，可以并行。 */
    profile.value = await userApi.me()
    // 非学生账号到此为止：下面的画像、标签、推荐都以学号为键，没有学号就查不出东西
    const sid = profile.value?.studentId
    if (!sid) {
      noStudentProfile.value = true
      return
    }
    /* 四个接口并行拉，不是串行 await。
     * 串行时总耗时是四者之和（实测每个 200–800ms，加起来接近 3 秒），
     * 用户看到的是「画像加载很慢」；并行后取决于最慢的那个。
     * 用 allSettled 而不是 all：任一个失败不该让整页空掉——
     * 标签服务挂了，画像本身与推荐课程仍然是可用的信息。 */
    const [p, t, c, m] = await Promise.allSettled([
      userApi.portrait(sid),
      userApi.tags(sid),
      graphApi.recommendCourses(sid, 5),
      userApi.classmates(5)
    ])
    portrait.value = p.status === 'fulfilled' ? p.value : null
    tags.value = t.status === 'fulfilled' ? (t.value || {}) : {}
    courses.value = c.status === 'fulfilled' ? (c.value || []) : []
    mates.value = m.status === 'fulfilled' ? (m.value || []) : []
    // 画像本体拿不到才算失败：它是这一页的主内容，其余四块都是补充
    if (p.status === 'rejected') {
      throw p.reason
    }
  } catch (err) {
    if (err?.code) console.warn('[portrait] 加载失败 code=' + err.code)
    // 学生不存在（40002）就是「这个账号没有学生档案」，是正常状态而不是故障：
    // 弹「加载失败」会让管理员以为自己点坏了什么
    if (err?.code === CODE.STUDENT_NOT_FOUND) {
      noStudentProfile.value = true
      return
    }
    // 兜底：账号本来就不是学生（角色里没有 STUDENT），无论接口回的是 40002 还是别的失败，
    // 都不该给这个账号看画像。只按 code 判断会漏掉后端换了错误码、或请求在网关层就被挡掉的情况。
    if (!user.roles.includes('STUDENT')) {
      noStudentProfile.value = true
      return
    }
    // 错误就地显示在页面里，不弹 toast：这是整页失败，不是一条非阻断提示
    loadError.value =
      err?.code === CODE.PORTRAIT_NOT_READY
        ? '画像还在生成，等这一轮批处理跑完再刷新即可。'
        : err?.userMessage || '请稍后重试；如果一直失败，把发生时间告诉管理员。'
  } finally {
    loading.value = false
    if (!notStudent.value && !loadError.value) {
      nextTick(() => {
        if (rootEl.value) {
          enterStagger(rootEl.value, { selector: '.archive-head, .stat-line' })
        }
        const num = rootEl.value?.querySelector('.score-num')
        if (num) countUp(num, potential.value, { duration: 480 })
      })
    }
  }
}

onMounted(load)
</script>

<style scoped>
/* 加载骨架：几何简化，不做无限 shimmer */
.portrait-skeleton {
  padding: 24px 0;
}
.skeleton-head {
  display: flex;
  gap: 16px;
  margin-bottom: 24px;
}
.skeleton-row {
  gap: 16px;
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

/* 档案头：无卡片包裹，靠字号、hairline 与留白分层 */
.archive-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 32px;
  flex-wrap: wrap;
  padding-bottom: 24px;
  border-bottom: var(--line-1);
  margin-bottom: 16px;
}
.archive-name {
  margin: 0 0 8px;
  font-size: 20px;
  line-height: 28px;
  font-weight: 600;
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.archive-id {
  font-size: 12px;
  font-weight: 400;
  color: var(--ink-500);
}
.archive-meta {
  margin: 0;
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-500);
}
.archive-meta .sep {
  margin: 0 8px;
  /* 与同级文字保持同一灰度：分隔符夹在可读信息之间（§2.2） */
  color: var(--ink-500);
}

.archive-right {
  min-width: 200px;
  text-align: right;
}
.score {
  display: flex;
  align-items: baseline;
  gap: 8px;
  justify-content: flex-end;
}
.score-num {
  font-size: 28px;
  line-height: 36px;
  font-weight: 600;
  color: var(--accent);
  font-variant-numeric: tabular-nums;
}
.score-label {
  font-size: 12px;
  color: var(--ink-500);
}
/* 细进度条用 2px 直线承载：不用 dashboard 粗环，粗环是仪表盘模板的典型特征 */
.score-arc {
  height: 2px;
  background: var(--ink-100);
  border-radius: var(--r-full);
  margin: 8px 0;
  width: 120px;
  margin-left: auto;
  overflow: hidden;
}
.score-arc-fill {
  display: block;
  height: 100%;
  width: 100%;
  background: var(--accent);
  border-radius: var(--r-full);
  transform-origin: left center;
  transition: transform var(--dur-3) var(--ease-out);
}
.score-foot {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: flex-end;
  flex-wrap: wrap;
}

.stat-line {
  padding: 16px 0 24px;
  border-bottom: var(--line-1);
  margin-bottom: 16px;
}

/* 主体两栏 7:5：左雷达 + 右兴趣权重，再一行推荐与同学 */
.portrait-grid {
  display: grid;
  grid-template-columns: 7fr 5fr;
  gap: 16px;
}
.panel-note {
  font-size: 12px;
  color: var(--ink-500);
}
.more {
  font-size: 12px;
  color: var(--accent);
}

@media (max-width: 1199px) {
  .portrait-grid {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 767px) {
  .archive-head {
    gap: 16px;
  }
  .archive-right {
    text-align: left;
  }
  .score {
    justify-content: flex-start;
  }
  .score-arc {
    margin-left: 0;
  }
  .score-foot {
    justify-content: flex-start;
  }
}
</style>
