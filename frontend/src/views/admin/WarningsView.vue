<template>
  <div class="warnings page">
    <!-- 实时流区：新预警单次高亮淡入，不做循环脉冲 -->
    <transition-group name="fresh" tag="div" class="live-zone">
      <div v-for="w in notify.liveWarnings.slice(0, 3)" :key="w.warningId || w.occurredAt" class="live-item">
        <span class="live-dot" aria-hidden="true"></span>
        <div class="live-body">
          <div class="live-title">{{ w.title || '困难学生预警' }}</div>
          <div class="live-content">{{ w.content }}</div>
        </div>
        <span class="live-time">{{ relative(w.occurredAt) }}</span>
        <button class="link-btn" type="button" @click="dismiss(w)">收起</button>
      </div>
    </transition-group>

    <div class="tool-row">
      <div class="filters">
        <el-select v-model="query.status" placeholder="全部状态" clearable class="w-130">
          <el-option label="待处理" value="PENDING" />
          <el-option label="跟进中" value="FOLLOWING" />
          <el-option label="已关闭" value="CLOSED" />
        </el-select>
        <el-select v-model="query.level" placeholder="全部级别" clearable class="w-110">
          <el-option label="高" value="HIGH" />
          <el-option label="中" value="MEDIUM" />
          <el-option label="低" value="LOW" />
        </el-select>
        <el-button type="primary" @click="reload">查询</el-button>
        <el-button @click="openRules">规则管理</el-button>
      </div>
      <MetaRow :asOf="dataAsOf" :tone="notify.connected ? 'ok' : 'warn'" :status-text="notify.connected ? '实时接收中' : '连接中断，正在重连'" />
    </div>

    <div class="panel table-panel">
      <!-- 加载走骨架行，不盖整表蒙层：蒙层会把表头一起盖住，读不出是没数据还是在加载（§4.3） -->
      <div v-if="loading" class="table-skeleton">
        <div v-for="n in 5" :key="n" class="skeleton-row">
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-24"></span>
          <span class="skeleton-line w-32"></span>
        </div>
      </div>
      <!-- 错误态：发生了什么 + 现在能做什么 -->
      <div v-else-if="loadError" class="note-line danger table-note">
        {{ loadError }}
        <button class="note-action" type="button" @click="load">重试</button>
      </div>
      <!-- 空态：一句事实 + 下一步 -->
      <div v-else-if="!rows.length" class="state-block table-note">
        <p class="state-title">没有符合条件的预警</p>
        <p class="state-desc">换一个状态或级别筛选，或者清空条件看全部。新预警会实时出现在上方。</p>
      </div>
      <el-table v-else :data="rows">
        <el-table-column prop="warningId" label="预警号" width="100" sortable>
          <template #default="{ row }"><span class="mono">{{ row.warningId }}</span></template>
        </el-table-column>
        <el-table-column prop="studentName" label="学生" width="100" sortable />
        <el-table-column prop="className" label="班级" width="120" sortable />
        <el-table-column label="触发规则" min-width="160">
          <template #default="{ row }">{{ RULE_LABEL[row.ruleCode] || row.ruleCode }}</template>
        </el-table-column>
        <el-table-column label="级别" width="80">
          <template #default="{ row }">
            <StatusDot :tone="levelTone(row.level)" :text="LEVEL_TEXT[row.level] || '-'" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <StatusDot :tone="statusTone(row.status)" :text="WARNING_STATUS[row.status]?.label || '-'" />
          </template>
        </el-table-column>
        <el-table-column prop="occurredAt" label="发生时间" width="170" sortable>
          <template #default="{ row }"><span class="tnum">{{ row.occurredAt }}</span></template>
        </el-table-column>
        <el-table-column label="" width="180">
          <template #default="{ row }">
            <button class="link-btn" type="button" @click="openDetail(row)">详情</button>
            <button v-if="row.status !== 'CLOSED'" class="link-btn" type="button" @click="openFollow(row)">
              {{ row.status === 'PENDING' ? '跟进' : '再跟进' }}
            </button>
            <button v-if="row.status !== 'CLOSED'" class="link-btn" type="button" @click="closeWarning(row)">关闭</button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="query.page"
        v-model:page-size="query.size"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        class="pager"
        @size-change="reload"
        @current-change="load"
      />
      <p class="sort-note">排序只作用于本页 {{ rows.length }} 条，预警数据由服务端分页返回，接口没有排序参数。</p>
    </div>

    <el-drawer v-model="detailVisible" title="预警详情" size="380px">
      <!-- 详情三态：加载中 / 失败 / 正常 -->
      <div v-if="detailLoading" class="drawer-state">
        <span class="skeleton-line w-40"></span>
        <span class="skeleton-line w-32"></span>
        <span class="skeleton-line w-24"></span>
      </div>
      <div v-else-if="detailError" class="state-block">
        <p class="state-title">详情没能加载出来</p>
        <p class="state-desc">{{ detailError }}</p>
        <div class="state-actions">
          <el-button @click="openDetail(currentRow)">重新加载</el-button>
        </div>
      </div>
      <template v-else-if="detail">
        <div class="drawer-group">
          <div class="group-title">基本信息</div>
          <dl class="kv">
            <dt>预警号</dt><dd class="mono">{{ detail.warningId }}</dd>
            <dt>学生</dt><dd>{{ detail.studentName }}（{{ detail.studentId }}）</dd>
            <dt>班级</dt><dd>{{ detail.className }}</dd>
            <dt>规则</dt><dd>{{ RULE_LABEL[detail.ruleCode] || detail.ruleCode }}</dd>
            <dt>状态</dt><dd>{{ WARNING_STATUS[detail.status]?.label }}</dd>
            <dt>发生时间</dt><dd class="tnum">{{ detail.occurredAt }}</dd>
          </dl>
        </div>

        <div class="drawer-group">
          <div class="group-title">触发明细（最近 3 个自然日，不含当日）</div>
          <el-table :data="detailRows" size="small">
            <el-table-column prop="day" label="日期" />
            <el-table-column prop="amount" label="消费金额（元）" />
          </el-table>
        </div>

        <div class="drawer-group">
          <div class="group-title">跟进记录</div>
          <ul class="follow-list">
            <li v-for="f in detail.followUps || []" :key="f.followUpId" class="follow-item">
              <div class="follow-remark">{{ f.remark }}</div>
              <div class="follow-meta">{{ f.createdAt }} / {{ f.operator }} / 下次跟进 {{ f.nextFollowAt || '-' }}</div>
            </li>
            <li v-if="!(detail.followUps || []).length" class="empty-note">还没有跟进记录，点上方「跟进」写下第一次联系结果</li>
          </ul>
        </div>
      </template>
    </el-drawer>

    <el-dialog v-model="followVisible" title="填写跟进记录" width="440px">
      <el-form :model="followForm" label-width="90px">
        <el-form-item label="跟进说明">
          <el-input v-model="followForm.remark" type="textarea" :rows="3" maxlength="200" show-word-limit placeholder="例如：已电话联系学生与家长，安排学业辅导" />
        </el-form-item>
        <el-form-item label="下次跟进">
          <el-date-picker v-model="followForm.nextFollowAt" type="datetime" placeholder="选择时间" class="w-full" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="followVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitFollow">提交</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rulesVisible" title="预警规则" width="640px">
      <el-table :data="rules" size="small">
        <el-table-column prop="ruleCode" label="规则码" width="170">
          <template #default="{ row }"><span class="mono">{{ row.ruleCode }}</span></template>
        </el-table-column>
        <el-table-column prop="ruleName" label="名称" min-width="150" />
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <el-switch v-model="row.enabled" size="small" />
          </template>
        </el-table-column>
        <el-table-column label="参数" min-width="200">
          <template #default="{ row }"><span class="dim mono">{{ JSON.stringify(row.params) }}</span></template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="rulesVisible = false">关闭</el-button>
        <el-button type="primary" @click="saveRules">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import MetaRow from '@/components/MetaRow.vue'
import StatusDot from '@/components/StatusDot.vue'
import { realtimeApi } from '@/api'
import { useNotifyStore } from '@/stores/notify'
import { WARNING_STATUS, CODE } from '@/utils/constants'
import { relative } from '@/utils/format'
import { highlightRow } from '@/motion'
import dayjs from 'dayjs'

const notify = useNotifyStore()
const RULE_LABEL = { LOW_CONSUME_3D: '连续 3 天低消费', FAIL_COURSE_2: '不及格课程 ≥2 门', LIB_ABSENT_14D: '连续 14 天未入馆' }
const LEVEL_TEXT = { HIGH: '高', MEDIUM: '中', LOW: '低' }

// 语义映射唯一合法：高危/失败→danger，待处理/跟进中→warn，已关闭→ok
const levelTone = (lv) => (lv === 'HIGH' ? 'danger' : lv === 'MEDIUM' ? 'warn' : 'neutral')
const statusTone = (s) => ({ PENDING: 'warn', FOLLOWING: 'warn', CLOSED: 'ok' }[s] || 'neutral')

const query = reactive({ page: 1, size: 20, status: '', level: '' })
const rows = ref([])
const total = ref(0)
const loading = ref(false)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm:ss'))

const detailVisible = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const currentRow = ref(null)
const loadError = ref('')
const followVisible = ref(false)
const followTarget = ref(null)
const followForm = reactive({ remark: '', nextFollowAt: '' })
const submitting = ref(false)

const rulesVisible = ref(false)
const rules = ref([])

const detailRows = computed(() => {
  const d = detail.value?.detail
  if (!d?.days) return []
  return d.days.map((day, i) => ({ day, amount: d.amounts?.[i] ?? '-' }))
})

function dismiss(w) {
  const i = notify.liveWarnings.indexOf(w)
  if (i >= 0) notify.liveWarnings.splice(i, 1)
}

async function load() {
  loading.value = true
  loadError.value = ''
  const prevTop = rows.value[0]?.warningId
  try {
    const page = await realtimeApi.warnings({ ...query })
    rows.value = page.records || []
    total.value = page.total || 0
    dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm:ss')
    // 有新预警插到最前面时高亮一次，告诉用户「这一行是新的」；
    // 分页与筛选导致的整体替换不算新增，那时不闪（§5.3 列表增删）
    if (rows.value.length && rows.value[0]?.warningId !== prevTop && prevTop !== undefined) {
      requestAnimationFrame(() => {
        const first = document.querySelector('.table-panel .el-table__body tbody tr')
        if (first) highlightRow(first, { duration: 200 })
      })
    }
  } catch (err) {
    if (err?.code) console.warn('[warnings] 加载失败 code=' + err.code)
    // 表格级失败就地显示并给重试，不弹 toast
    loadError.value = err?.userMessage || '预警没能加载出来，请稍后重试。'
  } finally {
    loading.value = false
  }
}
function reload() {
  query.page = 1
  load()
}

async function openDetail(row) {
  if (!row) return
  currentRow.value = row
  detailVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  try {
    detail.value = await realtimeApi.warningDetail(row.warningId)
  } catch (err) {
    if (err?.code) console.warn('[warnings] 详情加载失败 code=' + err.code)
    // 抽屉内就地报错并给重试：这是区块级失败，不该用 toast 打发（§4.7）
    detailError.value = err?.userMessage || '请稍后重试，或者关掉抽屉重新打开。'
  } finally {
    detailLoading.value = false
  }
}

function openFollow(row) {
  followTarget.value = row
  followForm.remark = ''
  followForm.nextFollowAt = ''
  followVisible.value = true
}

async function submitFollow() {
  if (!followForm.remark.trim()) {
    ElMessage.warning('请先填写跟进说明')
    return
  }
  submitting.value = true
  try {
    await realtimeApi.follow(followTarget.value.warningId, {
      remark: followForm.remark,
      nextFollowAt: followForm.nextFollowAt ? dayjs(followForm.nextFollowAt).format('YYYY-MM-DD HH:mm:ss') : undefined,
      version: detail.value?.version || 1
    })
    ElMessage.success('已记录跟进，状态更新为跟进中')
    followVisible.value = false
    load()
  } catch (err) {
    if (err?.code === CODE.STATE_ILLEGAL) ElMessage.warning('该预警已关闭，无法再跟进')
    else if (err?.code === CODE.SCOPE_DENIED) ElMessage.error('只能处理本人负责范围内的学生')
    else ElMessage.error(err?.userMessage || '提交失败')
  } finally {
    submitting.value = false
  }
}

async function closeWarning(row) {
  try {
    await ElMessageBox.confirm('关闭后不能再跟进该预警。', '关闭预警', { type: 'warning', confirmButtonText: '关闭' })
  } catch {
    return
  }
  /* version 必须取列表里这一行的实际值，不能写死 1。
   * 后端用它做乐观锁：跟进过一次的预警 version 已经大于 1，
   * 再拿 1 去关闭会返回 40005「版本冲突」，用户点几次都关不掉，
   * 而提示只有一句「关闭失败」，看不出该刷新。 */
  try {
    await realtimeApi.close(row.warningId, { remark: '已处理完毕', version: row.version ?? 1 })
    ElMessage.success('预警已关闭')
    load()
  } catch (err) {
    if (err?.code === 40005) {
      ElMessage.warning('这条预警已被别人处理过，列表已刷新，请重新确认后再关。')
      load()
      return
    }
    ElMessage.error(err?.userMessage || '关闭失败')
  }
}

async function openRules() {
  rulesVisible.value = true
  try {
    rules.value = await realtimeApi.getRules()
  } catch {
    rules.value = []
  }
}
async function saveRules() {
  try {
    await realtimeApi.updateRules(rules.value)
    ElMessage.success('已保存，规则将在 1 分钟内生效')
    rulesVisible.value = false
  } catch (err) {
    ElMessage.error(err?.userMessage || '保存失败')
  }
}

const timer = setInterval(() => load(), 30000)

onMounted(() => {
  notify.bind()
  load()
})
onUnmounted(() => {
  clearInterval(timer)
})
</script>

<style scoped>
.w-130 { width: 130px; }
.w-110 { width: 110px; }
.live-zone {
  margin-bottom: 12px;
}
.live-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 8px;
  border: var(--line-1);
  border-left: 2px solid var(--danger);
  border-radius: 0 var(--r-md) var(--r-md) 0;
  background: var(--card);
}
.live-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--danger);
  flex: 0 0 6px;
}
.live-body {
  flex: 1;
  min-width: 0;
}
.live-title {
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
}
.live-content {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.live-time {
  /* micro：相对时间戳 */
  font-size: 11px;
  line-height: 16px;
  /* 预警时间是可读信息，决定「这条还要不要跟进」（§2.2） */
  color: var(--ink-500);
  flex: 0 0 auto;
}
.link-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  cursor: pointer;
  padding: 0 8px 0 0;
}
.link-btn:hover {
  color: var(--accent-hover);
}
.table-panel {
  padding: 0 0 12px;
}
.sort-note {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.pager {
  justify-content: flex-end;
  padding: 12px 16px 0;
}
.dim {
  /* micro：参数摘要角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
/* 表格四态：骨架行高与真实行一致，加载完成时不跳变 */
.table-skeleton {
  padding: 0 16px;
}
.table-note {
  margin: 0 16px 12px;
}
.w-full {
  width: 100%;
}
.drawer-state {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 8px 0;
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
.drawer-group {
  padding-top: 16px;
}
.group-title {
  /* micro：分组角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  margin-bottom: 8px;
}
.kv {
  display: grid;
  grid-template-columns: 72px 1fr;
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
}
.follow-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.follow-item {
  padding: 8px 0;
  border-bottom: var(--line-1);
}
.follow-item:last-child {
  border-bottom: none;
}
.follow-remark {
  font-size: 13px;
  line-height: 20px;
}
.follow-meta {
  /* micro：跟进时间与操作人角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
  margin-top: 2px;
}
/* 新预警入场：200ms 淡入 + 4px 上移；退场 150ms，快于入场（§5.2） */
.fresh-enter-active {
  transition: opacity var(--dur-2) var(--ease-out), transform var(--dur-2) var(--ease-out);
}
.fresh-leave-active {
  transition: opacity 150ms var(--ease-out);
}
.fresh-enter-from {
  opacity: 0;
  transform: translateY(-4px);
}
.fresh-leave-to {
  opacity: 0;
}
</style>
