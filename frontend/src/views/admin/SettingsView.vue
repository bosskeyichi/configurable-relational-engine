<template>
  <div ref="rootEl" class="settings page">
    <header class="page-head">
      <div>
        <h1>{{ PRODUCT_NAME }} 系统设置</h1>
        <p class="head-note">画像权重、推理服务状态与位置源口径</p>
      </div>
      <MetaRow :as-of="dataAsOf" />
    </header>

    <!-- 整页失败：就地报错 + 重试，不弹 toast（§4.7） -->
    <div v-if="loadError" class="state-block">
      <h2 class="state-title">设置没能加载出来</h2>
      <p class="state-desc">{{ loadError }}</p>
      <div class="state-actions">
        <el-button type="primary" @click="load">重新加载</el-button>
      </div>
    </div>

    <div v-else-if="loading" class="settings-skeleton">
      <div class="skeleton-row" v-for="n in 6" :key="n">
        <span class="skeleton-line w-24"></span>
        <span class="skeleton-line w-40"></span>
      </div>
    </div>

    <template v-else>
      <!-- 部分块失败：说明是哪一块，其余照常显示。不把整页打成错误态。 -->
      <div v-if="degradedBlocks.length" class="degrade-note">
        以下内容本次没拿到，页面其余部分正常：{{ degradedBlocks.join('、') }}
      </div>

      <div class="settings-grid">
        <Panel title="画像算法权重">
          <template #meta>
            <span class="panel-note">当前版本 {{ weights.version }}</span>
          </template>
          <p class="hint-line">{{ weightHint || '当前场景未提供评分权重口径；下方给出的是可编辑的基线配置，保存前请确认适用本场景。' }}</p>

          <!-- 评分构成按当前场景的指标配置生成：企业给员工口径、医院给患者口径，
               不再把校园的潜力分五项挂在所有场景下。 -->
          <template v-if="!isCampusScene">
            <template v-if="sceneGroups.length">
              <div v-for="g in sceneGroups" :key="g.key" class="group-title">{{ g.label }}</div>
              <el-form label-width="96px" label-position="left">
                <el-form-item v-for="(it, i) in g.items" :key="g.key + '-' + it.key" :label="it.label">
                  <el-input-number v-model="g.items[i].weight" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
                </el-form-item>
                <el-form-item label="权重合计">
                  <span class="sum tnum" :class="{ bad: !groupSumOk(g) }">{{ groupSum(g).toFixed(2) }}</span>
                  <span class="helper">各项相加必须等于 1.00</span>
                </el-form-item>
              </el-form>
              <p class="hint-line">以上构成取自当前场景的指标配置；变更需提交场景配置后由运维发布，本页用于试算与合计校验。</p>
            </template>
            <p v-else class="hint-line">当前场景未提供评分权重口径，这里不展示任何业务域的权重项。</p>
          </template>

          <!-- 潜力分/活跃度这套可写口径只属于校园场景：它是 Nacos 的校园画像权重契约。 -->
          <template v-else>
            <div class="group-title">潜力分构成</div>
            <el-form label-width="96px" label-position="left">
              <el-form-item v-for="(v, k) in weights.potential" :key="k" :label="POTENTIAL_LABEL[k]">
                <el-input-number v-model="weights.potential[k]" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
              </el-form-item>
              <el-form-item label="权重合计">
                <span class="sum tnum" :class="{ bad: !sumOk }">{{ potentialSum.toFixed(2) }}</span>
                <span class="helper">五项相加必须等于 1.00 才能保存</span>
              </el-form-item>
            </el-form>

            <div class="group-title">活跃度构成</div>
            <el-form label-width="96px" label-position="left">
              <el-form-item v-for="(v, k) in weights.activity" :key="k" :label="ACTIVITY_LABEL_MAP[k]">
                <el-input-number v-model="weights.activity[k]" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
              </el-form-item>
            </el-form>

            <div class="group-title">活跃度分档阈值</div>
            <el-form label-width="96px" label-position="left">
              <el-form-item v-for="(v, k) in weights.thresholds" :key="k" :label="THRESHOLD_LABEL[k]">
                <el-input-number v-model="weights.thresholds[k]" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
              </el-form-item>
            </el-form>

            <el-button type="primary" :disabled="!sumOk" :loading="saving" @click="save">保存</el-button>
          </template>
        </Panel>

        <Panel title="推理服务">
          <template #meta>
            <StatusDot :tone="status.primaryHealthy ? 'ok' : 'warn'" :text="status.primaryHealthy ? '主模型正常' : '已降级到备用模型'" />
          </template>
          <dl class="kv">
            <dt>主模型</dt><dd class="mono">{{ status.primary }}</dd>
            <dt>备用模型</dt><dd class="mono">{{ status.fallback }}</dd>
            <dt>当前生效</dt><dd class="mono">{{ status.activeModel }}</dd>
            <dt>并发上限</dt><dd class="tnum">{{ status.concurrencyLimit }}</dd>
            <dt>排队数</dt><dd class="tnum">{{ status.queueSize }}</dd>
          </dl>
          <div class="gpu">
            <div class="gpu-head">
              <span>显存占用</span>
              <span class="tnum">{{ status.gpuMemUsedMb }} / 8192 MB</span>
            </div>
            <div class="gpu-bar">
              <!-- 显存占用条走 scaleX：宽度动画每帧触发布局（§5.7） -->
              <span
                class="gpu-fill"
                :class="{ bad: status.gpuMemUsedMb > 7000 }"
                :style="{ transform: 'scaleX(' + gpuPercent / 100 + ')' }"
              ></span>
            </div>
          </div>

          <div class="group-title">服务降级规则</div>
          <el-table :data="degradeRules" size="small">
            <el-table-column prop="res" label="资源" min-width="220">
              <template #default="{ row }"><span class="mono">{{ row.res }}</span></template>
            </el-table-column>
            <el-table-column prop="rule" label="触发条件" min-width="150" />
            <el-table-column prop="action" label="降级动作" min-width="170" />
          </el-table>
        </Panel>
      </div>

      <Panel class="scene-panel" title="位置源与隐私">
        <template #meta>
          <span class="panel-note">{{ scene.sceneId }} {{ scene.version }}</span>
        </template>
        <p class="hint-line">
          位置源与隐私属于运行期配置，改动走配置文件并由服务重新加载。这里展示当前生效值，不提供在线开关，避免误改影响已采集数据的来源口径。
        </p>

        <div class="scene-grid">
          <div>
            <div class="group-title">位置源</div>
            <dl class="kv">
              <dt>当前场景</dt><dd>{{ scene.name || '-' }}</dd>
              <dt>场景状态</dt>
              <dd><StatusDot :tone="scene.status === 'active' ? 'ok' : 'neutral'" :text="scene.status === 'active' ? '生效中' : (scene.status || '-')" /></dd>
              <dt>位置源类型</dt><dd>{{ POSITION_SOURCE_LABEL[scene.positionSourceKind] || scene.positionSourceKind || '-' }}</dd>
              <dt>密钥注入</dt>
              <dd>
                <span v-if="scene.positionSourceKind === 'mock'" class="dim">模拟源不需要密钥</span>
                <span v-else class="mono">{{ scene.positionSourceKeyEnv }}</span>
              </dd>
            </dl>
            <p class="helper">可选类型：模拟源（内置，无外部依赖）/ 高德（需注入环境变量）/ 客户网关（按扩展接口加载）。</p>
          </div>

          <div>
            <div class="group-title">隐私</div>
            <dl class="kv">
              <dt>PII 属性</dt>
              <dd>
                <span v-if="piiList.length" class="mono">{{ piiList.join('、') }}</span>
                <span v-else class="dim">当前场景未登记</span>
              </dd>
              <dt>脱敏方式</dt><dd>{{ MASK_LABEL[scene.privacy?.mask] || scene.privacy?.mask || '-' }}</dd>
              <dt>跨场景共享</dt>
              <dd>
                <el-switch :model-value="!!scene.privacy?.crossSceneSharing" disabled size="small" />
                <span class="dim switch-note">{{ scene.privacy?.crossSceneSharing ? '已开启' : '关闭（默认，跨组织打通需先定合规口径）' }}</span>
              </dd>
              <dt>配置来源</dt>
              <dd>{{ scene.source === 'config' ? '配置文件' : scene.source === 'enums' ? '内置基线（未找到配置）' : '演示数据' }}</dd>
            </dl>
          </div>
        </div>
      </Panel>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import StatusDot from '@/components/StatusDot.vue'
import MetaRow from '@/components/MetaRow.vue'
import Panel from '@/components/Panel.vue'
import { userApi, aiApi, sceneApi } from '@/api'
import { resolveWeightHint, resolveSceneBusiness, resolveSceneWeightGroups } from '@/utils/sceneScreenProfile'
import { PRODUCT_NAME } from '@/utils/constants'
import { enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 系统设置：两组面板（算法权重 / 推理服务）+ 只读的位置源与隐私。
 *
 * 权重条用 scaleX（规范 §5.7）：显存占用原先动的是 width，每帧触发布局。
 * 四态：整页失败与加载骨架在页面级，面板内部各自独立，不互相牵连。
 */
const POSITION_SOURCE_LABEL = { mock: '模拟源', amap: '高德', custom: '客户网关' }
const MASK_LABEL = { none: '不脱敏', mask: '部分掩码', partial: '部分掩码' }

const rootEl = ref(null)
// 首屏编排只播一次：保存失败后的「重新加载」不该再演一遍入场（§5.1）
const enterGate = createOnceGate()
const scene = reactive({ positionSourceKind: '', positionSourceKeyEnv: '', privacy: {}, entityTypes: [] })
const sceneModel = ref(null)
/* 场景评分构成：按当前场景的指标配置生成的企业/医院口径。
 * 校园场景另有 Nacos 的潜力分/活跃度契约，走下面的可写表单。 */
const sceneGroups = ref([])
/* 只有校园场景有「潜力分/活跃度」这套可写权重；其它场景展示自己的指标构成。 */
const isCampusScene = computed(() => resolveSceneBusiness(scene, sceneModel.value) === 'campus')
const weightHint = computed(() => resolveWeightHint(sceneModel.value, scene.name || scene.sceneId))
const piiList = computed(() => scene.privacy?.piiAttributes || [])

const loading = ref(true)
const loadError = ref('')
const saving = ref(false)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const weights = reactive({
  version: '-',
  potential: { score: 0.4, borrow: 0.2, courseBreadth: 0.2, club: 0.1, honor: 0.1 },
  activity: { login: 0.3, consume: 0.25, borrow: 0.25, libGate: 0.2 },
  thresholds: { veryHigh: 0.8, high: 0.6, medium: 0.4, low: 0.2 }
})
const status = ref({
  primary: '-',
  fallback: '-',
  activeModel: '-',
  primaryHealthy: true,
  concurrencyLimit: 2,
  queueSize: 0,
  gpuMemUsedMb: 0
})

const POTENTIAL_LABEL = { score: '学业成绩', borrow: '借阅', courseBreadth: '选课广度', club: '社团', honor: '荣誉' }
const ACTIVITY_LABEL_MAP = { login: '登录频次', consume: '消费', borrow: '借阅', libGate: '入馆' }
const THRESHOLD_LABEL = { veryHigh: '极高活跃', high: '高活跃', medium: '中活跃', low: '低活跃' }

const degradeRules = [
  { res: '/api/ai/**', rule: '单用户超 5 QPS', action: '限流，提示稍后再试' },
  { res: '画像报告生成', rule: '慢调用占比超 50%', action: '返回缓存报告' },
  { res: '/api/analytics/screen/overview', rule: '异常率超 30%', action: '返回最近一次快照' },
  { res: '关系图查询', rule: '并发超 20', action: '限流，提示稍后再试' },
  { res: '全局', rule: '系统负载超 0.8', action: '熔断降级' }
]

/* AI 服务是否可用：不可用时页面如实标注，不显示上一轮的旧数值冒充在线。 */
const aiAvailable = ref(true)
/* 本次加载失败的次要块名称：用于在页面上逐块说明「哪一块没拿到」。 */
const degradedBlocks = ref([])

const potentialSum = computed(() => Object.values(weights.potential).reduce((a, b) => a + Number(b || 0), 0))
const sumOk = computed(() => Math.abs(potentialSum.value - 1) < 0.001)

/* 场景构成的合计与校验：与潜力分同一把尺子，合计不等于 1 就要标红。 */
function groupSum(group) {
  return (group?.items || []).reduce((a, b) => a + Number(b.weight || 0), 0)
}
function groupSumOk(group) {
  return Math.abs(groupSum(group) - 1) < 0.001
}
const gpuPercent = computed(() => Math.min(100, Math.round((status.value.gpuMemUsedMb / 8192) * 100)))

/**
 * 加载设置页四块数据：画像权重、AI 状态、当前场景、场景清单。
 *
 * 早先是串行 await + 单个 try：任一接口失败就抛异常，整页只显示
 * 「设置没能加载出来」。实测 ai-service 未启动时 /api/ai/status 返回 500，
 * 于是画像权重与场景配置（都已正常返回）也一起看不见——
 * 一个非关键面板不可用，把整页可用的内容也藏了。
 *
 * 现在按块容错：四块各自 try，失败只记在对应块上，
 * 其余块照常渲染；只有「权重」这块失败才算整页不可用（它是本页主内容）。
 */
async function load() {
  loading.value = true
  loadError.value = ''
  const failed = []

  // 主内容：画像权重。失败才阻断整页。
  try {
    const w = await userApi.getWeights()
    if (w) {
      weights.version = w.version || '-'
      Object.assign(weights.potential, w.potential || {})
      Object.assign(weights.activity, w.activity || {})
      Object.assign(weights.thresholds, w.thresholds || {})
    }
  } catch (err) {
    if (err?.code) console.warn('[settings] 权重加载失败 code=' + err.code)
    loadError.value = err?.userMessage || '请稍后重试；如果一直失败，把发生时间告诉运维。'
  }

  // 次要块：AI 状态。服务未启动时如实标注，不冒充在线。
  try {
    status.value = await aiApi.status()
    aiAvailable.value = true
  } catch {
    aiAvailable.value = false
    failed.push('AI 服务状态')
  }

  // 次要块：场景配置。
  try {
    const [cur, list, mdl] = await Promise.all([sceneApi.current(), sceneApi.list(), sceneApi.model()])
    Object.assign(scene, {
      sceneId: cur?.sceneId || list?.defaultScene || '',
      name: cur?.name || '',
      version: cur?.version || '',
      status: cur?.status || '',
      source: cur?.source || '',
      privacy: cur?.privacy || {},
      entityTypes: cur?.entityTypes || [],
      positionSourceKind: list?.positionSourceKind || '',
      positionSourceKeyEnv: list?.positionSourceKeyEnv || ''
    })
    sceneModel.value = mdl || null
    sceneGroups.value = resolveSceneWeightGroups(mdl)
  } catch {
    failed.push('场景配置')
    sceneModel.value = null
    sceneGroups.value = []
  }

  degradedBlocks.value = failed
  dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm')
  {
    loading.value = false
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.settings-grid, .scene-panel' })
      })
    }
  }
}

async function save() {
  if (!sumOk.value) {
    ElMessage.warning('潜力权重五项之和必须为 1.00')
    return
  }
  saving.value = true
  try {
    await userApi.updateWeights({ potential: weights.potential, activity: weights.activity, thresholds: weights.thresholds })
    ElMessage.success('已保存，下次批处理使用新权重')
  } catch (err) {
    ElMessage.error(err?.userMessage || '保存失败')
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.settings-skeleton {
  padding: 16px 0;
}
.degrade-note {
  margin-bottom: 16px;
  padding: 12px 16px;
  border: 1px solid var(--ink-200);
  border-left: 2px solid var(--warn);
  border-radius: var(--r-sm);
  background: var(--card);
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
}
.settings-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}
.scene-panel {
  margin-top: 16px;
}
.scene-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 32px;
}
.group-title {
  margin: 16px 0 8px;
  /* micro：分组角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.group-title:first-child {
  margin-top: 0;
}
.hint-line {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.helper {
  margin-left: 12px;
  /* micro：字段约束说明角标 */
  font-size: 11px;
  line-height: 16px;
  /* 约束说明是用户要读的信息，不是占位（§2.2） */
  color: var(--ink-500);
}
.panel-note {
  /* micro：版本与场景标识角标 */
  font-size: 11px;
  line-height: 16px;
  font-weight: 400;
  color: var(--ink-500);
}
.sum {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-900);
}
.sum.bad {
  color: var(--danger);
}
.kv {
  display: grid;
  grid-template-columns: 96px 1fr;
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
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.dim {
  /* micro：字段取值角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.switch-note {
  color: var(--ink-500);
}
.gpu {
  margin-top: 16px;
}
.gpu-head {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--ink-500);
  margin-bottom: 8px;
}
.gpu-bar {
  height: 2px;
  background: var(--ink-100);
  border-radius: var(--r-full);
  overflow: hidden;
}
.gpu-fill {
  display: block;
  height: 100%;
  width: 100%;
  background: var(--accent);
  border-radius: var(--r-full);
  transform-origin: left center;
  transition: transform var(--dur-3) var(--ease-out);
}
.gpu-fill.bad {
  background: var(--danger);
}
.w-40 {
  width: 240px;
}
.w-24 {
  width: 140px;
}
@media (max-width: 1199px) {
  .settings-grid,
  .scene-grid {
    grid-template-columns: 1fr;
    gap: 16px;
  }
}
</style>
