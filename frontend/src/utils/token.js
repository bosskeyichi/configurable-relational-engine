// JWT 存 localStorage + 自定义 Header（架构 §9.4：不用 Cookie 会话，天然免疫 CSRF）
const TOKEN_KEY = 'campus.token'
const REFRESH_KEY = 'campus.refreshToken'
const USER_KEY = 'campus.user'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}
export function getRefreshToken() {
  return localStorage.getItem(REFRESH_KEY) || ''
}
export function getUser() {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || 'null')
  } catch {
    return null
  }
}
export function saveSession(data) {
  if (data?.token) localStorage.setItem(TOKEN_KEY, data.token)
  if (data?.refreshToken) localStorage.setItem(REFRESH_KEY, data.refreshToken)
  if (data?.user) localStorage.setItem(USER_KEY, JSON.stringify(data.user))
}
export function saveUser(user) {
  if (user) localStorage.setItem(USER_KEY, JSON.stringify(user))
}
export function clearSession() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(REFRESH_KEY)
  localStorage.removeItem(USER_KEY)
}
