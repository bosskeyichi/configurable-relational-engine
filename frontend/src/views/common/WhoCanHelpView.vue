<template>
  <div class="who-page page-narrow">
    <header class="page-head">
      <div>
        <h1>谁能帮我</h1>
        <p class="head-note">说清要做的事，按图上的关系找人；推荐理由与关系证据都能逐条核对</p>
      </div>
      <MetaRow :note="result ? '命中 ' + (result.total ?? 0) + ' 人' : '只读检索，不改动任何数据'" />
    </header>

    <Panel title="按一句话找人">
      <form class="ask-form" @submit.prevent="search">
        <el-input
          v-model="question"
          class="ask-input"
          :placeholder="questionHint"
          maxlength="120"
          clearable
          @keyup.enter.prevent="search"
        />
        <el-button type="primary" native-type="submit" :loading="loading">找人</el-button>
      </form>
      <p v-if="fieldMsg" class="field-msg">{{ fieldMsg }}</p>
      <p class="form-note">
        先匹配人的姓名、岗位与专长，再沿实体关系反查和它相连的人；同样的问法两次结果一致。
      </p>
    </Panel>

    <div v-if="loading" class="state-block">
      <h2 class="state-title">正在按关系找人…</h2>
      <p class="state-desc">这一句会先在人的属性里找，再沿图上的关系把相连的人带出来。</p>
    </div>

    <!-- 失败与空结果分开：把请求失败说成「没人匹配」会让人以为数据里真没有 -->
    <div v-else-if="error" class="state-block">
      <h2 class="state-title">这次没查成</h2>
      <p class="state-desc">{{ error }}</p>
      <div class="state-actions">
        <el-button @click="search">重试</el-button>
      </div>
    </div>

    <div v-else-if="!result" class="state-block">
      <h2 class="state-title">还没有查询</h2>
      <p class="state-desc">写一句你要做的事再点找人。空结果和查询失败是两回事，失败会单独说明原因。</p>
    </div>

    <div v-else-if="!result.items?.length" class="state-block">
      <h2 class="state-title">没有匹配的人</h2>
      <p class="state-desc">{{ result.hint || '换个说法试试，比如直接说部门名、项目名或技能名。' }}</p>
    </div>

    <section v-else class="who-list">
      <article v-for="p in result.items" :key="p.globalId" class="who-card">
        <header class="wc-head">
          <div class="wc-id">
            <h2 class="wc-name">{{ p.name || p.globalId }}</h2>
            <span class="wc-type">{{ p.label }}</span>
          </div>
          <span class="wc-rel tnum">{{ p.relationCount ?? 0 }} 条关系</span>
        </header>

        <ul v-if="p.reasons?.length" class="wc-reasons">
          <li v-for="(r, i) in p.reasons" :key="i">{{ r }}</li>
        </ul>
        <p v-else class="wc-none">这个人没有可展示的匹配理由。</p>

        <!-- 打个招呼：跳到消息页并带上对方账号。
             带的是 account 而不是 globalId：globalId 是图节点标识（如 S:20210002），
             消息接口认的是账号主键，两者不能混用。 -->
        <div class="wc-actions">
          <el-button size="small" @click="greet(p)">打个招呼</el-button>
        </div>

        <div class="wc-ev">
          <button
            type="button"
            class="ev-toggle"
            :disabled="!p.evidence?.length"
            :aria-expanded="expanded[p.globalId] ? 'true' : 'false'"
            @click="toggle(p.globalId)"
          >
            {{ evidenceLabel(p) }}
          </button>
          <ul v-if="expanded[p.globalId] && p.evidence?.length" class="ev-list">
            <li v-for="(e, i) in p.evidence" :key="i" class="ev-row">
              <span class="ev-rel">{{ e.relationLabel || e.relation }}</span>
              <span class="ev-arrow" aria-hidden="true">→</span>
              <span class="ev-target">{{ e.targetName || e.targetType }}</span>
              <span v-if="e.targetType" class="ev-type">{{ e.targetType }}</span>
            </li>
          </ul>
          <p v-if="expanded[p.globalId] && p.evidence?.length" class="ev-note">
            证据最多列 5 条，全部关系数见卡片右上角。
          </p>
        </div>
      </article>

      <p v-if="result.total > result.items.length" class="list-note">
        命中 {{ result.total }} 人，这里只列相关度最高的 {{ result.items.length }} 人；把问题说得更具体能收窄范围。
      </p>
    </section>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import Panel from '@/components/Panel.vue'
import MetaRow from '@/components/MetaRow.vue'
import { whoApi } from '@/api'
import { useSceneUi } from '@/stores/sceneUi'

/**
 * 问题驱动找人：一句自然语言问题 → 几个人 + 可核对的关系理由。
 * 与影响力榜的分工是「谁显眼」和「这件事找谁」，所以这里不排序、不画像，
 * 只把接口给的理由与证据原样展示——理由由图上真实关系生成，页面不补写。
 */
/* 示例问句按当前场景给：同一句「谁会做课程关系推荐」出现在医院端，
 * 会让人以为页面拿错了业务域。场景没取到时按默认的校园场景给。 */
const QUESTION_EXAMPLE = {
  campus: '谁会做课程关系推荐',
  enterprise: '谁能接手这个项目',
  hospital: '谁会看心血管',
}
const { sceneId } = useSceneUi()
const exampleQuestion = computed(() => QUESTION_EXAMPLE[sceneId.value] || QUESTION_EXAMPLE.campus)
const questionHint = computed(() => '例如：' + exampleQuestion.value)

const question = ref('')
const loading = ref(false)
const error = ref('')
const fieldMsg = ref('')
const result = ref(null)
/* 展开状态按 globalId 记：按下标记会在换一批结果后错位，展开的卡里出现别人的证据。 */
const expanded = ref({})

function toggle(globalId) {
  expanded.value[globalId] = !expanded.value[globalId]
}

function evidenceLabel(p) {
  const n = p.evidence?.length || 0
  if (!n) return '暂无关系证据'
  return expanded.value[p.globalId] ? '收起关系证据' : '展开关系证据（' + n + '）'
}

const router = useRouter()

/**
 * 跳到消息页并带上对方账号。
 *
 * <p>从 globalId 里取原始 id：图节点标识形如 {@code S:20210002}，
 * 冒号后面就是账号。消息接口认账号，不认图节点 id，两者混用会查不到人。
 *
 * <p>找不到冒号时整串当账号——某些租户的 gid 不带前缀。
 */
function greet(person) {
  const gid = String(person?.globalId || '')
  const account = gid.includes(':') ? gid.split(':').pop() : gid
  if (!account) return
  router.push({ path: '/messages', query: { peerAccount: account, peerName: person?.name || account } })
}

async function search() {
  const text = question.value.trim()
  if (!text) {
    fieldMsg.value = '先写一句你要做的事，比如「' + exampleQuestion.value + '」'
    return
  }
  fieldMsg.value = ''
  loading.value = true
  error.value = ''
  try {
    const data = await whoApi.whoCanHelp(text)
    result.value = data || { total: 0, items: [] }
    // 新结果一律收起：沿用上一次的展开状态会让卡片显示与当前人无关的证据
    expanded.value = {}
  } catch (err) {
    result.value = null
    error.value = err?.userMessage || '接口没有返回结果，稍后再试'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.who-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.ask-form {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ask-input {
  flex: 1;
  min-width: 0;
}
.field-msg {
  margin: 8px 0 0;
  color: var(--danger);
  font-size: 12px;
  line-height: 18px;
}
.form-note {
  margin: 8px 0 0;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}

.who-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.who-card {
  padding: 16px;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-lg);
  background: var(--card);
}
.wc-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}
.wc-id {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}
.wc-name {
  margin: 0;
  font-size: 16px;
  line-height: 24px;
  font-weight: 600;
  color: var(--ink-900);
}
.wc-type {
  color: var(--ink-500);
  /* micro：实体类型是角标级信息，不该和姓名抢字号 */
  font-size: 11px;
  line-height: 16px;
}
.wc-rel {
  flex-shrink: 0;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}
.wc-reasons {
  margin: 8px 0 0;
  padding-left: 16px;
  color: var(--ink-700);
  font-size: 13px;
  line-height: 20px;
}
.wc-none {
  margin: 8px 0 0;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}

.wc-actions {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 12px;
}

.wc-ev {
  margin-top: 12px;
}
.ev-toggle {
  padding: 0;
  border: 0;
  background: none;
  color: var(--ink-900);
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 3px;
}
.ev-toggle:disabled {
  color: var(--ink-500);
  cursor: default;
  text-decoration: none;
}
.ev-list {
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
  border-top: 1px solid var(--ink-100);
}
.ev-row {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
  padding: 4px 0;
  border-bottom: 1px solid var(--ink-100);
  font-size: 12px;
  line-height: 18px;
}
.ev-rel {
  color: var(--ink-900);
}
.ev-arrow {
  color: var(--ink-500);
}
.ev-target {
  color: var(--ink-700);
}
.ev-type {
  color: var(--ink-500);
  /* micro：关系证据里的类型后缀 */
  font-size: 11px;
  line-height: 16px;
}
.ev-note {
  margin: 4px 0 0;
  color: var(--ink-500);
  /* micro：证据条数与展开说明属于角标级信息 */
  font-size: 11px;
  line-height: 16px;
}
.list-note {
  margin: 0;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 18px;
}

@media (max-width: 767px) {
  /* 窄屏把输入与按钮竖排：横排时输入框被压到 200px 以下，长问题看不全 */
  .ask-form {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
