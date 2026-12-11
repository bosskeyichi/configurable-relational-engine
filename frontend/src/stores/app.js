import { defineStore } from 'pinia'

/**
 * 全局 UI 状态：主题（大屏深色 / 后台浅色）、侧边栏折叠、演示降级横幅（ADR-09 展示口径提示）
 */
const THEME_KEY = 'campus.theme'

/**
 * 读初始主题：优先用户上次的选择（localStorage），
 * 没有选择时才跟随系统 prefers-color-scheme。
 * 这样「手动切过」的意图不会被系统设置覆盖——用户点过一次深色，
 * 下次打开就该还是深色，而不是又回到跟随系统。
 */
function initialTheme() {
  try {
    const saved = localStorage.getItem(THEME_KEY)
    if (saved === 'light' || saved === 'dark') return saved
  } catch { /* localStorage 不可用时静默跟随系统 */ }
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}

export const useAppStore = defineStore('app', {
  state: () => ({
    collapsed: false,
    // 主题：light | dark。由 <html data-theme> 驱动整套 token，
    // 不靠 JS 逐条改样式——两套 token 都在 CSS 里，切换只换一个属性。
    theme: initialTheme(),
    demoMode: false, // 由 request.js 的 mock 降级触发
    demoFailures: [], // 降级横幅展示的失败接口明细（方法/路径/原因）
    isMobile: window.innerWidth < 768,
    isTablet: window.innerWidth >= 768 && window.innerWidth < 1200
  }),
  actions: {
    toggleCollapse() {
      this.collapsed = !this.collapsed
    },
    setTheme(next) {
      this.theme = next === 'dark' ? 'dark' : 'light'
      try { localStorage.setItem(THEME_KEY, this.theme) } catch { /* 忽略写入失败 */ }
      this.applyTheme()
    },
    toggleTheme() {
      this.setTheme(this.theme === 'dark' ? 'light' : 'dark')
    },
    /** 把当前主题写到 <html data-theme>，CSS 据此切换整套 token。 */
    applyTheme() {
      document.documentElement.setAttribute('data-theme', this.theme)
    },
    setDemoMode(v, failures = []) {
      this.demoMode = v
      this.demoFailures = failures
    },
    updateViewport() {
      const w = window.innerWidth
      this.isMobile = w < 768
      this.isTablet = w >= 768 && w < 1200
      if (this.isMobile) this.collapsed = true
    }
  }
})
