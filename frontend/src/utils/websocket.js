import { getToken } from '@/utils/token'
import { ElNotification } from 'element-plus'

/**
 * WebSocket 客户端 —— 严格按 docs/API契约.md §7.1 与 ADR-18 实现：
 * - 唯一入口 notification-service：ws://host/ws/notify?token=<jwt>
 * - 心跳：客户端每 25s 发 {"type":"PING"}，服务端回 {"type":"PONG"}；60s 无心跳断开
 * - 断线重连：指数退避（1s→2s→4s→8s→16s→30s 封顶），重连后拉未读补偿（§7.3）
 * - 下行消息：{msgType: WARNING|NOTICE|SYSTEM, msgId, timestamp, payload:{title,content,level,bizId}}
 */

const PING_INTERVAL = 25000
const PONG_TIMEOUT = 60000
const MAX_BACKOFF = 30000

let socket = null
let pingTimer = null
let pongTimer = null
let reconnectTimer = null
let retry = 0
let manualClose = false
let currentToken = ''

const listeners = new Set()
const statusListeners = new Set()
/* 私信帧单独一列监听。私信没有 msgType，混进 listeners 会让通知中心的
 * 「未读通知数」把私信也算进去，两个未读口径当场打架。 */
const dmListeners = new Set()
export const wsState = { connected: false, lastMessageAt: 0, retry: 0 }

function notifyStatus() {
  wsState.retry = retry
  statusListeners.forEach((fn) => fn(wsState))
}

export function onWsMessage(fn) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
/** 订阅私信帧（{type:'DM', senderId, senderName, content, sentAt}）。返回取消订阅。 */
export function onWsDm(fn) {
  dmListeners.add(fn)
  return () => dmListeners.delete(fn)
}

export function onWsStatus(fn) {
  statusListeners.add(fn)
  fn(wsState)
  return () => statusListeners.delete(fn)
}

function wsUrl(token) {
  const base = import.meta.env.VITE_WS_URL || ''
  if (base) return `${base}/ws/notify?token=${encodeURIComponent(token)}`
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${location.host}/ws/notify?token=${encodeURIComponent(token)}`
}

export function connectWs() {
  const token = getToken()
  if (!token) return
  if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) return

  manualClose = false
  currentToken = token

  try {
    socket = new WebSocket(wsUrl(token))
  } catch (e) {
    scheduleReconnect()
    return
  }

  socket.onopen = () => {
    retry = 0
    wsState.connected = true
    notifyStatus()
    startHeartbeat()
  }

  socket.onmessage = (event) => {
    wsState.lastMessageAt = Date.now()
    let msg
    try {
      msg = JSON.parse(event.data)
    } catch {
      return
    }
    // 心跳应答
    if (msg.type === 'PONG') {
      clearTimeout(pongTimer)
      return
    }
    /* 私信走独立分发：它没有 msgType，落到下面的通知分支会被当成一条系统通知弹出来，
     * 而页面其实已经能按会话把消息放对位置。 */
    if (msg.type === 'DM') {
      dmListeners.forEach((fn) => {
        try {
          fn(msg)
        } catch (e) {
          console.error('[ws dm listener]', e)
        }
      })
      return
    }
    if (msg.msgType) {
      if (msg.msgType === 'WARNING') popWarning(msg)
      listeners.forEach((fn) => {
        try {
          fn(msg)
        } catch (e) {
          console.error('[ws listener]', e)
        }
      })
    }
  }

  socket.onclose = () => {
    wsState.connected = false
    notifyStatus()
    stopHeartbeat()
    if (!manualClose) scheduleReconnect()
  }

  socket.onerror = () => {
    // 交由 onclose 处理重连
  }
}

function startHeartbeat() {
  stopHeartbeat()
  pingTimer = setInterval(() => {
    if (socket?.readyState !== WebSocket.OPEN) return
    socket.send(JSON.stringify({ type: 'PING' }))
    clearTimeout(pongTimer)
    pongTimer = setTimeout(() => {
      // 60s 未收到 PONG → 主动断开触发重连
      try {
        socket.close()
      } catch {
        /* noop */
      }
    }, PONG_TIMEOUT)
  }, PING_INTERVAL)
}
function stopHeartbeat() {
  clearInterval(pingTimer)
  clearTimeout(pongTimer)
  pingTimer = null
  pongTimer = null
}

function scheduleReconnect() {
  if (manualClose) return
  if (!currentToken || !getToken()) return
  clearTimeout(reconnectTimer)
  retry += 1
  const delay = Math.min(1000 * Math.pow(2, retry - 1), MAX_BACKOFF)
  notifyStatus()
  reconnectTimer = setTimeout(() => connectWs(), delay)
}

// 预警红色弹窗（ADR-05：端到端 ≤5s，红色醒目）
function popWarning(msg) {
  const p = msg.payload || {}
  ElNotification({
    title: p.title || '困难学生预警',
    dangerouslyUseHTMLString: false,
    message: `${p.content || ''}${p.bizId ? `（预警 #${p.bizId}）` : ''}`,
    type: 'error',
    duration: 10000,
    position: 'top-right',
    customClass: 'warning-notification'
  })
}

export function disconnectWs() {
  manualClose = true
  clearTimeout(reconnectTimer)
  stopHeartbeat()
  wsState.connected = false
  notifyStatus()
  if (socket) {
    try {
      socket.close()
    } catch {
      /* noop */
    }
    socket = null
  }
}
