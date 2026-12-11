<template>
  <div ref="rootEl" class="tenants-page page">
    <header class="page-head">
      <div>
        <h1>租户守卫</h1>
        <p class="head-note">准入名单、场景熔断与配额上限，只读视图</p>
      </div>
      <MetaRow :as-of="dataAsOf" :note="readonlyNote" />
    </header>

    <!-- 令牌行：这是运维动作，不是日常浏览，所以放在页面顶部而不是折叠面板里 -->
    <div class="tool-row">
      <div class="filters token-filters">
        <el-input
          v-model="internalToken"
          type="password"
          show-password
          class="w-320"
          placeholder="平台运维令牌"
          autocomplete="off"
          @keyup.enter="load"
        />
        <el-button type="primary" :loading="loading" @click="load">加载</el-button>
      </div>
      <span class="token-note">令牌只用于本次请求头，不写入浏览器存储与日志</span>
    </div>

    <!-- 未提供令牌：这是「入口不对」，不是加载失败，单独一条引导 -->
    <div v-if="!internalToken && !loaded" class="state-block intro-block">
      <p class="state-title">需要平台运维令牌才能查看</p>
      <p class="state-desc">
        这一页读的是全平台租户配置，业务管理员角色在这里不够用。令牌由部署时的环境变量提供，
        运维手上有；填进上面的输入框再加载。页面不会记住它，刷新后要重新填。
      </p>
    </div>

    <!-- 令牌无效：区块级无权限态，不渲染任何数据控件 -->
    <div v-else-if="denied" class="state-block intro-block">
      <p class="state-title">令牌无效，这一页没有打开</p>
      <p class="state-desc">
        服务端拒绝了这次请求：令牌为空、写错，或者部署时没配。确认令牌与环境变量里的一致后重试；
        若一直不行，说明这一套环境没有开启平台运维通道。
      </p>
      <div class="state-actions">
        <el-button @click="load">重试</el-button>
      </div>
    </div>

    <div v-else-if="loadError" class="note-line danger error-line">
      {{ loadError }}
      <button class="note-action" type="button" @click="load">重试</button>
    </div>

    <div v-else-if="skeletonVisible" class="guard-skeleton">
      <div class="skeleton-row" v-for="n in 5" :key="n">
        <span class="skeleton-line w-24"></span>
        <span class="skeleton-line w-40"></span>
      </div>
    </div>

    <template v-else-if="loaded">
      <!-- 汇总：三个数字回答「现在是怎么配的」，点不动，所以不做成可点击筛选项 -->
      <div class="guard-summary">
        <div class="sum-item">
          <span class="sum-v tnum">{{ allowlist.enabled ? '已启用' : '未启用' }}</span>
          <span class="sum-k">准入名单</span>
        </div>
        <div class="sum-item">
          <span class="sum-v tnum">{{ allowlist.tenantIds.length }}</span>
          <span class="sum-k">准入租户</span>
        </div>
        <div class="sum-item">
          <span class="sum-v tnum">{{ blockedSceneCount }}</span>
          <span class="sum-k">全局熔断场景</span>
        </div>
        <div class="sum-item">
          <span class="sum-v tnum">{{ tenantRows.length }}</span>
          <span class="sum-k">配了覆盖项的租户</span>
        </div>
      </div>

      <div class="guard-grid">
        <Panel title="准入名单">
          <template #meta>
            <StatusDot :tone="allowlist.enabled ? 'ok' : 'neutral'" :text="allowlist.enabled ? '生效中' : '未启用'" />
          </template>
          <p class="panel-desc">
            {{ allowlist.enabled
              ? '名单非空时，名单外的租户一律拒绝进入。'
              : '名单为空表示不启用：任何租户都能进入，与改造前的行为一致。' }}
          </p>
          <ul v-if="allowlist.tenantIds.length" class="chip-list">
            <li v-for="id in allowlist.tenantIds" :key="id" class="chip mono">{{ id }}</li>
          </ul>
          <p v-else class="empty-note">还没有配置准入租户</p>
        </Panel>

        <Panel title="熔断名单">
          <template #meta>
            <span class="panel-note">全局，运行期生效</span>
          </template>
          <p class="panel-desc">熔断只关出口，不停租户：被熔断的场景与来源地址会被拒绝，同租户其他入口照常。</p>
          <div class="block-field">
            <span class="field-k">场景</span>
            <ul v-if="blocklist.sceneIds.length" class="chip-list">
              <li v-for="id in blocklist.sceneIds" :key="id" class="chip mono">{{ id }}</li>
            </ul>
            <span v-else class="field-empty">没有熔断的场景</span>
          </div>
          <div class="block-field">
            <span class="field-k">来源地址</span>
            <ul v-if="blocklist.ips.length" class="chip-list">
              <li v-for="id in blocklist.ips" :key="id" class="chip mono">{{ id }}</li>
            </ul>
            <span v-else class="field-empty">没有封禁的地址</span>
          </div>
        </Panel>
      </div>

      <Panel title="全局默认配额" class="quota-panel">
        <template #meta>
          <span class="panel-note">未写覆盖项的租户按这一组生效</span>
        </template>
        <div class="quota-row">
          <div v-for="q in quotaDefaultCells" :key="q.key" class="quota-cell">
            <span class="quota-v tnum">{{ q.value }}</span>
            <span class="quota-k">{{ q.label }}</span>
            <span class="quota-h">{{ q.hint }}</span>
          </div>
        </div>
      </Panel>

      <Panel title="按租户覆盖" flush>
        <template #meta>
          <span class="panel-note">共 {{ tenantRows.length }} 个租户配了覆盖项</span>
        </template>

        <div v-if="!tenantRows.length" class="state-block table-note">
          <p class="state-title">没有租户单独配置过配额或熔断</p>
          <p class="state-desc">全部租户都按上面的全局默认生效。要改某一个租户，得在部署配置里加它的覆盖项。</p>
        </div>

        <el-table v-else :data="tenantRows" class="tenant-table">
          <el-table-column prop="tenantId" label="租户" width="140">
            <template #default="{ row }"><span class="mono">{{ row.tenantId }}</span></template>
          </el-table-column>
          <!-- 覆盖与否是事实，不是告警：用文字区分，不给它状态色（颜色只留给确实要处理的事） -->
          <el-table-column label="配额来源" width="120">
            <template #default="{ row }">
              <span>{{ row.hasQuotaOverride ? '单独覆盖' : '沿用全局' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="场景上限" width="110" align="right">
            <template #default="{ row }"><span class="tnum">{{ row.quota.maxScenes }}</span></template>
          </el-table-column>
          <el-table-column label="节点上限" width="120" align="right">
            <template #default="{ row }"><span class="tnum">{{ row.quota.maxNodes }}</span></template>
          </el-table-column>
          <el-table-column label="事件/分钟" width="120" align="right">
            <template #default="{ row }"><span class="tnum">{{ row.quota.maxEventsPerMin }}</span></template>
          </el-table-column>
          <el-table-column label="单次查询上限" width="130" align="right">
            <template #default="{ row }"><span class="tnum">{{ row.quota.maxLimit }}</span></template>
          </el-table-column>
          <el-table-column label="任务上限" width="110" align="right">
            <template #default="{ row }"><span class="tnum">{{ row.quota.maxTasks }}</span></template>
          </el-table-column>
          <el-table-column label="生效熔断" min-width="220">
            <template #default="{ row }">
              <span class="tnum">{{ blockTextOf(row) }}</span>
            </template>
          </el-table-column>
        </el-table>

        <p class="foot-note">
          这里的配额是该租户覆盖后的生效值，不是配置项本身：没写的字段沿用全局默认，所以看到的值可能和全局那组一样。
          熔断是并集——平台级熔断租户配置解除不掉，因此这里的场景清单可能比该租户自己配的多。
        </p>
      </Panel>

      <Panel title="按租户用量" class="usage-panel">
        <template #meta>
          <span class="panel-note">{{ usageMeta }}</span>
        </template>

        <p class="panel-desc">
          用量是当前占了多少，上限是最多能用多少，两者分开取：把用量当上限画进度条、或把上限当已用量告警，
          都会让运维做出反向判断。
        </p>

        <div v-if="usageLoading" class="usage-skeleton">
          <div class="skeleton-row" v-for="n in 3" :key="n">
            <span class="skeleton-line w-24"></span>
            <span class="skeleton-line w-40"></span>
          </div>
        </div>

        <div v-else-if="usageError" class="note-line danger table-note">
          {{ usageError }}
          <button class="note-action" type="button" @click="loadUsage">重试</button>
        </div>

        <div v-else-if="!usageRows.length" class="state-block table-note">
          <p class="state-title">没有可查用量的租户</p>
          <p class="state-desc">准入名单与覆盖项里都还没有租户，先配一个租户再来核对用量。</p>
        </div>

        <template v-else>
          <el-table :data="usageRows" class="usage-table">
            <el-table-column prop="tenantId" label="租户" width="140">
              <template #default="{ row }"><span class="mono">{{ row.tenantId }}</span></template>
            </el-table-column>

            <el-table-column label="节点用量" min-width="260">
              <template #default="{ row }">
                <!-- 用量不可得时只给结论，不画条：条的长度是"占了多少"的断言，
                     而数不出来时任何长度都是编的 -->
                <div v-if="!row.usageAvailable" class="usage-unavailable">
                  <span class="usage-value">不可用</span>
                  <span class="usage-hint">{{ row.usageNote || '当前存储实现不支持按租户统计' }}</span>
                </div>
                <div v-else class="usage-cell">
                  <div class="usage-figure">
                    <span class="usage-value tnum">{{ num(row.usedNodes) }}</span>
                    <span class="usage-limit tnum">/ {{ num(row.maxNodes) }}</span>
                    <span class="usage-pct tnum" :class="'tone-' + row.tone">{{ row.percentText }}</span>
                  </div>
                  <div class="usage-bar" :class="'tone-' + row.tone">
                    <span class="usage-fill" :style="{ transform: 'scaleX(' + row.ratio + ')' }"></span>
                  </div>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="任务用量" width="200">
              <template #default="{ row }">
                <div v-if="row.usedTasks === null || row.usedTasks === undefined" class="usage-unavailable">
                  <span class="usage-value">未提供</span>
                  <span class="usage-hint">任务类型目录或存储计数不支持</span>
                </div>
                <div v-else class="usage-cell">
                  <div class="usage-figure">
                    <span class="usage-value tnum">{{ num(row.usedTasks) }}</span>
                    <span class="usage-limit tnum">/ {{ num(row.maxTasks) }}</span>
                  </div>
                </div>
              </template>
            </el-table-column>
          </el-table>

          <p class="foot-note">
            「不可用」不等于 0：它表示存储实现数不出这个租户的点数，此时不回落全库数、也不按 0 处理——
            按 0 显示会让人以为配额还宽裕。任务数需要接单场景的 task 类型目录，当前条件不满足时同样给「未提供」。
          </p>
        </template>
      </Panel>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import MetaRow from '@/components/MetaRow.vue'
import Panel from '@/components/Panel.vue'
import StatusDot from '@/components/StatusDot.vue'
import { tenantsApi } from '@/api'
import { CODE } from '@/utils/constants'
import { num } from '@/utils/format'
import { enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 租户守卫运维视图：名单、熔断、配额上限，全部只读。
 *
 * 只读是后端的边界，不是这一页偷懒：写操作要处理并发覆盖与回滚，改错名单比看不见名单更危险。
 * 这一页的价值是回答「当前到底生效的是什么」——环境变量与 YAML 注入之后，没有第二处可核对。
 *
 * 令牌只在内存里：不进 localStorage、不进日志、不写进 URL。刷新后重填是刻意的代价，
 * 换来的是一条被 XSS 或截图带走的长期凭据不会存在。
 */
const rootEl = ref(null)
const enterGate = createOnceGate()
const internalToken = ref('')
const loading = ref(false)
const loaded = ref(false)
const denied = ref(false)
const loadError = ref('')
const skeletonVisible = ref(false)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const readonlyNote = '只读视图，不提供写入与清理入口'

const guards = reactive({
  allowlist: { tenantIds: [], enabled: false },
  blocklist: { sceneIds: [], ips: [] },
  quotaDefault: {},
  tenants: {}
})

const allowlist = computed(() => guards.allowlist)
const blocklist = computed(() => guards.blocklist)
const blockedSceneCount = computed(() => (guards.blocklist.sceneIds || []).length)

const QUOTA_FIELDS = [
  { key: 'maxScenes', label: '场景数', hint: '加载期拒绝' },
  { key: 'maxNodes', label: '图节点数', hint: '写入拒绝' },
  { key: 'maxEventsPerMin', label: '事件/分钟', hint: '超限限流' },
  { key: 'maxLimit', label: '单次查询条数', hint: '超限收敛' },
  { key: 'maxTasks', label: '并行任务数', hint: '发布拒绝' }
]

const quotaDefaultCells = computed(() =>
  QUOTA_FIELDS.map((f) => ({ ...f, value: guards.quotaDefault?.[f.key] ?? '-' }))
)

// 只渲染后端真给了的租户：这个 key 集合来自覆盖项配置，和准入名单不是一回事，
// 把两者混在一张表里会让人以为名单里的租户都在这儿。
const tenantRows = computed(() =>
  Object.entries(guards.tenants || {}).map(([tenantId, item]) => ({
    tenantId,
    hasQuotaOverride: !!item?.hasQuotaOverride,
    quota: item?.quota || {},
    blocklist: item?.blocklist || { sceneIds: [], ips: [] }
  }))
)

// —— 按租户用量（§4.18） ——
// 与名单、配额分开取：目标是「名单里的租户 + 配了覆盖项的租户」都能看用量，
// 所以两者取并集；只取名单会在名单为空（未启用）时一片空白，而那时覆盖项恰恰最需要核对。
const usageLoading = ref(false)
const usageError = ref('')
const usageByTenant = ref({})

const usageTenantIds = computed(() => {
  const ids = []
  for (const id of guards.allowlist.tenantIds || []) if (id && !ids.includes(id)) ids.push(id)
  for (const id of Object.keys(guards.tenants || {})) if (!ids.includes(id)) ids.push(id)
  return ids
})

/**
 * 上限来源的优先级：用量接口带回的 limits → guards 里该租户的生效配额 → 全局默认。
 *
 * 为什么要回落：limits 段依赖配额服务装配，没装配时后端给 null；这时若不回落，
 * 页面上「上限」一栏会全是空的，读的人会以为是租户没有上限，而实际上限一直都在。
 */
function limitsOf(tenantId) {
  const u = usageByTenant.value[tenantId]
  if (u?.limits) return u.limits
  const own = guards.tenants?.[tenantId]?.quota
  if (own && own.maxNodes != null) return own
  return guards.quotaDefault || {}
}

const usageRows = computed(() =>
  usageTenantIds.value
    .map((tenantId) => {
      const u = usageByTenant.value[tenantId]
      if (!u) return null
      const limits = limitsOf(tenantId)
      const maxNodes = limits?.maxNodes ?? null
      const maxTasks = limits?.maxTasks ?? null
      const usageAvailable = u.usageAvailable === true && u.usedNodes !== null && u.usedNodes !== undefined
      const ratio = usageAvailable && Number(maxNodes) > 0
        ? Math.min(1, Math.max(0, Number(u.usedNodes) / Number(maxNodes)))
        : 0
      // 档位只三档：接近上限才是真的要看，其余一律中性——把 30% 也染色会让颜色失去意义
      const tone = ratio >= 0.9 ? 'danger' : ratio >= 0.75 ? 'warn' : 'neutral'
      return {
        tenantId,
        usageAvailable,
        usageNote: u.usageNote || '',
        usedNodes: u.usedNodes,
        usedTasks: u.usedTasks ?? null,
        maxNodes,
        maxTasks,
        ratio,
        tone,
        // 0.45% 直接四舍五入成 "0%" 会让真实用量看着像没用，
        // 非零但不足 1% 时显式写「<1%」：0 与「有但很少」是两件事
        percentText: usageAvailable && Number(maxNodes) > 0
          ? (ratio > 0 && ratio < 0.01 ? '<1%' : Math.round(ratio * 100) + '%')
          : ''
      }
    })
    .filter(Boolean)
)

const usageMeta = computed(() => {
  if (usageLoading.value) return '加载中'
  if (usageError.value) return '未能读取'
  if (!usageRows.value.length) return '无可核对租户'
  const unavailable = usageRows.value.filter((r) => !r.usageAvailable).length
  if (!unavailable) return '共 ' + usageRows.value.length + ' 个租户'
  return usageRows.value.length + ' 个租户，其中 ' + unavailable + ' 个数不出来'
})

/** 逐个租户取用量。单个租户失败不影响其他租户出数，失败原因单独记在行上。 */
async function loadUsage() {
  const ids = usageTenantIds.value
  if (!ids.length) {
    usageByTenant.value = {}
    usageError.value = ''
    usageLoading.value = false
    return
  }
  usageLoading.value = true
  usageError.value = ''
  const token = internalToken.value.trim()
  const next = {}
  let answered = 0
  // 不并发打满：运维页面通常只有几个租户，串行更容易把失败的租户定位清楚
  for (const tenantId of ids) {
    try {
      next[tenantId] = await tenantsApi.usage(token, tenantId)
      answered += 1
    } catch (err) {
      // 单个租户失败：保留失败事实，不用别的租户的数顶替
      next[tenantId] = {
        tenantId,
        scope: 'tenant-usage',
        usedNodes: null,
        usageAvailable: false,
        usageNote: err?.userMessage || '这个租户的用量没能取出来',
        usedTasks: null
      }
    }
  }
  usageByTenant.value = next
  // 判据是「有没有拿到答复」，不是「有没有租户数得出来」：
  // usageAvailable=false 是有效答复（存储不支持），把它当成整块失败会让
  // 三个租户全数不出来时页面只剩一条报错，运维反而看不到"不可用"这个结论。
  usageError.value = answered > 0 ? '' : '所有租户的用量都没能取出来，请稍后重试。'
  usageLoading.value = false
}

function blockTextOf(row) {
  const scenes = row.blocklist?.sceneIds || []
  const ips = row.blocklist?.ips || []
  const parts = []
  if (scenes.length) parts.push('场景 ' + scenes.join('、'))
  if (ips.length) parts.push('地址 ' + ips.join('、'))
  return parts.length ? parts.join('；') : '无'
}

let skeletonTimer = null
function clearSkeletonTimer() {
  if (skeletonTimer) {
    clearTimeout(skeletonTimer)
    skeletonTimer = null
  }
}

async function load() {
  if (!internalToken.value.trim()) {
    // 空令牌不发请求：30003 的提示与「没填」不是一回事，直接发出去会把用户引到错的结论
    denied.value = false
    loaded.value = false
    loadError.value = ''
    return
  }
  loading.value = true
  denied.value = false
  loadError.value = ''
  // 骨架延迟 300ms：这类快照通常几十毫秒就回来，立刻显示骨架等于每次刷新闪一下
  clearSkeletonTimer()
  skeletonVisible.value = false
  skeletonTimer = setTimeout(() => {
    skeletonVisible.value = true
  }, 300)
  try {
    const data = await tenantsApi.guards(internalToken.value.trim())
    Object.assign(guards, {
      allowlist: { tenantIds: [], enabled: false, ...(data?.allowlist || {}) },
      blocklist: { sceneIds: [], ips: [], ...(data?.blocklist || {}) },
      quotaDefault: data?.quotaDefault || {},
      tenants: data?.tenants || {}
    })
    loaded.value = true
    dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm')
    // 名单与配额到位后才能算出「该查哪些租户」，所以用量必须排在它们之后
    await loadUsage()
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.page-head, .guard-summary, .guard-grid' })
      })
    }
  } catch (err) {
    // 令牌类错误单独成一态：它要的是「换通道」，不是「稍后重试」
    if (err?.code === CODE.INTERNAL_TOKEN_INVALID) {
      denied.value = true
      loaded.value = false
    } else {
      loadError.value = err?.userMessage || '租户配置没能取出来，请稍后重试。'
      loaded.value = false
    }
  } finally {
    clearSkeletonTimer()
    skeletonVisible.value = false
    loading.value = false
  }
}

onMounted(() => {
  // 首次进入不发请求：这一页没有令牌就什么也读不到，空跑一次只会先弹一个 30003
  dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm')
})

onBeforeUnmount(clearSkeletonTimer)
</script>

<style scoped>
.w-320 {
  width: 320px;
}
/* 骨架行里的灰块要有宽度才看得出形状；这两档与表格页的骨架同一组几何 */
.w-24 {
  width: 160px;
}
.w-40 {
  width: 240px;
}
.token-note {
  /* micro：令牌用途角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.intro-block {
  max-width: 640px;
}
.error-line {
  margin: 0 0 12px;
}
/* 令牌行用两列网格而不是 flex：输入框（含显示口令图标）宽度固定，
   flex 会把剩余宽度按比例分给按钮，按钮宽度随输入框内容浮动；
   网格让按钮拿到内容宽度，行宽分配不依赖输入框的长度 */
/* 必须写到 .tool-row .filters.token-filters 这一层：全局 .tool-row .filters 是 flex，
   同特异性下后写的规则才会生效，只写 .token-filters 会被它压住，按钮继续被挤 */
.tool-row .filters.token-filters {
  display: grid;
  grid-template-columns: 320px auto;
  align-items: center;
  gap: 8px;
}
.guard-skeleton {
  padding: 0;
}
.guard-summary {
  display: flex;
  flex-wrap: wrap;
  border-bottom: var(--line-1);
  padding-bottom: 16px;
  margin-bottom: 16px;
}
.sum-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 0 24px;
  border-left: 1px solid var(--ink-200);
}
.sum-item:first-child {
  border-left: none;
  padding-left: 0;
}
.sum-v {
  font-size: 20px;
  line-height: 28px;
  font-weight: 600;
  color: var(--ink-900);
}
.sum-k {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.guard-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.panel-desc {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  max-width: 560px;
}
.panel-note {
  /* micro：条数与口径角标 */
  font-size: 11px;
  line-height: 16px;
  font-weight: 400;
  color: var(--ink-500);
}
.chip-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.chip {
  padding: 2px 8px;
  border: var(--line-1);
  border-radius: var(--r-sm);
  background: var(--ink-100);
  color: var(--ink-700);
}
.field-k {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-700);
}
.field-empty {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.block-field {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 8px 0;
  border-top: 1px solid var(--ink-200);
}
.block-field:first-of-type {
  border-top: none;
}
.block-field .field-k {
  flex: 0 0 64px;
}
.quota-panel {
  margin-bottom: 12px;
}
.quota-row {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}
.quota-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-left: 12px;
  border-left: 1px solid var(--ink-200);
}
.quota-cell:first-child {
  border-left: none;
  padding-left: 0;
}
.quota-v {
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  color: var(--ink-900);
}
.quota-k {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-700);
}
.quota-h {
  /* micro：配额判定方式角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.tenant-table {
  margin: 0 16px;
}
.table-note {
  margin: 0 16px 12px;
}
.foot-note {
  margin: 12px 16px 0;
  padding-bottom: 16px;
  font-size: 12px;
  line-height: 18px;
  /* 口径脚注是运维判断数据可信度的依据，属可读文字 */
  color: var(--ink-500);
}
.usage-panel {
  margin-top: 12px;
}
.usage-skeleton {
  padding: 0;
}
.usage-table {
  margin: 0 16px;
}
.usage-cell {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.usage-figure {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.usage-value {
  font-size: 14px;
  line-height: 20px;
  font-weight: 600;
  color: var(--ink-900);
}
.usage-limit {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.usage-pct {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.usage-pct.tone-warn {
  color: var(--warn);
  font-weight: 600;
}
.usage-pct.tone-danger {
  color: var(--danger);
  font-weight: 600;
}
/* 进度条只动 transform（§5.7）：width 每帧触发布局 */
.usage-bar {
  height: 6px;
  border-radius: var(--r-full);
  background: var(--ink-100);
  overflow: hidden;
}
.usage-fill {
  display: block;
  height: 100%;
  border-radius: var(--r-full);
  background: var(--ink-400);
  transform-origin: left center;
  transform: scaleX(0);
}
.usage-bar.tone-warn .usage-fill {
  background: var(--warn);
}
.usage-bar.tone-danger .usage-fill {
  background: var(--danger);
}
.usage-unavailable {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.usage-unavailable .usage-value {
  color: var(--ink-500);
  font-weight: 500;
}
.usage-hint {
  /* micro：不可用原因角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  max-width: 320px;
}
@media (max-width: 1024px) {
  .guard-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .quota-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  /* 两列后每列首项都不该再有左侧分隔线，否则五格看起来被切成两半 */
  .quota-cell:nth-child(odd) {
    border-left: none;
    padding-left: 0;
  }
}
@media (max-width: 767px) {
  .tool-row .filters.token-filters {
    grid-template-columns: minmax(0, 1fr);
  }
  .w-320 {
    width: 100%;
  }
  .sum-item {
    padding: 0 12px;
  }
  .quota-row {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
