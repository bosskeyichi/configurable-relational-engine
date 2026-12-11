// Vue 侧的动效接入层。
//
// 页面用 composable 而不是自己拼 matchMedia：策略单例只有一份（runtime.js），
// 组件卸载时取消订阅，避免路由来回切换后订阅者越积越多。

import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { getPolicy, initMotion, onPolicyChange } from '@/motion/runtime.js'
import { syncMotionClasses, CLASSES } from '@/motion/css.js'
import { enterStagger, stopAll } from '@/motion/gsap.js'

/**
 * 名字：useMotion
 * 用途：把动效策略接到组件里——模板可按 motion.tier 决定要不要渲染带动效的版本。
 * 时序：无自身时长；只负责状态同步与生命周期收尾。
 * 降级：策略变化（用户切到减少动效）时组件自动拿到新值，无需刷新。
 *
 * @param {{ root?: HTMLElement, staggerOnMount?: string }} options
 */
export function useMotion(options = {}) {
  const policy = shallowRef(getPolicy())
  const stop = onPolicyChange((next) => { policy.value = next })

  onMounted(() => {
    initMotion(window)
    policy.value = getPolicy()
    syncMotionClasses(document.documentElement, policy.value.tier)
    if (options.root && options.staggerOnMount) {
      enterStagger(options.root, { selector: options.staggerOnMount })
    }
  })

  onBeforeUnmount(() => {
    stop()
    if (options.root) stopAll(options.root)
  })

  return {
    policy,
    tier: computed(() => policy.value.tier),
    reduced: computed(() => policy.value.tier === 'minimal'),
    classes: CLASSES,
  }
}

/**
 * 名字：useMotionClass
 * 用途：把「是否挂动效类」交给策略决定，模板只需 :class="motionClass"。
 * 降级：minimal 档返回空串，元素以终态呈现。
 * @param {string} className CSS 层的动效类名（见 CLASSES）
 */
export function useMotionClass(className) {
  const policy = ref(getPolicy())
  const stop = onPolicyChange((next) => { policy.value = next })
  onBeforeUnmount(() => stop())
  return computed(() => (policy.value.tier === 'minimal' ? '' : className))
}
