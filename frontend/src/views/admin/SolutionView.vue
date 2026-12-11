<template>
  <div ref="rootEl" class="solution-page page">
    <header class="page-head">
      <div>
        <h1>行业解决方案</h1>
        <p class="head-note">切到不同场景后，同一套引擎能回答的业务问题不一样</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="sceneName" />
    </header>

    <!-- 当前场景 + 一句话说明这个场景最该看什么 -->
    <div class="scene-brief">
      <p class="sb-name">{{ sceneName }}</p>
      <p class="sb-desc">{{ sceneSummary }}</p>
    </div>

    <!-- 问题卡：每张卡是一个能直接跑的业务问题 -->
    <div class="q-grid">
      <Panel v-for="q in questions" :key="q.key" :title="q.title" class="q-card">
        <template #meta>
          <span class="panel-note">{{ q.hint }}</span>
        </template>
        <p class="q-desc">{{ q.desc }}</p>
        <div class="q-actions">
          <el-button size="small" :loading="loadingKey === q.key" @click="run(q)">
            {{ q.action }}
          </el-button>
        </div>
        <div v-if="results[q.key]" class="q-result">
          <p v-if="results[q.key].note" class="qr-note">{{ results[q.key].note }}</p>
          <template v-if="results[q.key].rows?.length">
            <el-table :data="results[q.key].rows" size="small">
              <el-table-column
                v-for="c in results[q.key].cols"
                :key="c.prop"
                :prop="c.prop"
                :label="c.label"
                :align="c.align || 'left'"
              />
            </el-table>
          </template>
        </div>
      </Panel>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, reactive, onMounted } from 'vue'
import Panel from '@/components/Panel.vue'
import MetaRow from '@/components/MetaRow.vue'
import { sceneApi, algoApi, realtimeApi } from '@/api'
import { useUserStore } from '@/stores/user'
import { enterStagger } from '@/motion'

const rootEl = ref(null)
const sceneId = ref('')
const sceneName = ref('')
/* 用户所属场景：企业账号登录即 enterprise，医院账号即 hospital。
 * 行业方案页按它过滤——「各场景账号只看自己方案」（用户裁决），
 * 全局场景只是管理员的切换视角；管理员未绑定场景时回落全局。 */
const userStore = useUserStore()
const boundScene = computed(() => userStore.user?.sceneId || '')

/*
 * 场景取「当前激活场景」：/scene/current 返回的就是它，菜单与 persona 也由它驱动。
 *
 * 不用路由前缀推断——三个场景共用同一批路径（只有 student/graph 一个入口），
 * 前缀无法表达当前是哪个域。管理员切场景即改全局，页面自然跟随；
 * 普通账号由网关注入其绑定场景，前端读到的 /scene/current 也是自己的场景。
 */
const sceneSummary = ref('')
const dataAsOf = ref('')
const loadingKey = ref('')
const results = reactive({})

/*
 * 每个场景配一组「这个行业真正会问的问题」，不是把同一批图表换个标题。
 * 企业关心组织协作与流失，医院关心诊疗强度与风险——问题不同，
 * 背后用的算法接口也不同（PageRank / 社群 / 信誉榜 / 跨场景）。
 */
const QUESTIONS = {
  enterprise: [
    { key: 'org-rank', title: '谁在组织里最被依赖', hint: '按关系中心度排序',
      desc: '合作过的人越多、越处于协作枢纽的人，越不该被轻易调离。这里用 PageRank 在协作网络上排序。',
      action: '计算组织影响力', run: 'pagerank', entity: 'Employee' },
    { key: 'org-group', title: '形成了几个人际圈子', hint: '社群发现',
      desc: '跨部门协作不足时，组织会自然形成几个互不往来的圈子。圈子数量与规模是协作效率的先行指标。',
      action: '发现协作社群', run: 'communities' },
    { key: 'org-risk', title: '哪些人在流失风险上需要先谈', hint: '结合司龄与绩效',
      desc: '司龄短、绩效偏低、协作面又窄的人，通常是最先离开的。这里按预警规则聚合。',
      action: '查看流失风险', run: 'warnings' },
  ],
  hospital: [
    { key: 'hos-rank', title: '哪些医生是诊疗网络的关键节点', hint: '按接诊与协作网络排序',
      desc: '接诊量大、与多科室有协作的医生，是转诊与疑难病例的第一落点。',
      action: '计算医生影响力', run: 'pagerank', entity: 'Doctor' },
    { key: 'hos-group', title: '科室之间的协作是否成团', hint: '社群发现',
      desc: '会诊关系如果只在科室内成团，说明跨科协作没有真正发生。',
      action: '发现科室社群', run: 'communities' },
    { key: 'hos-risk', title: '哪些患者需要优先随访', hint: '高危与低依从',
      desc: '风险等级高、年龄偏大、依从性低的患者，随访优先级最高。患者标识已脱敏。',
      action: '查看随访优先级', run: 'warnings' },
  ],
  campus: [
    { key: 'cam-rank', title: '学生的关系影响力分布', hint: '按关系网络排序',
      desc: '同过课、进过同一社团、住同一层楼的学生形成关系网络，中心度高的学生更容易带动周边。',
      action: '计算学生影响力', run: 'pagerank', entity: 'Student' },
    { key: 'cam-group', title: '班级里自然形成的社群', hint: '社群发现',
      desc: '社群结构能解释「为什么这个班氛围好、那个班松散」，也是推荐系统分组的依据。',
      action: '发现学生社群', run: 'communities' },
    { key: 'cam-risk', title: '哪些学生需要辅导员关注', hint: '预警规则命中',
      desc: '消费骤降、借阅停滞、出勤异常是学业与心理风险的先行信号。',
      action: '查看预警名单', run: 'warnings' },
  ],
}

/* 空态按场景写：企业说员工、医院说患者。校园口径的「预警名单」套到另两个域，
 * 用户会以为系统只认识学生。 */
const EMPTY_WARNING_NOTE = {
  campus: '当前没有命中的预警。',
  enterprise: '当前没有命中离职风险的员工。',
  hospital: '当前没有需要优先随访的患者。',
}

const questions = computed(() => QUESTIONS[sceneId.value] || [])

function fmtTime(v) {
  return String(v || '').replace('T', ' ').slice(0, 19)
}

async function run(q) {
  loadingKey.value = q.key
  try {
    if (q.run === 'pagerank') {
      /* 先跑算法再取榜单：没算过的排名接口会返回 60004「尚未执行 PageRank」。
       * 这一步重，所以只在用户点的时候做，不在页面加载时做。 */
      await algoApi.pagerank()
      const r = await algoApi.courseRank(8)
      const list = Array.isArray(r) ? r : (r?.items || [])
      /* 榜单返回的是 rank / courseId / courseName / pagerank / studentCount。
       * 字段名从后端实测得来——写 x.score 会一直显示 0，看着像算失败。 */
      results[q.key] = {
        note: list.length
          ? '按 PageRank 排序，数值越高越处于关系枢纽'
          : '图里还没有足够数据，先在图谱页灌一次数据再试。',
        cols: [
          { prop: 'rank', label: '名次', align: 'right' },
          { prop: 'id', label: '节点' },
          { prop: 'score', label: 'PageRank', align: 'right' },
          { prop: 'extra', label: '关联人数', align: 'right' },
        ],
        rows: list.map((x) => ({
          rank: x.rank ?? '-',
          id: x.courseName || x.label || x.name || x.courseId || x.id || '-',
          score: Number(x.pagerank ?? x.score ?? 0).toFixed(6),
          extra: x.studentCount ?? '-',
        })),
      }
    } else if (q.run === 'communities') {
      await algoApi.lpa()
      const list = await algoApi.communities()
      const arr = Array.isArray(list) ? list : (list?.communities || [])
      results[q.key] = {
        note: arr.length ? `共发现 ${arr.length} 个社群` : '图里还没有足够数据。',
        cols: [{ prop: 'id', label: '社群' }, { prop: 'size', label: '成员数', align: 'right' },
               { prop: 'lead', label: '代表节点' }],
        rows: arr.slice(0, 8).map((c, i) => ({
          id: c.id || c.communityId || ('社群 ' + (i + 1)),
          size: c.size ?? (c.members ? c.members.length : '-'),
          lead: c.lead || c.label || (c.members ? String(c.members[0]) : '-'),
        })),
      }
    } else if (q.run === 'warnings') {
      /* sceneId 传给接口的降级分支：演示数据只有校园一套，别的域拿到的会是学生记录。 */
      const page = await realtimeApi.warnings({ page: 1, size: 8 }, sceneId.value)
      const list = Array.isArray(page?.records) ? page.records : (Array.isArray(page) ? page : [])
      const campus = sceneId.value === 'campus'
      /* 非校园域剔掉带学生字段的记录：后端串域或演示降级时，宁可这一格空着，
       * 也不能把「学生2」当成离职风险员工或随访患者。 */
      const rows = campus ? list : list.filter((x) => !x.studentName && !x.studentId)
      results[q.key] = {
        note: rows.length ? '' : (EMPTY_WARNING_NOTE[sceneId.value] || EMPTY_WARNING_NOTE.campus),
        cols: [{ prop: 'who', label: '对象' }, { prop: 'rule', label: '规则' },
               { prop: 'level', label: '级别' }, { prop: 'at', label: '时间' }],
        rows: rows.map((x) => ({
          who: campus
            ? (x.studentName || x.entityId || x.targetId || '-')
            : (x.employeeName || x.patientName || x.entityName || x.entityId || x.targetId || '-'),
          rule: x.ruleLabel || x.ruleKey || '-',
          level: x.severity || x.level || '-',
          at: fmtTime(x.createdAt || x.occurredAt),
        })),
      }
    }
  } catch (err) {
    // 失败就地说明，不弹 toast：这一页是「试一下能不能回答」，失败要能看清原因
    /* 60004 是「图还没灌数据/算法没跑过」，不是故障：给出下一步动作，
     * 而不是把后端原文（图数据未就绪（60004））原样糊在结果区。 */
    if (err?.code === 60004) {
      results[q.key] = {
        note: '图数据还没就绪：这个场景的图还没有灌入数据或算法尚未执行。先到「关系图谱」页确认当前场景已导入数据，再回来点一次。',
        cols: [],
        rows: [],
      }
    } else if (err?.code === 50000 || err?.code === 99999) {
      /* 99999 是服务端未预期异常：对用户是「这一块坏了」，对排查是「后端日志里有栈」。
       * 不把「服务器内部错误」直接甩出来——那既没告诉用户能做什么，也掩盖了是哪一块。 */
      results[q.key] = {
        note: '这一块的数据服务暂时没返回结果。可以先去「系统设置」看服务状态；持续失败请把发生时间告诉管理员。',
        cols: [],
        rows: [],
      }
    } else {
      results[q.key] = { note: err?.userMessage || '这个问题的数据暂时算不出来', cols: [], rows: [] }
    }
  } finally {
    loadingKey.value = ''
  }
}

onMounted(async () => {
  /* 场景信息与入场动效没有先后依赖，分开等：之前把动效放在场景请求之后，
   * 网络慢时首次渲染先画完、动效后补播，用户看到的就是「页面先空白后闪一下」。 */
  const stagger = enterStagger(rootEl.value, { selector: '.scene-brief, .q-card' })
  try {
    const cur = await sceneApi.current()
    /* 有绑定场景的账号强制看自己场景的方案卡：即使管理员把全局切到别处，
     * 企业账号打开本页仍是企业方案——数据与卡片语义同源，不串台。 */
    const effective = cur?.sceneId || boundScene.value || 'campus'
    sceneId.value = effective
    sceneName.value = cur?.name || boundScene.value || effective
    /* 能力清单的取值顺序：场景配置的 ui.capabilities（行业专属能力）
     * → 问题卡标题（同样来自场景口径）→ 后端 abilities（跑腿/接单这类能力包）。
     * 后者只覆盖能力包叠加，行业域自身的能力必须由配置声明。 */
    const caps = cur?.ui?.capabilities?.length
      ? cur.ui.capabilities
      : (QUESTIONS[sceneId.value] || []).map((q) => q.title)
    const extra = Array.isArray(cur?.abilities) && cur.abilities.length
      ? `附加能力：${cur.abilities.join('、')}`
      : ''
    sceneSummary.value = caps.length
      ? `本场景能力：${caps.join('、')}${extra ? '（' + extra + '）' : ''}`
      : (extra || '本场景未声明额外能力')
    dataAsOf.value = cur?.asOf || ''
  } catch {
    sceneId.value = 'campus'
    sceneName.value = '校园'
    sceneSummary.value = '场景信息读取失败，按校园场景展示'
  }
  await stagger
})
</script>

<style scoped>
.scene-brief {
  padding: 16px 20px;
  border: 1px solid var(--line);
  border-radius: 4px;
  background: var(--surface);
  margin-bottom: 24px;
}
.sb-name {
  color: var(--ink-900);
  font-size: 16px;
  font-weight: 600;
  line-height: 24px;
}
.sb-desc {
  margin-top: 4px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.q-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(360px, 1fr));
  gap: 16px;
}
.q-desc {
  color: var(--ink-700);
  font-size: 13px;
  line-height: 20px;
  min-height: 40px;
}
.q-actions {
  margin-top: 12px;
}
.q-result {
  margin-top: 12px;
}
.qr-note {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
  margin-bottom: 8px;
}
</style>
