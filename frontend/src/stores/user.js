import { defineStore } from 'pinia'
import { authApi, userApi } from '@/api'
import { getToken, getUser, saveSession, saveUser, clearSession } from '@/utils/token'
import { connectWs, disconnectWs } from '@/utils/websocket'

/**
 * 用户与权限 store —— 对接 ADR-06：
 * 权限点（permissions）决定按钮级可见性，数据范围（scope）决定入口可见性，
 * 但真正的拦截在后端 L1/L2/L3，前端隐藏只做体验优化（§9.4 明确要求）。
 */
export const useUserStore = defineStore('user', {
  state: () => ({
    token: getToken(),
    user: getUser(),
    permissions: [],
    menus: [],
    loaded: false
  }),
  getters: {
    isLogin: (s) => !!s.token,
    roles: (s) => s.user?.roles || [],
    scope: (s) => s.user?.scope || 'SELF',
    displayName: (s) => s.user?.name || s.user?.account || '未登录',
    isAdmin() {
      return this.roles.includes('ADMIN')
    },
    // 学生只能看自己；教师/辅导员/管理员可看学生列表
    canViewStudents() {
      return this.roles.some((r) => ['TEACHER', 'COUNSELOR', 'ADMIN'].includes(r))
    },
    hasPerm() {
      return (code) => this.permissions.includes(code)
    }
  },
  actions: {
    async login(form) {
      const data = await authApi.login(form)
      saveSession(data)
      this.token = data.token
      this.user = data.user
      this.loaded = false
      /* 账号所属场景随登录响应下发，存到 user 上：
       * 登录页据此刷新场景声明并跳到该场景首页，刷新页面后也还能读到。 */
      if (data?.sceneId) {
        this.user = { ...this.user, sceneId: data.sceneId }
        /* 必须写回本地存储。
         *
         * 上面 saveSession(data) 存的是登录响应里的 user，那份没有 sceneId；
         * 补上 sceneId 后不重存的话，刷新页面时 user 从 localStorage 恢复，
         * sceneId 就没了。后果是路由 "/" 的 redirect 取不到场景、
         * 回落成 campus，企业/医院账号被送进 /student/portrait，
         * 再被 L3 场景校验判成「当前场景不支持」——像功能没做。 */
        saveUser(this.user)
      }
      await this.loadPermissions()
      connectWs()
      return data
    },
    async loadPermissions() {
      if (!this.user) return
      const info = await authApi.permissions(this.user)
      this.permissions = info?.permissions || []
      this.menus = info?.menus || []
      if (info?.scope) {
        this.user = { ...this.user, scope: info.scope }
        saveUser(this.user)
      }
      this.loaded = true
    },
    async refreshProfile() {
      const p = await userApi.me()
      this.user = { ...this.user, ...p }
      saveUser(this.user)
      return p
    },
    async logout() {
      try {
        await authApi.logout()
      } catch {
        /* 网络异常也允许本地登出 */
      }
      this.reset()
    },
    reset() {
      disconnectWs()
      clearSession()
      this.token = ''
      this.user = null
      this.permissions = []
      this.menus = []
      this.loaded = false
    }
  }
})
