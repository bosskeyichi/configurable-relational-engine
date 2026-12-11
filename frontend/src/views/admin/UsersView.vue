<template>
  <div ref="rootEl" class="users page">
    <header class="page-head">
      <div>
        <h1>用户与权限</h1>
        <p class="head-note">角色决定可见页面，数据范围决定可见数据，两者都由后端强制</p>
      </div>
      <MetaRow :as-of="dataAsOf" />
    </header>

    <div class="tool-row">
      <div class="filters">
        <el-input v-model="query.keyword" placeholder="账号或姓名" clearable class="w-160" @keyup.enter="reload" />
        <el-select v-model="query.roleCode" placeholder="全部角色" clearable class="w-130">
          <el-option label="学生" value="STUDENT" />
          <el-option label="教师" value="TEACHER" />
          <el-option label="辅导员" value="COUNSELOR" />
          <el-option label="管理员" value="ADMIN" />
        </el-select>
        <el-select v-model="query.status" placeholder="全部状态" clearable class="w-110">
          <el-option label="启用" :value="1" />
          <el-option label="禁用" :value="0" />
        </el-select>
        <el-button type="primary" @click="reload">查询</el-button>
      </div>
    </div>

    <Panel title="账号" flush>
      <template #meta>
        <span class="panel-note">共 {{ total }} 个账号</span>
      </template>

      <div v-if="loading" class="table-skeleton">
        <div v-for="n in 5" :key="n" class="skeleton-row">
          <span class="skeleton-line w-16"></span>
          <span class="skeleton-line w-24"></span>
          <span class="skeleton-line w-32"></span>
        </div>
      </div>
      <div v-else-if="loadError" class="note-line danger table-note">
        {{ loadError }}
        <button class="note-action" type="button" @click="load">重试</button>
      </div>
      <div v-else-if="!rows.length" class="state-block table-note">
        <p class="state-title">没有符合条件的账号</p>
        <p class="state-desc">换一个关键词或角色筛选，或者清空条件看全部账号。</p>
      </div>
      <template v-else>
        <el-table :data="rows">
          <el-table-column prop="userId" label="用户 ID" width="100" sortable>
            <template #default="{ row }"><span class="mono">{{ row.userId }}</span></template>
          </el-table-column>
          <el-table-column prop="account" label="账号" width="130" sortable>
            <template #default="{ row }"><span class="mono">{{ row.account }}</span></template>
          </el-table-column>
          <el-table-column prop="name" label="姓名" width="110" sortable />
          <el-table-column prop="roleCode" label="角色" width="100" sortable>
            <template #default="{ row }">{{ ROLE_LABEL[row.roleCode] || row.roleCode }}</template>
          </el-table-column>
          <el-table-column label="数据范围" width="160">
            <template #default="{ row }">{{ row.scopeType }}{{ row.scopeValue ? ':' + row.scopeValue : '' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <StatusDot :tone="row.status === 1 ? 'ok' : 'danger'" :text="row.status === 1 ? '启用' : '禁用'" />
            </template>
          </el-table-column>
          <el-table-column prop="lastLoginAt" label="最近登录" width="170" sortable>
            <template #default="{ row }"><span class="tnum">{{ formatLoginAt(row.lastLoginAt) }}</span></template>
          </el-table-column>
          <el-table-column label="" width="180">
            <template #default="{ row }">
              <button class="link-btn" type="button" @click="toggleStatus(row)">{{ row.status === 1 ? '禁用' : '启用' }}</button>
              <button class="link-btn" type="button" @click="forceLogout(row)">强制下线</button>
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
        <p class="sort-note">排序只作用于本页 {{ rows.length }} 条，账号数据由服务端分页返回，接口没有排序参数。</p>
      </template>
    </Panel>

    <Panel class="perm-panel" title="角色权限点">
      <template #meta>
        <span class="panel-note">只读 · 清单是系统全部权限点，不是该角色已授权的</span>
      </template>

      <el-tabs v-model="activeRole">
        <el-tab-pane v-for="r in ROLES" :key="r.code" :label="r.label" :name="r.code" />
      </el-tabs>

      <p class="perm-notice">权限点编辑需要后端提供角色已有权限查询接口，当前只读。</p>
      <p class="perm-notice">
        下面列的是系统里存在的权限点，不是「{{ roleLabel }}现在拥有哪些」：
        接口只提供按角色写入，没有按角色读取的入口。没有真实回显就摆复选框，
        勾出来的是一份编造的授权集合，点一次保存就会把该角色裁剪成这份集合。
      </p>

      <!-- 权限点按行展示并带中文说明：只列英文码，读的人要先去查文档才知道这一行是什么 -->
      <ul class="perm-list">
        <li v-for="p in ALL_PERMS" :key="p.code" class="perm-row">
          <div class="perm-main">
            <div class="perm-name">{{ p.name }}</div>
            <div class="perm-code mono">{{ p.code }}</div>
          </div>
        </li>
      </ul>

      <div class="perm-foot">
        <span class="panel-note">共 {{ ALL_PERMS.length }} 个权限点；保存按钮在接入角色已有权限查询后开放</span>
        <el-button type="primary" disabled>保存权限</el-button>
      </div>
    </Panel>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import MetaRow from '@/components/MetaRow.vue'
import StatusDot from '@/components/StatusDot.vue'
import Panel from '@/components/Panel.vue'
import { authApi } from '@/api'
import { enterStagger } from '@/motion'
import { createOnceGate } from '@/utils/motionSession'
import dayjs from 'dayjs'

/**
 * 用户与权限：账号表可操作，角色权限点区只读。
 *
 * 四态（规范 §4.5–4.7）：表格走骨架 / 空 / 错误 / 正常；权限面板不发起请求，
 * 它展示的是系统全部权限点，不涉及接口失败态。
 * 动效：首屏一处 enterStagger，仅覆盖标题与两张面板。
 */
const ROLE_LABEL = { STUDENT: '学生', TEACHER: '教师', COUNSELOR: '辅导员', ADMIN: '管理员' }
const ROLES = [
  { code: 'STUDENT', label: '学生' },
  { code: 'TEACHER', label: '教师' },
  { code: 'COUNSELOR', label: '辅导员' },
  { code: 'ADMIN', label: '管理员' }
]

// 权限点带中文说明：只列英文码，读的人要先去查文档才知道勾了什么
const ALL_PERMS = [
  { code: 'user:profile:read', name: '查看个人档案' },
  { code: 'user:portrait:self', name: '查看本人画像' },
  { code: 'user:student:list', name: '查看学生列表' },
  { code: 'user:warning:follow', name: '跟进学生预警' },
  { code: 'auth:user:list', name: '查看账号列表' },
  { code: 'data:overview', name: '查看数据总览' },
  { code: 'data:job:trigger', name: '手动触发批处理' },
  { code: 'graph:graph:read', name: '查询关系图' },
  { code: 'graph:recommend:read', name: '查看推荐结果' },
  { code: 'realtime:warning:list', name: '查看实时预警' },
  { code: 'ai:nl2sql:use', name: '使用数据问答' },
  { code: 'ai:report:weekly', name: '生成周报' },
  { code: 'analytics:screen', name: '查看数据大屏' },
  { code: 'analytics:export', name: '导出数据' },
  { code: 'notify:read', name: '接收通知' },
  { code: 'notify:admin', name: '管理通知' }
]

const rootEl = ref(null)
// 首屏编排只播一次：查询与翻页都走 load()，不能每次都重放（§5.1）
const enterGate = createOnceGate()
const query = reactive({ page: 1, size: 20, keyword: '', roleCode: '', status: undefined })
const rows = ref([])
const total = ref(0)
const loading = ref(true)
const loadError = ref('')
const activeRole = ref('STUDENT')
const roleLabel = computed(() => ROLE_LABEL[activeRole.value] || activeRole.value)
const dataAsOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))

/* 后端返回带微秒的 ISO 时间串，直接铺进表格会折成两行。
 * 展示只需要到秒；解析失败时保留原串，不把异常吞成空白。 */
function formatLoginAt(value) {
  if (!value) return '-'
  const d = dayjs(value)
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm:ss') : value
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const page = await authApi.adminUsers({ ...query })
    rows.value = page.records || []
    total.value = page.total || 0
    dataAsOf.value = dayjs().format('YYYY-MM-DD HH:mm')
  } catch (err) {
    if (err?.code) console.warn('[users] 加载失败 code=' + err.code)
    loadError.value = err?.userMessage || '账号列表没能加载出来，请稍后重试。'
  } finally {
    loading.value = false
    if (enterGate.shouldPlay()) {
      requestAnimationFrame(() => {
        if (rootEl.value) enterStagger(rootEl.value, { selector: '.page-head, .panel' })
      })
    }
  }
}
function reload() {
  query.page = 1
  load()
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  try {
    await ElMessageBox.confirm(
      next === 0 ? '禁用后该账号的所有登录会话会立即失效。' : '启用后该账号可以重新登录。',
      next === 0 ? '禁用账号' : '启用账号',
      { type: 'warning', confirmButtonText: next === 0 ? '禁用' : '启用' }
    )
  } catch {
    return
  }
  try {
    await authApi.setUserStatus(row.userId, next)
    row.status = next
    ElMessage.success('已更新')
  } catch (err) {
    ElMessage.error(err?.userMessage || '操作失败')
  }
}

async function forceLogout(row) {
  try {
    await ElMessageBox.confirm('该用户的所有会话会立即下线，需要重新登录。', '强制下线 ' + row.name, {
      type: 'warning',
      confirmButtonText: '下线'
    })
  } catch {
    return
  }
  try {
    const res = await authApi.forceLogout(row.userId)
    ElMessage.success('已下线 ' + (res?.kickedSessions ?? 0) + ' 个会话')
  } catch (err) {
    ElMessage.error(err?.userMessage || '操作失败')
  }
}

onMounted(load)
</script>

<style scoped>
.w-160 {
  width: 160px;
}
.w-130 {
  width: 130px;
}
.w-110 {
  width: 110px;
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
.link-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  cursor: pointer;
  padding: 0 8px 0 0;
  transition: color var(--dur-1) var(--ease-out);
}
.link-btn:hover {
  color: var(--accent-hover);
}
.panel-note {
  /* micro：账号数量与已选数量角标 */
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.perm-panel {
  margin-top: 16px;
}
.perm-list {
  list-style: none;
  margin: 4px 0 0;
  padding: 0;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 0 24px;
}
.perm-notice {
  margin: 8px 0 12px;
  font-size: 12px;
  line-height: 19px;
  color: var(--ink-500);
}
.perm-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
  border-bottom: var(--line-1);
}
.perm-main {
  min-width: 0;
}
.perm-name {
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-900);
}
.perm-code {
  color: var(--ink-500);
}
.perm-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 16px;
}
</style>
