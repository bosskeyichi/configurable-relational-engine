import { defineStore } from 'pinia'
import { notifyApi } from '@/api'
import { wsState, onWsMessage, onWsStatus } from '@/utils/websocket'

/**
 * 通知与实时预警 store：
 * - WebSocket 消息统一入口（notification-service 推送，ADR-18）
 * - 实时折线图滚动缓冲（大屏 / 预警中心共用）
 * - 未读数补偿（断线重连后拉 §7.3）
 */
export const useNotifyStore = defineStore('notify', {
  state: () => ({
    unread: { total: 0, byType: { WARNING: 0, NOTICE: 0, SYSTEM: 0 } },
    messages: [],
    connected: false,
    liveWarnings: [], // 最近推送的预警（红框列表用）
    series: { x: [], gate: [], consume: [] }, // 实时折线图数据
    maxPoints: 30,
    _bound: false // WS 监听只绑定一次（内部标记）
  }),
  getters: {
    unreadTotal: (s) => s.unread.total,
    connectedState: () => wsState.connected
  },
  actions: {
    bind() {
      if (this._bound) return
      this._bound = true
      onWsMessage((msg) => this.pushMessage(msg))
      onWsStatus((st) => {
        this.connected = st.connected
        if (st.connected) this.fetchUnread()
      })
    },
    pushMessage(msg) {
      this.messages.unshift({
        msgId: msg.msgId,
        msgType: msg.msgType,
        title: msg.payload?.title || '',
        content: msg.payload?.content || '',
        createdAt: msg.timestamp,
        read: false,
        bizId: msg.payload?.bizId
      })
      if (this.messages.length > 50) this.messages.pop()
      if (msg.msgType === 'WARNING') {
        this.liveWarnings.unshift({
          warningId: msg.payload?.bizId,
          title: msg.payload?.title,
          content: msg.payload?.content,
          level: msg.payload?.level || 'HIGH',
          occurredAt: msg.timestamp
        })
        if (this.liveWarnings.length > 10) this.liveWarnings.pop()
        this.unread.byType.WARNING += 1
      } else if (msg.msgType === 'NOTICE') {
        this.unread.byType.NOTICE += 1
      } else {
        this.unread.byType.SYSTEM += 1
      }
      this.unread.total += 1
    },
    async fetchUnread() {
      try {
        const data = await notifyApi.unread()
        /* 接口正常返回 null 或结构缺失时不能覆盖 state：
         * unreadTotal getter 被布局头部直接使用，置空会让整页渲染崩溃。 */
        if (!data || typeof data.total !== 'number' || !data.byType) return
        this.unread = {
          total: data.total,
          byType: { WARNING: 0, NOTICE: 0, SYSTEM: 0, ...data.byType }
        }
      } catch {
        /* 静默失败 */
      }
    },
    async fetchMessages() {
      try {
        const page = await notifyApi.messages({ page: 1, size: 20 })
        this.messages = page.records || []
      } catch {
        /* 静默失败 */
      }
    },
    async markRead(msgId) {
      await notifyApi.read(msgId)
      const hit = this.messages.find((m) => m.msgId === msgId)
      if (hit && !hit.read) {
        hit.read = true
        this.unread.total = Math.max(0, this.unread.total - 1)
      }
    },
    async markAllRead(msgType) {
      await notifyApi.readAll(msgType)
      this.messages.forEach((m) => {
        if (!msgType || m.msgType === msgType) m.read = true
      })
      this.unread.total = 0
      this.unread.byType = { WARNING: 0, NOTICE: 0, SYSTEM: 0 }
    },
    // 实时折线图：追加一个点（最多保留 maxPoints 个，滚动）
    pushPoint({ x, gate, consume }) {
      this.series.x.push(x)
      this.series.gate.push(gate)
      this.series.consume.push(consume)
      while (this.series.x.length > this.maxPoints) {
        this.series.x.shift()
        this.series.gate.shift()
        this.series.consume.shift()
      }
    },
    seedSeries(points) {
      this.series.x = points.map((p) => p.hour)
      this.series.gate = points.map((p) => p.count)
      this.series.consume = points.map(() => 0)
    }
  }
})
