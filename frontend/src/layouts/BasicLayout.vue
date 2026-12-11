<template>
  <el-container class="layout" :class="{ collapsed: app.collapsed && !app.isMobile }">
    <!-- 侧栏：展开 232 / 收起 64。宽度由 grid 模板切换承担，折叠动画只走 transform（§5.7） -->
    <el-aside v-if="!app.isMobile" class="aside">
      <div class="logo" @click="$router.push('/student/portrait')">
        <span class="logo-mark" aria-hidden="true"></span>
        <span class="logo-text">{{ PRODUCT_NAME }}</span>
      </div>
      <el-scrollbar>
        <el-menu
          :default-active="activePath"
          :collapse="app.collapsed"
          :collapse-transition="false"
          router
          class="menu"
        >
          <template v-for="group in menuGroups" :key="group.name">
            <div v-show="!app.collapsed" class="group-label">{{ group.name }}</div>
            <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
              <el-icon><component :is="item.icon" /></el-icon>
              <template #title>{{ item.title }}</template>
            </el-menu-item>
          </template>
        </el-menu>
      </el-scrollbar>
    </el-aside>

    <!-- 手机端抽屉菜单 -->
    <el-drawer v-else v-model="drawerOpen" direction="ltr" size="232px" :with-header="false" class="void-drawer">
      <div class="logo">
        <span class="logo-mark" aria-hidden="true"></span>
        <span class="logo-text">{{ PRODUCT_NAME }}</span>
      </div>
      <el-menu :default-active="activePath" router class="menu">
        <template v-for="group in menuGroups" :key="group.name">
          <div class="group-label">{{ group.name }}</div>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.title }}</template>
          </el-menu-item>
        </template>
      </el-menu>
    </el-drawer>

    <el-container class="body">
      <el-header class="header">
        <div class="header-left">
          <button class="icon-btn" type="button" :aria-label="app.collapsed ? '展开侧栏' : '收起侧栏'" @click="toggleMenu">
            <el-icon :size="16"><component :is="app.isMobile ? 'Expand' : app.collapsed ? 'Expand' : 'Fold'" /></el-icon>
          </button>
          <span v-if="!app.isMobile" class="crumb">{{ currentGroup }}<span class="crumb-sep">/</span>{{ currentTitle }}</span>
          <span v-else class="crumb">{{ currentTitle }}</span>
        </div>

        <div class="header-right">
          <el-tooltip :content="notify.connected ? '实时通道已连接' : '实时通道未连接，正在重连'" placement="bottom">
            <span class="ws-dot" :class="{ on: notify.connected }" role="img" :aria-label="notify.connected ? '实时通道已连接' : '实时通道未连接'"></span>
          </el-tooltip>

          <button class="icon-btn" type="button" aria-label="数据大屏" @click="$router.push('/screen')">
            <el-icon :size="16"><DataBoard /></el-icon>
          </button>

          <!-- 光暗切换：图标表示「点了会变成什么」，不是「当前是什么」。
               这是开关类控件的一贯做法——图标是动作预告，状态由 title 说明。 -->
          <el-tooltip :content="app.theme === 'dark' ? '切换到浅色' : '切换到深色'" placement="bottom">
            <button class="icon-btn" type="button" :aria-label="app.theme === 'dark' ? '切换到浅色模式' : '切换到深色模式'" @click="app.toggleTheme()">
              <el-icon :size="16"><Sunny v-if="app.theme === 'dark'" /><Moon v-else /></el-icon>
            </button>
          </el-tooltip>

          <NotifyCenter />

          <el-dropdown @command="onUserCommand">
            <span class="user-chip">
              <el-avatar :size="26" :src="user.user?.avatarUrl || ''">{{ (user.displayName || 'U').slice(0, 1) }}</el-avatar>
              <span class="user-name hide-on-mobile">{{ user.displayName }}</span>
              <span class="user-role hide-on-mobile">{{ roleLabel }}</span>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="portrait">我的画像</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <!-- draft-surface：主区铺 4px/32px 双层网格，后台因此读作「图纸」而不是空画布。
           网格挂在主区而不是 body：侧栏与顶栏保持纯色，导航区不被网格穿过。 -->
      <el-main class="main draft-surface">
        <router-view v-slot="{ Component }">
          <transition name="page-fade" mode="out-in">
            <component :is="Component" />
          </transition>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAppStore } from '@/stores/app'
import { Moon, Sunny } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { useSceneUi } from '@/stores/sceneUi'
import { useNotifyStore } from '@/stores/notify'
import NotifyCenter from '@/components/NotifyCenter.vue'
import { connectWs } from '@/utils/websocket'
import { PRODUCT_NAME } from '@/utils/constants'
import { groupLabel } from '@/utils/sceneX'

const app = useAppStore()
const user = useUserStore()
/* 当前场景的界面声明：菜单裁剪与角色端称谓都读它。
 * 登出再登录换账号时场景可能不同，所以路由变化时也刷新一次。 */
const scene = useSceneUi()
const notify = useNotifyStore()
const route = useRoute()
const router = useRouter()
const drawerOpen = ref(false)

const activePath = computed(() => route.path)
const currentTitle = computed(() => route.meta?.title || '')
/* 三种端名的收敛放在 groupLabel 里：菜单与面包屑共用 sceneX 这一处口径。
 * 布局不再自留一份端名清单，两份清单迟早会分叉，出现菜单换了、面包屑没换。
 * 「行业视图」「管理后台」不在收敛范围内，原样显示。 */
const currentGroup = computed(() => groupLabel(route.meta?.group, scene.persona.value.label))

const roleLabel = computed(() => {
  /* roles 可能为空：未登录、权限接口失败、或账号尚未分配角色时都是 []。
   * 直接取 [0] 会抛 TypeError，整个布局壳渲染失败变成白屏。
   * 空数组时返回空串，界面只是不显示角色标签，不该崩。 */
  const r = user.roles?.[0]
  if (!r) return ''
  /* 身份标签跟随当前场景 persona：同一个 STUDENT 账号在医护端是「医护」、
   * 员工端是「员工」。写死「学生」会让医院场景右上角出现「张三 学生」这种
   * 与业务域矛盾的组合。教师/辅导员/管理员是职能身份，不随场景变。 */
  if (r === 'STUDENT') {
    return String(scene.persona.value.label || '学生端').replace(/端$/, '') || '学生'
  }
  return { STUDENT: '学生', TEACHER: '教师', COUNSELOR: '辅导员', ADMIN: '管理员' }[r] || ''
})

/* 菜单由路由 meta 生成，叠加三层过滤：
 * 1. 角色与权限点（真正的拦截在后端）
 * 2. 当前场景启用了哪些页面（meta.page 与场景 ui.nav 比对）
 * 3. 分组名按场景换称谓（「学生端」在企业域里叫「员工端」）
 *
 * 为什么要有第 2 层：切到企业场景后左侧还挂着「我的画像 / 智能推荐 / 跑腿代办」，
 * 点进去不是没数据就是业务上根本不成立。菜单是用户对系统能力的第一印象，
 * 它必须跟着业务域一起换。 */
const menuGroups = computed(() => {
  const all = router.getRoutes().filter((r) => r.meta?.group && r.name)
  const visible = all.filter((r) => {
    const roles = r.meta.roles
    if (Array.isArray(roles) && roles.length && !roles.some((x) => user.roles.includes(x))) return false
    if (r.meta.perm && !user.hasPerm(r.meta.perm)) return false
    // 场景没启用这一页就隐藏；管理后台等通用页没有 page 键，不受影响
    if (!scene.allowsPage(r.meta.page)) return false
    // 依赖场景能力的页（接单闭环/跑腿代办）：企业医院没有这些事件就不该出现
    if (!scene.allowsAbility(r.meta.ability)) return false
    return true
  })
  const groups = {}
  visible.forEach((r) => {
    // 分组名跟着场景走：三种端名收敛到当前 persona，与面包屑共用同一个函数
    const g = groupLabel(r.meta.group, scene.persona.value.label)
    if (!groups[g]) groups[g] = []
    groups[g].push({
      path: r.path,
      title: scene.pageTitle(r.meta.page, r.meta.title),
      icon: r.meta.icon,
    })
  })
  return Object.entries(groups).map(([name, items]) => ({ name, items }))
})

function toggleMenu() {
  if (app.isMobile) drawerOpen.value = !drawerOpen.value
  else app.toggleCollapse()
}

watch(
  () => route.path,
  () => {
    if (app.isMobile) drawerOpen.value = false
  }
)

async function onUserCommand(cmd) {
  if (cmd === 'logout') {
    try {
      await ElMessageBox.confirm('退出后需要重新输入账号密码。', '退出登录', { type: 'warning', confirmButtonText: '退出' })
    } catch {
      return
    }
    await user.logout()
    ElMessage.success('已退出')
    router.push('/login')
  } else if (cmd === 'portrait') {
    router.push('/student/portrait')
  }
}

onMounted(() => {
  notify.bind()
  connectWs()
  notify.fetchUnread()
  // 场景声明先拉一次：菜单首帧就要按正确场景渲染，否则会闪一下校园菜单
  scene.refresh()
})

/* 从场景页切完场景回来时菜单要立刻更新。
 * 场景页切成功后会把新 sceneId 写进会话存储，这里据此重拉一次声明。 */
watch(
  () => route.path,
  () => {
    scene.refresh()
  }
)
</script>

<style scoped>
/* 侧栏宽度由 grid 模板切换：展开 232 / 收起 64。
 * 折叠时不动画宽度——宽度动画每帧触发布局，整页跟着重排（§5.7）。
 * 需要过渡感时只让内部文字淡出，宽度本身瞬时切换。 */
.layout {
  display: grid;
  grid-template-columns: 232px minmax(0, 1fr);
  /* 高度由父级 flex 分配：无横幅时等同 100vh，有横幅时自动扣掉横幅高度。
     min-height:0 让内部 .main 真正滚动，而不是把壳撑高。 */
  flex: 1;
  min-height: 0;
}
.layout.collapsed {
  grid-template-columns: 64px minmax(0, 1fr);
}

/* ===== 侧栏 ===== */
.aside {
  width: auto;
  /* 侧栏跟随主题：浅色下用卡片白，深色下用 --void-900。
     原来写死 void-900，切浅色时左侧仍是一条深紫竖条，
     与右侧浅底割裂（实测就是这样）。 */
  background: var(--aside-bg, var(--void-900));
  border-right: 1px solid var(--aside-border, transparent);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.logo {
  height: 48px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 16px;
  color: var(--aside-text, var(--snow-1));
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.2px;
  cursor: pointer;
  border-bottom: 1px solid var(--aside-border, var(--void-700));
  white-space: nowrap;
}
.logo-mark {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--glow);
  flex: 0 0 8px;
}
.logo-text {
  overflow: hidden;
  text-overflow: ellipsis;
  transition: opacity var(--dur-1) var(--ease-out);
}
.collapsed .logo-text {
  opacity: 0;
}
.menu {
  border-right: none;
  background: transparent;
  padding: 8px 0;
}
.menu :deep(.el-menu-item) {
  height: 36px;
  line-height: 36px;
  margin: 0 8px;
  padding-left: 12px !important;
  border-radius: var(--r-sm);
  color: var(--aside-text-dim, var(--snow-2));
  font-size: 13px;
  position: relative;
  transition: background-color var(--dur-1) var(--ease-out), color var(--dur-1) var(--ease-out);
}
.menu :deep(.el-menu-item:hover) {
  background: var(--aside-hover, var(--void-800));
  color: var(--aside-text, var(--snow-1));
}
/* 激活态：文字提亮 + 左缘 2px 强调竖线，不用渐变背景块 */
.menu :deep(.el-menu-item.is-active) {
  color: var(--aside-text, var(--snow-1));
  background: var(--aside-active, transparent);
}
.menu :deep(.el-menu-item.is-active)::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 2px;
  border-radius: 2px;
  background: var(--accent);
}
.menu :deep(.el-menu-item .el-icon) {
  color: inherit;
  margin-right: 8px;
}
.group-label {
  padding: 12px 20px 4px;
  /* micro：菜单分组角标 */
  font-size: 11px;
  line-height: 16px;
  letter-spacing: 0.4px;
  color: var(--aside-text-dim, var(--snow-3));
}

/* ===== 顶栏 ===== */
.body {
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.header {
  height: 48px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--card);
  border-bottom: var(--line-1);
  padding: 0 16px;
  flex: 0 0 auto;
}
.header-left,
.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-700);
  cursor: pointer;
  transition: background-color var(--dur-1) var(--ease-out);
}
.icon-btn:hover {
  background: var(--ink-100);
}
.crumb {
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
.crumb-sep {
  margin: 0 8px;
  /* 分隔符是装饰性的，但夹在面包屑之间会被读成文字，跟着降到 ink-500 */
  color: var(--ink-500);
}
.ws-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--ink-400);
  display: inline-block;
}
.ws-dot.on {
  background: var(--ok);
}

/* ===== 用户区 ===== */
.user-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  padding: 2px 8px 2px 2px;
  border-radius: var(--r-sm);
  transition: background-color var(--dur-1) var(--ease-out);
}
.user-chip:hover {
  background: var(--ink-100);
}
.user-name {
  font-size: 13px;
  color: var(--ink-900);
}
.user-role {
  font-size: 12px;
  color: var(--ink-500);
}

/* ===== 主区：最大宽 1440 居中，边距 24 ===== */
/* 图纸底面：4px 细格 + 32px 粗格，与 4px 间距栅格同源。
   网格必须写在 scoped 里——全局 .main.draft-surface 的选择器权重低于
   scoped 的 .main[data-v-xxx]，会被这里的 background 简写覆盖掉。 */
.main {
  padding: 24px;
  background-color: var(--paper);
  /* 网格定义在 index.css 的 --draft-grid-bg 里，这里只引用。
     组件里写渐变会被设计门禁拦下，且深浅两套各写一遍必然改漏一处。 */
  background-image: var(--draft-grid-bg);
  background-size: var(--draft-grid-size);
  background-position: var(--draft-grid-pos);
  overflow-y: auto;
  /* 只禁页面级横向滚动：宽表该在 .el-table__body-wrapper 内部横滑，
     两层滚动条同时出现时用户不知道在拖哪一层。表格自己的横向滚动不受影响。 */
  overflow-x: hidden;
  flex: 1;
  min-height: 0;
}

/* 图谱页要吃掉主区的剩余高度：主区变成 flex 列后，图谱页用 flex:1
   自动等于「主区高度 − 内边距」。横幅占多少，它就少多少，
   不再拿视口高度去算——按视口算的结果是溢出量恰好等于横幅高度。
   只对含 .graph-page 的主区生效，其余页面的块级排版不变。 */
.main:has(> .graph-page) {
  display: flex;
  flex-direction: column;
}

/* 触控目标：桌面 28px 图标是鼠标尺度，手指点不准。
   767 断点统一放到 44px（含内边距后的实际命中区），桌面尺寸不变。 */
@media (max-width: 767px) {
  .icon-btn {
    width: 44px;
    height: 44px;
  }
  .menu :deep(.el-menu-item) {
    height: 44px;
    line-height: 44px;
  }
  .user-chip {
    min-height: 44px;
    padding: 8px 8px 8px 2px;
  }
}

@media (max-width: 1199px) {
  .layout,
  .layout.collapsed {
    grid-template-columns: 232px minmax(0, 1fr);
  }
  .main {
    padding: 16px;
  }
}
@media (max-width: 767px) {
  .layout,
  .layout.collapsed {
    grid-template-columns: minmax(0, 1fr);
  }
  .main {
    padding: 12px;
  }
  .header {
    padding: 0 12px;
  }
}
</style>
