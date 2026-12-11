<template>
  <div class="recommend page-narrow">
    <div v-if="noStudent" class="state-block">
      <h1 class="state-title">当前账号没有可展示的推荐</h1>
      <p class="state-desc">推荐以学生档案为起点。当前账号不对应学生，也没有可见的学生档案可供代看。</p>
      <p class="state-desc">要看某个学生的推荐，请先确认他的档案已在学生管理里。</p>
      <div class="state-actions">
        <el-button @click="$router.push('/admin/students')">去学生管理</el-button>
      </div>
    </div>

    <template v-else>
      <header class="page-head">
        <div>
          <h1>推荐</h1>
          <p class="head-note">基于选课关系与社群重合度，每天重算一次</p>
        </div>
        <AsOfTag :value="asOf" freshness="BATCH" hint="推荐依据前一天的画像与图算法结果" />
      </header>

      <section ref="coursesEl" class="rec-section">
        <h2 class="section-title">课程 <span class="count tnum">{{ courses.length }}</span></h2>
        <DataList :items="courseItems" empty="推荐还没生成，稍后刷新即可" />
      </section>

      <section ref="clubsEl" class="rec-section">
        <h2 class="section-title">社团 <span class="count tnum">{{ clubs.length }}</span></h2>
        <DataList :items="clubItems" empty="暂时没有合适的社团推荐" />
      </section>

      <section ref="matesEl" class="rec-section">
        <h2 class="section-title">可能认识的同学 <span class="count tnum">{{ mates.length }}</span></h2>
        <DataList :items="mateItems" :indexed="false" :empty="mateEmpty" />
      </section>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import DataList from '@/components/DataList.vue'
import AsOfTag from '@/components/AsOfTag.vue'
import { graphApi, userApi } from '@/api'
import { settleSection } from '@/utils/settle'
import { useUserStore } from '@/stores/user'
import { CODE } from '@/utils/constants'
import { revealOnScroll } from '@/motion'
import dayjs from 'dayjs'

/**
 * 推荐页：阅读型 720 窄栏。
 *
 * 动效（规范 §5.5）：全站唯一允许 scroll-reveal 的页面。
 * 首屏之外的区块用 fade-up（200ms + 4px），每页 ≤2 处、只触发一次。
 * 首屏的课程区不动——它已经在视口里，滚动揭示只会让用户等一次没必要的淡入。
 */
const user = useUserStore()
const noStudent = ref(false)
const courses = ref([])
const clubs = ref([])
const mates = ref([])
const asOf = ref('')
const clubsEl = ref(null)
const matesEl = ref(null)

// 学号解析：本人档案优先，非学生退到数据范围内第一个可见学生
async function resolveStudentId() {
  try {
    const me = await userApi.me()
    if (me?.studentId) return String(me.studentId)
  } catch {
    /* 档案读不到时继续往下找 */
  }
  try {
    const page = await userApi.students({ page: 1, size: 1 })
    const first = page?.records?.[0]?.studentId
    if (first) return String(first)
  } catch {
    /* 没有可见学生时按非学生处理 */
  }
  return ''
}

// 同学推荐按本人账号的人际圈计算：非学生账号没有这一圈。
// 两种情况都渲染成空列表，但原因不同，文案必须分开说——把「没有这个圈」写成「暂无」，
// 会让人以为算法跑过且结果为空。
const isStudentSelf = computed(() => user.roles.includes('STUDENT'))
const mateEmpty = computed(() =>
  isStudentSelf.value ? '暂无重合度较高的同学' : '同学推荐按本人账号的人际圈生成，管理员与教师账号没有这一块'
)

const courseItems = computed(() =>
  courses.value.map((c) => ({
    key: c.courseId,
    title: c.courseName,
    sub: c.reason,
    value: Number(c.score || 0).toFixed(2),
    weight: Number(c.score || 0)
  }))
)
const clubItems = computed(() =>
  clubs.value.map((c) => ({
    key: c.clubId,
    title: c.clubName,
    sub: c.reason,
    value: Number(c.score || 0).toFixed(2),
    weight: Number(c.score || 0)
  }))
)
const mateItems = computed(() =>
  mates.value.map((m) => ({
    key: m.studentId,
    title: m.name,
    sub: m.reason,
    value: Number(m.similarity || 0).toFixed(2)
  }))
)

onMounted(async () => {
  asOf.value = dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00'

  // 推荐以学号为键：拿登录主键（管理员是 1）去查图库，必然查不到任何推荐。
  // 与图谱页同一套解析：本人档案学号 > 可见范围内第一个学生 > 判为非学生空态。
  const sid = await resolveStudentId()
  if (!sid) {
    noStudent.value = true
    return
  }
  // 三个区块分别取数：课程与社团来自 graph-service，同学来自 user-service。
  // 管理员没有学生档案，同学这一条必然失败；三条挤在同一个 try 里时，
  // 它会把已经拿到的课程、社团一起丢掉，页面回落成空态。
  const [courseRes, clubRes, mateRes] = await Promise.all([
    settleSection(() => graphApi.recommendCourses(sid, 10)),
    settleSection(() => graphApi.recommendClubs(sid, 5)),
    settleSection(() => userApi.classmates(12))
  ])

  courses.value = courseRes.data
  clubs.value = clubRes.data
  mates.value = mateRes.data

  for (const r of [courseRes, clubRes, mateRes]) {
    if (r.ok || !r.error?.code) continue
    console.warn('[recommend] 加载失败 code=' + r.error.code)
  }

  // 只有课程与社团决定这页还能不能看：60004 是图数据还在算，属于正常等待，不是故障；
  // 其余失败只在学生本人视角提示——管理员看的是被代理学生的推荐，
  // 接口失败已经在各区块的空态文案与控制台里说明了，再弹一次窗只是噪音。
  const failed = [courseRes, clubRes].filter((r) => !r.ok)
  if (failed.some((r) => r.error?.code === CODE.PORTRAIT_NOT_READY)) {
    ElMessage.warning('推荐还在生成，稍后刷新即可')
  } else if (failed.length && isStudentSelf.value) {
    ElMessage.error(failed[0].error?.userMessage || '推荐加载失败，请稍后重试')
  }

  // 滚动揭示只给首屏之外的两块，且各只触发一次
  if (clubsEl.value) revealOnScroll(clubsEl.value, { y: 4, threshold: 0.2 })
  if (matesEl.value) revealOnScroll(matesEl.value, { y: 4, threshold: 0.2 })
})
</script>

<style scoped>
.head-note {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.rec-section {
  margin-bottom: 32px;
}
.section-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0 0 4px;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
}
.count {
  /* micro：区块计数角标 */
  font-size: 11px;
  line-height: 16px;
  font-weight: 400;
  color: var(--ink-500);
}
</style>
