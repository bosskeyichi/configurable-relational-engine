<template>
  <div class="forbidden page-narrow">
    <div class="state-block page-level">
      <h1 class="state-title">{{ page.title }}</h1>
      <p class="state-desc">{{ page.desc }}</p>
      <div class="state-actions">
        <el-button type="primary" @click="goBack">返回上一页</el-button>
        <el-button v-if="isScene && canSwitchScene" @click="goScenes">去场景页</el-button>
        <el-button v-else @click="goHome">回到首页</el-button>
      </div>
      <p class="f-note">{{ page.note }}</p>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { refusalKind, refusalText } from '@/utils/sceneX'
import { useUserStore } from '@/stores/user'
import { useSceneUi } from '@/stores/sceneUi'

/**
 * 无权访问页（规范 §4.8 页级）。
 *
 * 路由守卫会把所需角色写进 query.need，但角色枚举是内部编号，
 * 不该出现在界面上——用户读不懂，还等于把权限模型摊开给所有人看。
 * 枚举只进控制台，页面统一给业务语言。
 */
const router = useRouter()
const route = useRoute()
// need 由路由守卫写入；只有以「场景」开头才是当前场景没启用该功能。
// 角色编号/权限点只进控制台，界面一律说业务语言。
const isScene = refusalKind(route.query.need) === 'scene'
const page = refusalText(route.query.need)
/* 「去场景页」只在真有这一页权限时给：场景页本身限 ADMIN/TEACHER，
 * 学生被场景拦下后再点一次只会撞到第二个 403，绕一圈回到原点。 */
const user = useUserStore()
const canSwitchScene = computed(() => user.roles.some((r) => r === 'ADMIN' || r === 'TEACHER'))
if (route.query.need && !isScene) {
  console.warn('[auth] 访问被拒，所需角色或权限点：' + String(route.query.need))
}

/* 回退目标不能写死 /student/portrait：企业场景下「我的画像」本身就不在 nav 里，
 * 退过去会被场景守卫再拦一次，用户在两页之间来回弹。
 * 改成按当前场景声明挑第一个可用页；一个都没有时退回登录后的默认入口。 */
const scene = useSceneUi()
function safeHome() {
  const routes = router
    .getRoutes()
    .filter((r) => r.meta?.group && r.name && scene.allowsPage(r.meta.page))
    .filter((r) => !r.meta.roles?.length || user.roles.some((x) => r.meta.roles.includes(x)))
    .sort((a, b) => String(a.path).localeCompare(String(b.path)))
  return routes.length ? routes[0].path : '/screen'
}

// 直接打开 403 时没有上一页可退：退回一个当前场景可访问的页，不让按钮点下去什么都不发生
function goBack() {
  if (window.history.length > 1) router.back()
  else router.replace(safeHome())
}
function goHome() {
  router.replace(safeHome())
}
function goScenes() {
  router.replace('/admin/scenes')
}
</script>

<style scoped>
.forbidden {
  padding: 80px 0;
}
.f-note {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-500);
}
</style>
