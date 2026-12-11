// 接单闭环的界面口径：状态用语、表单校验、展示整形。
//
// 为什么集中一处：设计规范 8.6 明确「状态用语映射表是界面唯一来源」。
// 散在模板里写死中文字符串，改一处漏三处；而且状态枚举名一旦上屏，
// 就把「published」这种实现词直接给了使用者。
//
// 边界：这里只做展示与校验，不做业务判定。能不能接单、能不能评价由后端
// 状态机说了算——前端提前判一遍只是把按钮先禁掉，不是权威。

/** 状态枚举 → 界面用语（设计规范 8.6）。未知取值不猜，按"状态未知"呈现。 */
export const STATUS_TEXT = {
  published: '待接单',
  accepted: '已接单',
  completed: '已完成',
  cancelled: '已取消'
}

export function statusText(status) {
  if (!status) return '未发布'
  return STATUS_TEXT[status] || '状态未知'
}

/** StatusDot 的 tone：只在"可操作/已终结/异常"三档上有区别，不做彩虹色。 */
export function statusTone(status) {
  if (status === 'published') return 'ok'
  if (status === 'completed') return 'neutral'
  if (status === 'cancelled') return 'warn'
  if (status === 'accepted') return 'ok'
  return 'neutral'
}

/** 取消原因取值与后端枚举一致，界面用可读文案。 */
export const CANCEL_REASON_TEXT = {
  requester: '需求方取消',
  worker: '接单者放弃',
  timeout: '超时未履约'
}

/** 预算校验：设计规范 8.2 的口径——10–500 的整数，文案给动作而不是"参数非法"。 */
export function validateBudget(value) {
  const n = Number(value)
  if (!Number.isFinite(n)) return '预算填写 10–500 的整数'
  if (!Number.isInteger(n)) return '预算填写 10–500 的整数'
  if (n < 10 || n > 500) return '预算填写 10–500 的整数'
  return ''
}

/** 评价三项都是 1–5 的整数；缺项不让提交，避免默认值把信誉拉偏。 */
export function validateScore(value, label) {
  const n = Number(value)
  if (!Number.isInteger(n) || n < 1 || n > 5) return label + '打分 1–5 星，步进 1'
  return ''
}

/** 发布表单整体校验，返回第一条问题（一次只提示一条，避免表单底部堆一片红）。 */
export function validatePublish(form) {
  if (!String(form?.title || '').trim()) return '填写任务名称'
  if (!String(form?.skillCode || '').trim()) return '填写需要的技能'
  if (!String(form?.areaCode || '').trim()) return '填写服务区域'
  return validateBudget(form?.budget)
}

/**
 * 任务编号由前端生成：契约里 taskId 是业务主键，后端不做自增。
 * 用时间戳 + 随机后缀，避免同一秒内两次发布撞号（撞号会被幂等键吞掉，
 * 表现为"发布成功但列表只有一条"——那是最难查的一类问题）。
 */
export function newTaskId(now = Date.now()) {
  const tail = Math.random().toString(36).slice(2, 6).toUpperCase()
  return 'T' + String(now).slice(-9) + tail
}
