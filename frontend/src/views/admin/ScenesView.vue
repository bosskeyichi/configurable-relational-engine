<template>
  <div ref="rootEl" class="scenes-page page">
    <header class="page-head">
      <div>
        <h1>场景切换</h1>
        <p class="head-note">换一套业务域：下方列出的是当前部署可切换的业务场景</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="'当前生效：' + (currentScene || '-')" />
    </header>

    <!-- 顶部：切场景。这是这一页的主操作，放最上面 -->
    <Panel title="切换到别的业务场景" class="switch-panel">
      <template #meta><span class="panel-note">需要平台运维令牌</span></template>
      <div class="sw-row">
        <label class="sw-field">
          <span class="sw-label">运维令牌</span>
          <el-input
            v-model="token"
            type="password"
            show-password
            placeholder="X-Internal-Token"
            autocomplete="off"
          />
        </label>
        <label class="sw-field sw-narrow">
          <span class="sw-label">目标场景</span>
          <el-select v-model="target" placeholder="选一个场景">
            <el-option
              v-for="s in scenes"
              :key="s.sceneId"
              :label="s.name + '（' + s.sceneId + '）'"
              :value="s.sceneId"
            />
          </el-select>
        </label>
        <el-button type="primary" :loading="switching" @click="doSwitch">切换</el-button>
      </div>
      <p class="sw-note">
        切场景等于换业务域：旧场景的节点在新场景里没有类型定义，所以切换会先清空图。
        清完需要重新灌图，新场景才有数据可看。这里是热切换，不用重启服务。
      </p>
      <p v-if="switchMsg" class="sw-msg" :class="{ err: switchErr }">{{ switchMsg }}</p>
    </Panel>

    <!-- 配置没加载出来：就地说明，不留一屏空卡片 -->
    <div v-if="loadError" class="state-block">
      <h2 class="state-title">场景配置没能加载出来</h2>
      <p class="state-desc">{{ loadError }}</p>
      <div class="state-actions">
        <el-button type="primary" @click="load">重新加载</el-button>
      </div>
    </div>

    <!-- 配置拿到了但清单是空的：说清是配置问题，不是页面坏了 -->
    <div v-else-if="!sceneCards.length" class="state-block">
      <h2 class="state-title">这个部署还没有可切换的场景</h2>
      <p class="state-desc">场景清单是空的，通常是场景配置目录里没有 active 的场景包。先确认配置已发布，再回来刷新。</p>
    </div>

    <!-- 场景卡：每个场景包能提供什么 -->
    <section v-else class="scene-grid">
      <article
        v-for="(s, i) in sceneCards"
        :key="s.sceneId"
        class="scene-card"
        :class="{ on: s.sceneId === currentScene }"
        :style="{ '--i': i }"
      >
        <div class="sc-head">
          <span class="sc-name">{{ s.name || s.sceneId }}</span>
          <span v-if="s.sceneId === currentScene" class="sc-badge">生效中</span>
          <span v-else-if="s.status && s.status !== 'active'" class="sc-draft">草稿</span>
        </div>
        <p class="sc-id tnum">{{ s.sceneId }}</p>
        <p v-if="s.summary" class="sc-summary">{{ s.summary }}</p>

        <dl class="sc-metrics">
          <div><dt>实体</dt><dd class="tnum">{{ entityCountOf(s) }}</dd></div>
          <div><dt>关系</dt><dd class="tnum">{{ s.relationCount ?? '-' }}</dd></div>
          <div><dt>事件</dt><dd class="tnum">{{ s.eventCount ?? '-' }}</dd></div>
          <div><dt>规则</dt><dd class="tnum">{{ s.ruleCount ?? '-' }}</dd></div>
        </dl>

        <!-- 关键：这个场景能干什么、页面在哪 -->
        <div class="sc-ability">
          <p class="sc-ab-title">这个场景能做什么</p>
          <ul class="sc-ab-list">
            <li v-for="a in abilities(s.sceneId)" :key="a">{{ a }}</li>
          </ul>
        </div>

        <!-- 实体清单：让人看清「换场景到底换了什么」 -->
        <div v-if="(s.entities || []).length" class="sc-entities">
          <span class="sc-en-title">实体</span>
          <span v-for="e in s.entities" :key="e" class="sc-chip">{{ e }}</span>
        </div>
      </article>
    </section>

    <!-- 跨场景查询：同一批实体在多个场景里联合检索 -->
    <Panel title="跨场景查询" class="query-panel">
      <template #meta><span class="panel-note">把多个场景的图合起来查同一批实体</span></template>
      <div class="q-form">
        <label class="q-field">
          <span class="q-label">中心实体编号</span>
          <el-input v-model="form.centerId" placeholder="如 20210001" />
        </label>
        <label class="q-field q-narrow">
          <span class="q-label">实体类型</span>
          <el-input v-model="form.centerType" placeholder="Student" />
        </label>
        <label class="q-field q-narrow">
          <span class="q-label">跳数</span>
          <el-select v-model="form.depth">
            <el-option v-for="d in [1, 2, 3]" :key="d" :label="d + ' 跳'" :value="d" />
          </el-select>
        </label>
        <el-button type="primary" :loading="querying" @click="runQuery">查询</el-button>
      </div>
      <p class="q-hint">
        只合并所选场景都认识的实体；每个场景各自按自己的数据范围收敛，不会因为跨场景绕开权限。
      </p>

      <div v-if="result" class="q-result">
        <div class="q-summary">
          <span class="tnum">{{ result.nodeCount ?? 0 }}</span> 节点
          <span class="q-dot">·</span>
          <span class="tnum">{{ result.edgeCount ?? 0 }}</span> 关系
        </div>
        <div v-if="result.sceneHits?.length" class="q-groups">
          <div v-for="g in result.sceneHits" :key="g.sceneId" class="q-group">
            <div class="qg-head">
              <span class="qg-name">{{ g.sceneName || g.sceneId }}</span>
              <span class="qg-count tnum">{{ g.nodeCount }} 节点</span>
            </div>
            <ul class="qg-list">
              <li v-for="n in (g.nodes || []).slice(0, 8)" :key="n.id">
                <span class="qg-label">{{ n.name || n.id }}</span>
                <span class="qg-type">{{ n.label }}</span>
              </li>
            </ul>
          </div>
        </div>
        <p v-else class="q-empty-desc">
          这几个场景之间没有共享的实体类型，所以合不起来——这是正常的，换两个有交集的场景再试。
        </p>
      </div>
      <div v-else-if="queryError" class="q-empty">
        <p class="q-empty-title">查询没成功</p>
        <p class="q-empty-desc">{{ queryError }}</p>
      </div>
      <div v-else-if="!querying" class="q-empty">
        <p class="q-empty-title">还没有查询结果</p>
        <p class="q-empty-desc">填一个中心实体再查；空结果和查询失败是两回事，失败会单独报错。</p>
      </div>
    </Panel>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import Panel from '@/components/Panel.vue'
import MetaRow from '@/components/MetaRow.vue'
import { sceneApi } from '@/api'
import { useSceneUi } from '@/stores/sceneUi'
import { enterStagger } from '@/motion/gsap'

const rootEl = ref(null)
// 切换生效的是全局场景：侧边栏 persona、菜单、标题都从它取。
const scene = useSceneUi()
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const currentScene = ref('')
const scenes = ref([])
const token = ref('')
const target = ref('')
const switching = ref(false)
const switchMsg = ref('')
const switchErr = ref(false)
const querying = ref(false)
const result = ref(null)
/* 查询失败与页面加载失败分开：
 * 早先两处共用一个 queryError，导致「场景配置没加载出来」这句永远不上屏——
 * 页面照常渲染一张空场景卡，读的人以为这个部署只有一个场景。 */
const queryError = ref('')
const loadError = ref('')

// 中心类型留空，等当前场景的实体清单到了再取第一个：写死 Student 在企业/医院域是错类型
const form = reactive({ centerId: '', centerType: '', depth: 2 })

/* 每个业务场景能做什么：写死在这里而不是从配置读，
 * 因为「哪些页面可用」是前端的路由事实，配置里没有这个信息。
 * 能力包（service-dispatch / service-errand / location-service）是 draft 包，
 * 由 campus 通过 compose 叠加，不出现在切换清单里。 */
const ABILITIES = {
  campus: ['学生画像与关系图谱', '智能推荐（课程 / 社团）', '预警中心（辅导员视角）', '自带接单与跑腿能力（通过 compose 叠加）'],
  enterprise: ['组织关系图（员工 / 部门 / 项目）', '人才画像与网络中心度', '离职风险与负荷预警'],
  hospital: ['诊疗关系图（患者 / 医生 / 科室）', '患者画像与诊疗强度', '高危患者与依从性预警（患者标识脱敏）']
}

const abilities = (id) => ABILITIES[id] || ['暂无专属页面，可在图谱页查看该场景的实体关系']

/* 实体数：当前场景能从接口拿到 entityCount；其余场景只有 id，
 * 退一步用已知实体清单长度，两者都没有就显示 '-'，不编造数字。 */
function entityCountOf(s) {
  if (typeof s?.entityCount === 'number') return s.entityCount
  const known = (s?.entities || []).length
  return known || '-'
}

const sceneCards = computed(() => scenes.value)

async function load() {
  try {
    loadError.value = ''
    const [cur, list] = await Promise.all([sceneApi.current(), sceneApi.list()])
    currentScene.value = cur?.sceneId || ''
    const ids = list?.scenes || []
    /* /scene/list 随清单下发每个场景的真实详情（名称与四类计数都从配置读）。
     * 按 sceneId 建索引，卡片不再只有 id 和一排 '-'。 */
    const detailOf = {}
    for (const d of list?.sceneDetails || []) detailOf[d.sceneId] = d
    /* list 只给 id；每个场景的详情要从 model 拿。
     * 但 model 只给当前场景的完整定义——其他场景的实体清单必须另想办法。
     * 这里用 list 拿 id，用当前场景 cur 补完整信息，其余场景展示 id 与能力说明。
     * 不编造其他场景的实体数量：拿不到就显示 '-'。 */
    scenes.value = ids.map((id) =>
      id === currentScene.value
        ? {
            ...cur,
            sceneId: id,
            /* 后端 /scene/current 的字段名是 entityTypes（{key,label,graphLabel}），
             * 不是 entities。早先读 cur.entities 恒为空，实体清单区块从来没渲染出来过。 */
            entities: (cur.entityTypes || []).map((e) => e.label || e.graphLabel || e.key).filter(Boolean)
          }
        : {
            sceneId: id,
            name: detailOf[id]?.name || id,
            entityCount: detailOf[id]?.entityCount,
            relationCount: detailOf[id]?.relationCount,
            eventCount: detailOf[id]?.eventCount,
            ruleCount: detailOf[id]?.ruleCount,
          }
    )
    if (!target.value) target.value = ids.find((i) => i !== currentScene.value) || ''
    // 跨场景查询的中心类型跟着当前场景走，不假定图上一定有学生
    if (!form.centerType) form.centerType = cur?.entityTypes?.[0]?.graphLabel || ''
  } catch (err) {
    loadError.value = err?.userMessage || '场景配置没能加载出来'
  } finally {
    if (rootEl.value) {
      await nextTick()
      enterStagger(rootEl.value, { selector: '.scene-card, .switch-panel, .query-panel' })
    }
  }
}

async function doSwitch() {
  if (!token.value.trim()) { switchMsg.value = '先填运维令牌'; switchErr.value = true; return }
  if (!target.value) { switchMsg.value = '先选目标场景'; switchErr.value = true; return }
  switching.value = true
  switchMsg.value = ''
  switchErr.value = false
  try {
    const r = await sceneApi.switchScene(
      { sceneId: target.value, operator: 'console', reason: 'console-switch' },
      token.value.trim()
    )
    switchMsg.value = r?.idempotent
      ? '目标场景已经是当前场景，无需重复切换。'
      : '已切到 ' + target.value + (r?.purged ? '，旧场景节点已清空。去图谱页重新灌图后就有数据了。' : '。')
    /* 后端已换场景，但菜单/角色端称谓由全局 store 缓存；这里必须强制刷新，
     * 否则要用户手动刷新页面才看到「员工端/医护端」——图二图三的问题。 */
    await scene.refresh(true)
    await load()
  } catch (err) {
    /* 切换失败要给「下一步做什么」：60005 图库不可用去查 Neo4j、30003 令牌不对
     * 重新要一个有效令牌、40001 场景 id 不合法。笼统写「后端繁忙」会让运维
     * 在错误的层上排查——网络超时和网络异常明确分开，不冒充业务码。 */
    switchErr.value = true
    switchMsg.value = switchFailHint(err)
  } finally {
    switching.value = false
  }
}

/* 切换失败的原因分诊。业务码按后端语义给动作；网络超时（-1）明确说「没连上」，
 * 不借后端之口编原因。 */
function switchFailHint(err) {
  const code = err?.code
  const detail = err?.userMessage || err?.message || ''
  if (code === 60005) return '[60005] 图库不可用（' + detail.replace(/^图库不可用[：:]?/, '') + '）。先确认 Neo4j 与 graph-service 状态，恢复后原场景继续服务。'
  if (code === 30003) return '[30003] 运维令牌无效。这个入口只认 X-Internal-Token，业务管理员账号也会被拒——请向平台运维重新获取有效令牌。'
  if (code === 40001) return '[40001] 目标场景参数不合法（' + detail + '）。确认场景包已发布为 active 后重试。'
  if (code === -1) return '请求未送达（网络超时或网关不可达，' + (err?.message || 'timeout') + '）。原场景继续服务，检查 graph-service 后重试。'
  if (code) return '[' + code + '] ' + (detail || '切换失败，原场景继续服务')
  return detail || '切换失败，原场景继续服务'
}

async function runQuery() {
  if (!form.centerId.trim()) { queryError.value = '先填中心实体编号'; return }
  querying.value = true
  queryError.value = ''
  result.value = null
  try {
    result.value = await sceneApi.crossScene({
      sceneIds: scenes.value.map((s) => s.sceneId).join(','),
      centerType: form.centerType,
      centerId: form.centerId.trim(),
      depth: form.depth,
      limit: 200
    })
    dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm')
  } catch (err) {
    queryError.value = err?.userMessage || '查询失败，检查中心实体是否存在'
  } finally {
    querying.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.scenes-page {
  display: flex;
  flex-direction: column;
  gap: 24px;
}
.switch-panel {
  border-color: var(--ink-900);
}
.sw-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  margin-bottom: 12px;
}
.sw-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 240px;
}
.sw-narrow {
  flex: 0 0 220px;
}
.sw-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.sw-note {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.sw-msg {
  margin-top: 12px;
  color: var(--ok);
  font-size: 12px;
  line-height: 18px;
}
.sw-msg.err {
  color: var(--danger);
}

.scene-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 16px;
}
.scene-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 20px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-lg);
  background: var(--card);
  transition: border-color var(--dur-2) var(--ease-out);
}
.scene-card.on {
  border-color: var(--ink-900);
  border-width: 2px;
  padding: 19px;
}
.sc-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.sc-name {
  flex: 1;
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-900);
}
.sc-badge {
  padding: 2px 8px;
  border-radius: var(--r-full);
  background: var(--ink-900);
  color: var(--on-accent);
  /* micro：状态角标 */
  font-size: 11px;
  line-height: 16px;
}
.sc-draft {
  padding: 2px 8px;
  border-radius: var(--r-full);
  background: var(--ink-100);
  color: var(--ink-500);
  /* micro：草稿角标 */
  font-size: 11px;
  line-height: 16px;
}
.sc-id {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.sc-summary {
  color: var(--ink-700);
  font-size: 13px;
  line-height: 20px;
}
.sc-metrics {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
  padding: 12px 0;
  border-top: 1px solid var(--ink-100);
  border-bottom: 1px solid var(--ink-100);
}
.sc-metrics div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.sc-metrics dt {
  color: var(--ink-500);
  /* micro：指标名 */
  font-size: 11px;
  line-height: 16px;
}
.sc-metrics dd {
  color: var(--ink-900);
  font-size: 16px;
  line-height: 24px;
  font-weight: 600;
}
.sc-ability {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sc-ab-title {
  color: var(--ink-500);
  /* micro：分组角标 */
  font-size: 11px;
  line-height: 16px;
}
.sc-ab-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sc-ab-list li {
  position: relative;
  padding-left: 12px;
  color: var(--ink-700);
  font-size: 13px;
  line-height: 20px;
}
.sc-ab-list li::before {
  content: '';
  position: absolute;
  left: 0;
  top: 9px;
  width: 4px;
  height: 4px;
  border-radius: var(--r-full);
  background: var(--ink-400);
}
.sc-entities {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}
.sc-en-title {
  margin-right: 4px;
  color: var(--ink-500);
  /* micro：分组角标 */
  font-size: 11px;
  line-height: 16px;
}
.sc-chip {
  padding: 2px 8px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-full);
  color: var(--ink-700);
  /* micro：实体标签 */
  font-size: 11px;
  line-height: 16px;
}

.query-panel {
  min-height: 260px;
}
.panel-note {
  color: var(--ink-500);
  font-size: 12px;
}
.q-form {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  margin-bottom: 12px;
}
.q-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 200px;
}
.q-narrow {
  flex: 0 0 140px;
}
.q-label {
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.q-hint {
  margin-bottom: 24px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.q-result {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.q-summary {
  color: var(--ink-700);
  font-size: 14px;
  line-height: 22px;
}
.q-dot {
  margin: 0 8px;
  color: var(--ink-500);
}
.q-groups {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 16px;
}
.q-group {
  padding: 16px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-md);
  background: var(--paper);
}
.qg-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}
.qg-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-900);
}
.qg-count {
  color: var(--ink-500);
  font-size: 12px;
}
.qg-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.qg-list li {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
  line-height: 20px;
}
.qg-label {
  color: var(--ink-900);
}
.qg-type {
  color: var(--ink-500);
  /* micro：类型角标 */
  font-size: 11px;
}
.q-empty,
.q-empty-desc {
  padding: 24px 16px;
  text-align: center;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.q-empty-title {
  margin-bottom: 8px;
  color: var(--ink-700);
  font-size: 14px;
  font-weight: 600;
}
</style>
