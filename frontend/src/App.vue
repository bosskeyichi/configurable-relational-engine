<template>
  <div class="app-root" :class="{ 'is-mobile': app.isMobile }">
    <!-- 演示数据横幅：页面级明示当前这屏不是真实数据，并给出失败接口明细 -->
    <div v-if="app.demoMode" class="demo-banner" role="alert">
      <div class="demo-head">
        <span class="demo-title">当前为演示数据</span>
        <span class="demo-desc">以下接口不可达，相关页面展示的是固定种子生成的演示数据，不代表后端真实状态。</span>
        <button class="demo-toggle" type="button" @click="expanded = !expanded">
          {{ expanded ? '收起明细' : '展开明细（' + app.demoFailures.length + '）' }}
        </button>
      </div>
      <ul v-show="expanded" class="demo-list">
        <li v-for="f in app.demoFailures" :key="f.key" class="demo-item">
          <span class="demo-req">{{ f.method }} {{ f.path }}</span>
          <span class="demo-reason">{{ f.reason }}</span>
        </li>
      </ul>
    </div>

    <!-- 顶层转场：登录 / 大屏 / 后台壳之间的切换。全站唯一转场形态是 fade（§5.4） -->
    <router-view v-slot="{ Component }">
      <transition name="page-fade" mode="out-in">
        <component :is="Component" />
      </transition>
    </router-view>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { useAppStore } from '@/stores/app'
import { useUserStore } from '@/stores/user'
import { useNotifyStore } from '@/stores/notify'
import { onMockChange, mockState } from '@/utils/request'
import { connectWs } from '@/utils/websocket'

const app = useAppStore()
const user = useUserStore()
const notify = useNotifyStore()

// 应用启动即把主题写到 <html data-theme>：CSS 靠这个属性切整套 token。
// 放在 setup 顶部而不是 onMounted，是为了避免首帧闪一下浅色再变深色。
app.applyTheme()

// 明细默认展开：横幅的价值就是让人一眼看到哪个接口挂了。
// 但手机上展开态占掉视口近三成，把正文挤到第二屏——移动端默认收起，
// 需要明细再点开。这不是"少给信息"，展开按钮上直接写着失败条数。
const expanded = ref(!app.isMobile)

let offMock = null

function onResize() {
  app.updateViewport()
}

onMounted(() => {
  app.updateViewport()
  offMock = onMockChange((v) => app.setDemoMode(v, mockState.failures.map((f) => ({ ...f }))))
  window.addEventListener('resize', onResize)
  if (user.isLogin) {
    connectWs()
    notify.bind()
    notify.fetchUnread()
  }
})

onUnmounted(() => {
  offMock && offMock()
  window.removeEventListener('resize', onResize)
})
</script>

<style scoped>
.app-root {
  /* 竖向 flex：横幅与页面各占一段，横幅多高页面就少多高。
     之前布局壳写死 100vh，横幅出现时整块壳被推下去，
     贴底控件（图谱工具条、时间轴）落到视口外且无处滚动。
     纯 CSS 即可，不需要把横幅高度取出来传给子级。 */
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  background: var(--paper);
}
.demo-banner {
  background: var(--accent-tint);
  border-bottom: var(--line-1);
  border-left: 2px solid var(--warn);
  color: var(--ink-700);
  padding: 8px 24px;
  font-size: 12px;
  line-height: 18px;
}
.demo-head {
  display: flex;
  align-items: center;
  gap: 12px;
  max-width: 1440px;
  margin: 0 auto;
}
.demo-title {
  font-weight: 600;
  color: var(--warn);
  flex: 0 0 auto;
}
.demo-desc {
  color: var(--ink-500);
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.demo-toggle {
  background: none;
  border: 1px solid var(--ink-200);
  border-radius: var(--r-sm);
  color: var(--ink-700);
  font-size: 12px;
  line-height: 18px;
  padding: 2px 8px;
  cursor: pointer;
  flex: 0 0 auto;
  transition: background-color var(--dur-1) var(--ease-out), border-color var(--dur-1) var(--ease-out);
}
.demo-toggle:hover {
  background: var(--card);
  border-color: var(--ink-400);
}
.demo-list {
  list-style: none;
  margin: 8px auto 0;
  padding: 0 0 2px;
  max-width: 1440px;
}
.demo-item {
  display: flex;
  gap: 12px;
  padding: 2px 0;
  font-size: 12px;
  line-height: 18px;
}
.demo-req {
  font-family: var(--font-mono);
  color: var(--ink-700);
  flex: 0 0 auto;
}
.demo-reason {
  color: var(--ink-500);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
@media (max-width: 767px) {
  .demo-banner {
    padding: 8px 12px;
  }
  /* 触控目标：展开/收起是手机上唯一能改这条横幅状态的入口，24px 高太窄 */
  .demo-toggle {
    min-height: 44px;
    padding: 12px;
  }
}
</style>
