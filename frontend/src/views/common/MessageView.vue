<template>
  <div class="msg-page page">
    <header class="page-head">
      <div>
        <h1>{{ title }}</h1>
        <p class="head-note">和{{ peer }}一对一沟通，消息即时送达；对方不在线时，上线后仍能收到</p>
      </div>
      <MetaRow
        :as-of="asOf"
        :tone="wsConnected ? 'ok' : 'warn'"
        :status-text="wsConnected ? '实时通道已连接' : '实时通道未连接'"
        :note="totalUnread ? '未读 ' + totalUnread + ' 条' : ''"
      />
    </header>

    <div class="msg-shell">
      <!-- 左侧会话列表：不用 DataList。它是只读等宽行列表，没有选中态与点击事件，
           会话列表需要「当前选中哪一条」，硬塞进去要么改公共组件，要么在页面里重写一套更差的。 -->
      <aside class="thread-pane">
        <div class="pane-head">
          <div class="pane-tabs" role="tablist" aria-label="会话与通讯录">
            <button
              type="button"
              class="pane-tab"
              role="tab"
              :aria-selected="tab === 'threads'"
              :class="{ on: tab === 'threads' }"
              @click="tab = 'threads'"
            >会话</button>
            <button
              type="button"
              class="pane-tab"
              role="tab"
              :aria-selected="tab === 'friends'"
              :class="{ on: tab === 'friends' }"
              @click="switchToFriends"
            >好友</button>
          </div>
          <span v-if="paneCount" class="pane-count">{{ paneCount }}</span>
        </div>

        <template v-if="tab === 'threads'">
          <ul v-if="threads.length" class="threads">
            <li v-for="t in threads" :key="t.peerId">
              <button
                type="button"
                class="thread"
                :class="{ active: t.peerId === activePeerId }"
                @click="openPeer(t)"
              >
                <span class="avatar" aria-hidden="true">{{ initialOf(t.peerName) }}</span>
                <span class="thread-main">
                  <span class="thread-top">
                    <span class="thread-name">{{ t.peerName }}</span>
                    <span class="thread-time">{{ relative(t.lastAt) }}</span>
                  </span>
                  <span class="thread-last">{{ lastLine(t) }}</span>
                </span>
                <span v-if="t.unread > 0" class="badge">{{ t.unread > 99 ? '99+' : t.unread }}</span>
              </button>
            </li>
          </ul>
          <p v-else class="pane-empty">
            {{ listLoading ? '正在读取会话…' : '当前场景还没有和' + peer + '的往来消息' }}
          </p>
        </template>

        <template v-else>
          <div class="friend-search">
            <el-input
              v-model="keyword"
              clearable
              placeholder="输入账号或姓名搜索"
              @keyup.enter="runSearch()"
              @input="onKeywordInput"
              @clear="clearSearch"
            />
          </div>

          <div class="friend-scroll">
            <!-- 搜索结果单独成段：它回答「还能加谁」，与下面的好友名单不是同一份数据。
                 并成一个列表后，「已是好友」和「不是好友」两种行的差别就看不出来了。 -->
            <section v-if="keyword.trim()" class="friend-block">
              <p class="block-title">
                <span>搜索结果</span>
                <span v-if="searchLoading" class="block-note">搜索中…</span>
              </p>
              <ul v-if="searchRows.length" class="friends">
                <li v-for="u in searchRows" :key="'hit-' + u.userId">
                  <div class="friend-row">
                    <div class="friend-main static">
                      <span class="avatar" aria-hidden="true">{{ initialOf(u.name) }}</span>
                      <span class="thread-main">
                        <span class="thread-name">{{ u.name }}</span>
                        <span class="friend-sub">{{ u.account }} · {{ roleLabel(u.roleCode) }}</span>
                      </span>
                    </div>
                    <button
                      v-if="u.isFriend"
                      type="button"
                      class="row-act danger"
                      :disabled="acting === u.userId"
                      @click="removeFriend(u)"
                    >删除</button>
                    <button
                      v-else
                      type="button"
                      class="row-act accent"
                      :disabled="acting === u.userId"
                      @click="addFriend(u)"
                    >加为好友</button>
                  </div>
                </li>
              </ul>
              <!-- 空结果按场景写：校园里找「人」，企业与医院里找的是同事；
                   只把主句写成中性的「这个人」，场景差异放在后面那句话上。 -->
              <p v-else-if="!searchLoading" class="pane-empty">
                没有找到这个人
                <span class="empty-hint">换个{{ peer }}的账号或姓名再搜一次。</span>
              </p>
            </section>

            <section class="friend-block">
              <p v-if="friends.length" class="block-title">
                <span>我的好友</span>
                <span class="block-note">{{ friends.length }}</span>
              </p>
              <p v-if="friendsError" class="pane-empty">
                通讯录暂时打不开
                <button type="button" class="row-act accent retry" @click="loadFriends">重试</button>
              </p>
              <p v-else-if="friendsLoading" class="pane-empty">正在读取通讯录…</p>
              <ul v-else-if="friends.length" class="friends">
                <li v-for="f in friends" :key="f.userId">
                  <div class="friend-row hover-act">
                    <button type="button" class="friend-main" @click="openFriend(f)">
                      <span class="avatar" aria-hidden="true">{{ initialOf(f.name) }}</span>
                      <span class="thread-main">
                        <span class="thread-name">{{ f.name }}</span>
                        <span class="friend-sub">{{ f.account }} · {{ roleLabel(f.roleCode) }}</span>
                      </span>
                    </button>
                    <button
                      type="button"
                      class="row-act danger"
                      :disabled="acting === f.userId"
                      @click="removeFriend(f)"
                    >删除</button>
                  </div>
                </li>
              </ul>
              <p v-else class="pane-empty">
                通讯录还是空的，搜索账号或姓名，把人加进来。
              </p>
            </section>
          </div>
        </template>
      </aside>

      <section class="dialog-pane">
        <template v-if="activePeer">
          <header class="dlg-head">
            <span class="dlg-name">{{ activePeer.peerName }}</span>
            <span class="dlg-note">{{ peer }}</span>
          </header>

          <ol ref="bubbleEl" class="bubbles">
            <li v-if="threadLoading" class="bubbles-note">正在读取这条对话…</li>
            <li v-else-if="!messages.length" class="bubbles-note">还没有消息，说点什么开始吧</li>
            <li v-for="m in messages" :key="m.id" class="bubble-row" :class="{ mine: m.mine }">
              <div class="bubble-wrap">
                <span class="bubble-meta">
                  {{ m.mine ? '我' : m.senderName || activePeer.peerName }} · {{ bubbleTime(m.createdAt) }}
                </span>
                <p class="bubble">{{ m.content }}</p>
              </div>
            </li>
          </ol>

          <footer class="composer">
            <el-input
              v-model="draft"
              type="textarea"
              :rows="2"
              resize="none"
              maxlength="2000"
              placeholder="输入消息，Enter 发送，Shift+Enter 换行"
              @keydown="onKeydown"
            />
            <el-button type="primary" :loading="sending" :disabled="!canSend" @click="send">发送</el-button>
          </footer>
        </template>
        <p v-else class="pane-empty dialog-empty">从左侧选一位{{ peer }}开始对话</p>
      </section>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import dayjs from 'dayjs'
import { ElMessage, ElMessageBox } from 'element-plus'
import MetaRow from '@/components/MetaRow.vue'
import { dmApi, notifyApi } from '@/api'

const route = useRoute()

/**
 * 从「谁能帮我」跳过来时带着 peerAccount，这里把它变成一段对话。
 *
 * <p>为什么要先搜索再加好友：跳转方给的是账号（如 20210002），
 * 消息接口要的是账号主键。好友接口既能搜人也能加人，正好一步到位。
 *
 * <p>加好友失败不阻断打开对话：对方可能已在好友列表里（幂等），
 * 或者后端返回「已在当前场景之外」。让人看到「通讯录里搜不到」比静默失败好。
 */
async function openFromQuery() {
  const account = route?.query?.peerAccount
  if (!account) return
  try {
    const rows = await notifyApi.searchFriends(String(account))
    const hit = (rows || []).find((r) => String(r.account) === String(account))
    if (!hit) {
      ElMessage.warning('当前场景里没有这个账号')
      return
    }
    if (!hit.isFriend) {
      try {
        await notifyApi.addFriend(hit.userId)
      } catch {
        // 加好友失败仍然打开对话：可能是重复添加或后端校验拒绝
      }
    }
    await openThread({ peerId: hit.userId, peerName: hit.name || account })
  } catch {
    ElMessage.warning('这个人的会话暂时打不开')
  }
}
import { useSceneUi } from '@/stores/sceneUi'
import { useUserStore } from '@/stores/user'
import { useNotifyStore } from '@/stores/notify'
import { onWsDm } from '@/utils/websocket'
import { relative } from '@/utils/format'

/**
 * 站内消息：左侧会话列表 + 右侧对话窗口。
 *
 * 页面出现在学生端、员工端、医护端三个业务域，对端的叫法必须跟着场景走：
 * 校园里是「同学」，企业里是「同事」，医院里也是「同事」。
 * 写死一个称呼会让另外两个场景的读者以为进错了系统。
 *
 * 消息本身是按人隔离的，所以这里不做场景判断——切场景后会话列表由后端按场景重新给。
 */
const scene = useSceneUi()
const user = useUserStore()
const notify = useNotifyStore()

/* 称呼只从场景声明取：sceneUi 已按场景给出同学 / 同事，
 * 页面再兜一次校园口径就会在取不到声明的瞬间把企业、医院读成「同学」。 */
const peer = computed(() => scene.persona.value.peer)
const title = computed(() => scene.pageTitle('messages', '站内消息'))
const wsConnected = computed(() => !!notify.connected)

const asOf = ref(dayjs().format('YYYY-MM-DD HH:mm'))
const listLoading = ref(true)
const threadLoading = ref(false)
const sending = ref(false)
const totalUnread = ref(0)
const threads = ref([])
const messages = ref([])
const draft = ref('')
const activePeerId = ref(null)
const activePeerName = ref('')
const bubbleEl = ref(null)

const activePeer = computed(() =>
  activePeerId.value === null ? null : { peerId: activePeerId.value, peerName: activePeerName.value }
)
const canSend = computed(() => !!draft.value.trim() && !!activePeer.value && !sending.value)

/* —— 好友通讯录 ——
 * 与会话分开取：好友是「能不能找到这个人」，会话是「聊过什么」。
 * 管理员进场景时好友名单是全员，会话列表可能只有几条，两者不能互相推导。 */
const tab = ref('threads')
const friends = ref([])
const friendsLoading = ref(false)
const friendsError = ref(false)
const friendsLoaded = ref(false)
const keyword = ref('')
const searchRows = ref([])
const searchLoading = ref(false)
// 正在加/删的那个人，用来遮住重复点击；后端是幂等的，但连点会让列表连刷几次
const acting = ref(null)
let searchTimer = null

const paneCount = computed(() => (tab.value === 'threads' ? threads.value.length : friends.value.length))

const ROLE_LABEL = { TEACHER: '教师', COUNSELOR: '辅导员', ADMIN: '管理员' }

/**
 * 角色中文名。
 *
 * 普通账号在三个场景里共用 STUDENT 这个角色码，直接译成「学生」会把企业员工、
 * 医院医生都标成学生。personaLabel 是场景自己声明的身份（学生端 / 员工端 / 医护端），
 * 去掉「端」就是该场景对普通账号的叫法，比在页面里按场景 id 分支更耐改。
 */
function roleLabel(code) {
  const key = String(code || '').toUpperCase()
  if (!key) return ''
  if (key === 'STUDENT') {
    return String(scene.persona.value.label || '').replace(/端$/, '') || '使用者'
  }
  return ROLE_LABEL[key] || key
}

function toRow(r) {
  return {
    userId: Number(r.userId),
    account: r.account || '',
    name: r.name || r.account || '未命名账号',
    roleCode: r.roleCode || '',
    isFriend: !!r.isFriend
  }
}

/** 头像位只放姓名首字：站点没有头像数据，留空会变成一个没有含义的灰圆。 */
function initialOf(name) {
  return String(name || '?').trim().slice(0, 1) || '?'
}

/** 会话摘要：最后一条是自己发的就加「我：」，否则分不清是谁在说话。 */
function lastLine(t) {
  const text = t.lastContent || '（暂无内容）'
  return t.lastFromMe ? '我：' + text : text
}

/** 气泡时间：当天只给时分，跨天补月日——同一天里重复的日期对读对话没有帮助。 */
function bubbleTime(ts) {
  const t = dayjs(ts)
  if (!t.isValid()) return ''
  return t.isSame(dayjs(), 'day') ? t.format('HH:mm') : t.format('MM-DD HH:mm')
}

function scrollToBottom() {
  nextTick(() => {
    const el = bubbleEl.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

function appendLocal({ id, senderName, content, mine, createdAt }) {
  messages.value.push({
    id,
    senderId: mine ? user.user?.userId : activePeerId.value,
    senderName,
    content,
    mine,
    createdAt,
    read: true
  })
}

async function loadThreads() {
  try {
    const rows = await dmApi.conversations()
    threads.value = (Array.isArray(rows) ? rows : []).map((r) => ({
      peerId: Number(r.peerId),
      peerName: r.peerName || '用户' + r.peerId,
      lastContent: r.lastContent || '',
      lastFromMe: !!r.lastFromMe,
      lastAt: r.lastAt,
      unread: Number(r.unread) || 0
    }))
  } catch {
    // 列表拉不到就保留上一次结果：网络抖一下把会话抹空，用户会以为聊天记录丢了
  } finally {
    listLoading.value = false
  }
}

async function refreshUnread() {
  try {
    const data = await dmApi.unread()
    totalUnread.value = Number(data?.unread) || 0
  } catch {
    // 角标不是关键信息，读不到就沿用上一次的值，不把页面拖进错误态
  }
}

async function markRead(peerId) {
  try {
    await dmApi.read(peerId)
  } catch {
    // 标记失败不改本地未读：显示已读但服务端还算未读，下次进来会互相矛盾
    return
  }
  const hit = threads.value.find((t) => t.peerId === peerId)
  if (hit) hit.unread = 0
  await refreshUnread()
}

async function openPeer(t) {
  activePeerId.value = t.peerId
  activePeerName.value = t.peerName
  messages.value = []
  threadLoading.value = true
  try {
    const rows = await dmApi.conversation(t.peerId, 1, 50)
    // 后端按时间倒序返回（最近的在最前），聊天区要从旧到新往下读，所以先翻过来再渲染
    messages.value = (Array.isArray(rows) ? rows : []).slice().reverse()
  } catch {
    messages.value = []
  } finally {
    threadLoading.value = false
    scrollToBottom()
  }
  await markRead(t.peerId)
}

async function loadFriends() {
  friendsLoading.value = true
  friendsError.value = false
  try {
    const rows = await notifyApi.friendList()
    friends.value = (Array.isArray(rows) ? rows : []).map(toRow)
    friendsLoaded.value = true
  } catch {
    /* 只坏这一块：页面其余部分照常可用，把错误态交给通讯录自己那一栏。
     * 不把 friends 清空——空名单和「打不开」在界面上会长得一样。 */
    friendsError.value = true
  } finally {
    friendsLoading.value = false
  }
}

/** 首次进好友页才拉：消息页的主路径是看会话，通讯录是次要入口。 */
function switchToFriends() {
  tab.value = 'friends'
  if (!friendsLoaded.value && !friendsLoading.value) loadFriends()
}

/** 输入防抖 300ms；回车立即搜。 */
function onKeywordInput() {
  const kw = keyword.value.trim()
  clearTimeout(searchTimer)
  if (!kw) {
    searchRows.value = []
    searchLoading.value = false
    return
  }
  // 先亮「搜索中」再等防抖：连打一个字就发一次请求，对后端是 ILIKE 全表扫
  searchLoading.value = true
  searchTimer = setTimeout(() => runSearch(kw), 300)
}

async function runSearch(kw) {
  clearTimeout(searchTimer)
  const target = String(kw ?? keyword.value).trim()
  if (!target) return
  searchLoading.value = true
  try {
    const rows = await notifyApi.searchFriends(target)
    /* 响应可能晚于用户的下一次输入：只接受仍对应当前关键词的那一份，
     * 否则旧结果会盖住新词，看起来像搜索没生效。 */
    if (target !== keyword.value.trim()) return
    searchRows.value = (Array.isArray(rows) ? rows : []).map(toRow)
  } catch {
    // 失败时不保留上一次的结果：搜索结果对不上当前关键词比空着更误导
    searchRows.value = []
  } finally {
    if (target === keyword.value.trim()) searchLoading.value = false
  }
}

function clearSearch() {
  clearTimeout(searchTimer)
  keyword.value = ''
  searchRows.value = []
  searchLoading.value = false
}

/** 点好友直接开对话：复用会话那套逻辑，参数就是对端 ID。 */
function openFriend(f) {
  openPeer({ peerId: f.userId, peerName: f.name })
}

async function addFriend(u) {
  if (acting.value !== null) return
  acting.value = u.userId
  try {
    await notifyApi.addFriend(u.userId)
    ElMessage.success('已加为好友')
    // 名单与搜索结果同时刷新：否则搜索行还停在「加为好友」，点第二次只会再弹一次成功
    await Promise.all([loadFriends(), keyword.value.trim() ? runSearch() : null])
  } catch {
    // 请求层已弹失败原因；本地不动，免得界面显示已加、服务端却没有
  } finally {
    acting.value = null
  }
}

async function removeFriend(u) {
  if (acting.value !== null) return
  try {
    /* 删好友是双向的，对方那边也会消失，点一下就生效代价太大，先问一次。 */
    await ElMessageBox.confirm(
      '删除后「' + u.name + '」会从双方通讯录移除，已有的聊天记录仍保留。',
      '删除好友',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = u.userId
  try {
    await notifyApi.removeFriend(u.userId)
    ElMessage.success('已删除好友')
    await Promise.all([loadFriends(), keyword.value.trim() ? runSearch() : null])
  } catch {
    // 同上：失败时保持原状，让用户看到真实结果再重试
  } finally {
    acting.value = null
  }
}

async function send() {
  const text = draft.value.trim()
  const target = activePeer.value
  if (!text || !target || sending.value) return
  sending.value = true
  try {
    const res = await dmApi.send({
      receiverId: target.peerId,
      receiverName: target.peerName,
      content: text
    })
    draft.value = ''
    // 先本地落一条：等服务端回推要一次往返，自己发的消息当场出现在气泡区才像对话。
    // id 用服务端返回的主键，重试或刷新后的重拉不会和它撞 key。
    appendLocal({
      id: res?.id ?? 'local-' + Date.now(),
      senderName: user.displayName,
      content: text,
      mine: true,
      createdAt: new Date().toISOString()
    })
    scrollToBottom()
    loadThreads()
  } catch {
    // 失败提示由请求层统一弹出；草稿保留，用户不用重新打一遍
  } finally {
    sending.value = false
  }
}

/** Enter 发送、Shift+Enter 换行。 */
function onKeydown(e) {
  if (e.key !== 'Enter') return
  /* 输入法组词中的回车是在选词，不是发送；不判 isComposing 会把半截拼音发出去。 */
  if (e.shiftKey || e.isComposing || e.keyCode === 229) return
  e.preventDefault()
  send()
}

let offDm = null

function handleDm(frame) {
  const fromId = Number(frame?.senderId)
  if (!Number.isFinite(fromId)) return
  asOf.value = dayjs().format('YYYY-MM-DD HH:mm')

  if (fromId === activePeerId.value) {
    /* 当前对话直接追加，不整段重拉：重拉会打断阅读位置，输入框上的草稿也会跟着闪一下。 */
    const dup = messages.value.some(
      (m) => !m.mine && m.content === frame.content && m.createdAt === frame.sentAt
    )
    if (!dup) {
      appendLocal({
        id: 'ws-' + fromId + '-' + Date.now(),
        senderName: frame.senderName || activePeerName.value,
        content: frame.content,
        mine: false,
        createdAt: frame.sentAt
      })
    }
    scrollToBottom()
    /* 正在看这条对话就等于已读：顺手把服务端也标了，否则未读角标会一直在涨。 */
    dmApi.read(fromId).then(() => refreshUnread()).catch(() => {})
    loadThreads()
    return
  }

  /* 不在当前对话：只刷会话列表与总未读。
   * 这里不弹窗——输入法、滚动位置、正在打的半句话都会被打断，而未读角标已经足够提示。 */
  loadThreads()
  refreshUnread()
}

onMounted(async () => {
  await Promise.all([loadThreads(), refreshUnread()])
  /* 连接本身由布局壳建立，页面只订阅私信帧；
   * 页面自己再开一条 WS 会得到两条连接，同一条消息被追加两次。 */
  offDm = onWsDm(handleDm)
  // 从「谁能帮我」跳进来时直接打开那个人，省掉「再搜一次」的一步
  await openFromQuery()
})

onUnmounted(() => {
  if (offDm) offDm()
  // 防抖计时器要在卸载时清掉：页面已销毁还发请求，结果没人接收，白打一次后端
  clearTimeout(searchTimer)
})
</script>

<style scoped>
.msg-shell {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  height: 640px;
  border: var(--line-1);
  border-radius: var(--r-lg);
  background: var(--card);
  overflow: hidden;
}

/* —— 左：会话列表 —— */
.thread-pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  border-right: 1px solid var(--ink-200);
  overflow: hidden;
}
.pane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--ink-200);
}
.pane-tabs {
  display: flex;
  gap: 4px;
}
/* 页签用文字按钮而不是 el-tabs：这一栏只有两个页签，整条带下划线的页签栏
   在 280px 宽里会吃掉一整行会话列表的视野。 */
.pane-tab {
  padding: 4px 8px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-500);
  font-size: 13px;
  line-height: 20px;
  cursor: pointer;
  transition: color var(--dur-1) var(--ease-out), border-color var(--dur-1) var(--ease-out);
}
.pane-tab:hover {
  color: var(--ink-900);
}
.pane-tab.on {
  border-color: var(--ink-200);
  color: var(--ink-900);
}
.pane-count {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}

/* —— 通讯录 —— */
.friend-search {
  padding: 8px 12px;
  border-bottom: 1px solid var(--ink-200);
}
.friend-search :deep(.el-input__inner) {
  font-size: 13px;
}
.friend-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px;
}
/* 搜索结果与好友名单是两段数据，用分隔线断开，避免读成同一个列表 */
.friend-block + .friend-block {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--ink-200);
}
.block-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin: 0;
  padding: 4px 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
/* micro：分组标题右侧的计数与搜索中提示 */
.block-note {
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.friends {
  list-style: none;
  margin: 0;
  padding: 0;
}
.friend-row {
  display: flex;
  align-items: center;
  gap: 4px;
  border-radius: var(--r-md);
}
.friend-row:hover {
  background: var(--accent-tint);
}
.friend-main {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 12px;
  min-width: 0;
  padding: 8px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: inherit;
  text-align: left;
  cursor: pointer;
}
/* 搜索结果行本身不可点：那一行的主动作是右侧的加/删，误点开对话会打断搜索 */
.friend-main.static {
  cursor: default;
}
.friend-sub {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* micro：行内操作按钮 */
.row-act {
  flex: 0 0 auto;
  margin-right: 8px;
  padding: 4px 8px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  transition: color var(--dur-1) var(--ease-out);
}
.row-act.accent {
  color: var(--accent);
}
.row-act.danger {
  color: var(--danger);
}
.row-act:hover {
  text-decoration: underline;
}
.row-act:disabled {
  color: var(--ink-500);
  cursor: progress;
  text-decoration: none;
}
/* 好友名单的删除只在悬停或聚焦时出现：常显会让整列都是红字，
   把「点开对话」这个主动作压下去。 */
.hover-act .row-act {
  opacity: 0;
}
.hover-act:hover .row-act,
.hover-act:focus-within .row-act {
  opacity: 1;
}
/* 触屏没有 hover：常显，否则删除入口永远够不到 */
@media (hover: none) {
  .hover-act .row-act {
    opacity: 1;
  }
}
.empty-hint {
  display: block;
  margin-top: 4px;
}
/* 错误态里的重试贴着正文，不跟随名单行的右对齐 */
.row-act.retry {
  margin: 0 0 0 8px;
}
.threads {
  flex: 1;
  list-style: none;
  margin: 0;
  padding: 8px;
  overflow-y: auto;
}
.thread {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 8px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.thread:hover,
.thread.active {
  background: var(--accent-tint);
}
.thread.active .thread-name {
  font-weight: 600;
}
.avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 32px;
  width: 32px;
  height: 32px;
  border-radius: var(--r-full);
  background: var(--ink-100);
  color: var(--ink-700);
  font-size: 13px;
  line-height: 20px;
}
.thread-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.thread-top {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.thread-name {
  font-size: 13px;
  line-height: 20px;
  color: var(--ink-900);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* micro：会话列表的时间戳 */
.thread-time {
  flex: 0 0 auto;
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.thread-last {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* micro：未读角标 */
.badge {
  flex: 0 0 auto;
  min-width: 16px;
  padding: 0 4px;
  border-radius: var(--r-full);
  background: var(--danger);
  color: var(--on-accent);
  font-size: 11px;
  line-height: 16px;
  text-align: center;
}
.pane-empty {
  margin: 0;
  padding: 16px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}

/* —— 右：对话窗口 —— */
.dialog-pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}
.dlg-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--ink-200);
}
.dlg-name {
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--ink-900);
}
.dlg-note {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.bubbles {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 12px;
  list-style: none;
  margin: 0;
  padding: 16px;
  overflow-y: auto;
}
.bubbles-note {
  margin: 0;
  padding: 24px 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
  text-align: center;
}
.bubble-row {
  display: flex;
}
.bubble-row.mine {
  justify-content: flex-end;
}
.bubble-wrap {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  max-width: 68%;
  min-width: 0;
}
.bubble-row.mine .bubble-wrap {
  align-items: flex-end;
}
/* micro：气泡上的发送者与时间 */
.bubble-meta {
  font-size: 11px;
  line-height: 16px;
  color: var(--ink-500);
}
.bubble {
  margin: 0;
  padding: 8px 12px;
  border-radius: var(--r-md);
  background: var(--ink-100);
  color: var(--ink-900);
  font-size: 13px;
  line-height: 20px;
  white-space: pre-wrap;
  word-break: break-word;
}
.bubble-row.mine .bubble {
  background: var(--accent);
  color: var(--on-accent);
}
.composer {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  padding: 12px 16px;
  border-top: 1px solid var(--ink-200);
}
.composer :deep(.el-textarea__inner) {
  font-size: 13px;
  line-height: 20px;
}
.dialog-empty {
  margin: auto;
  text-align: center;
}

@media (max-width: 900px) {
  .msg-shell {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: 216px minmax(0, 1fr);
    height: 640px;
  }
  .thread-pane {
    border-right: 0;
    border-bottom: 1px solid var(--ink-200);
  }
}
</style>
