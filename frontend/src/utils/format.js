import dayjs from 'dayjs'

// 金额按契约以字符串返回（DECIMAL(10,2)），展示保留 2 位（项目负责人裁决 Q-D）
export function money(v) {
  const n = Number(v)
  return Number.isFinite(n) ? n.toFixed(2) : '-'
}
export function num(v) {
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString('zh-CN') : '-'
}
export function percent(v, digits = 1) {
  const n = Number(v)
  return Number.isFinite(n) ? (n * 100).toFixed(digits) + '%' : '-'
}
export function dt(v) {
  if (!v) return '-'
  const d = dayjs(v)
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm:ss') : String(v)
}
export function day(v) {
  if (!v) return '-'
  const d = dayjs(v)
  return d.isValid() ? d.format('YYYY-MM-DD') : String(v)
}
// ADR-09：每块图表必须标注「数据截至」
export function asOfText(v) {
  return v ? `数据截至 ${dt(v)}` : '数据截止时间未知'
}
export function relative(ts) {
  const t = dayjs(ts)
  if (!t.isValid()) return '-'
  const diff = dayjs().diff(t, 'second')
  if (diff < 0) return t.format('MM-DD HH:mm')
  if (diff < 60) return `${diff} 秒前`
  if (diff < 3600) return `${Math.floor(diff / 60)} 分钟前`
  if (diff < 86400) return `${Math.floor(diff / 3600)} 小时前`
  return t.format('MM-DD HH:mm')
}
