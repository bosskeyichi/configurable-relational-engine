import { ref, onUnmounted } from 'vue'
import service, { DATA_MODE } from '@/utils/request'
import { analyticsApi } from '@/api'

/**
 * 导出任务的四态机。
 *
 * 状态取值与来源：
 * - idle      未发起
 * - submitted 已提交，等第一次轮询结果（前端本地态，后端没有对应值）
 * - running   后端 status=RUNNING
 * - success   后端 status=SUCCESS
 * - failed    后端 status=FAILED，或请求本身失败
 *
 * 契约 §9.4 只定义了 RUNNING|SUCCESS|FAILED 三态。
 * 「已提交」是前端补的第四态：POST 返回后到第一次轮询之间有一段时间，
 * 不给这段状态，按钮点完看起来像没反应。
 */

const POLL_INTERVAL = 1200
const POLL_TIMEOUT = 120000

/**
 * 把后端/网络的失败原因翻成人能读的话。
 *
 * 约束：analytics-service 的 GlobalExceptionHandler.handleBiz 调的是 ApiResponse.fail(ec)，
 * 只发错误码对应的通用描述，BizException 里的具体 message 全被丢掉。
 * 实测三种不同失败（taskId 不存在 / 缺 X-Task-Id 头 / reportType 非法）返回的都是
 * {"code":10001,"message":"参数校验失败"}，靠后端文案分不出原因。
 * 所以这里按场景给出可操作提示，而不是原样回显「参数校验失败」。
 */
function readableError(err, fallback) {
  const body = err?.data || err
  const code = body?.code
  const msg = body?.message
  if (code === 40009) return '同时进行的导出太多（最多 2 个），请等前面的导出完成'
  if (code === 30001) return '导出行数超过上限，请缩小筛选范围'
  // 10001 覆盖范围很宽（参数非法、任务不存在、缺请求头），这里给通用的重试方向
  if (code === 10001) return '导出请求被拒绝：可能是筛选条件不合法，或该导出任务已不存在。调整条件后重试'
  if (msg) return msg
  if (err?.message) return err.message
  return fallback
}

/** 从 Content-Disposition 取文件名。后端用的是 filename*=UTF-8''<编码>，不是普通 filename=。 */
function parseFileName(headers, fallbackBase, format) {
  const cd = headers?.['content-disposition'] || headers?.['Content-Disposition'] || ''
  const star = /filename\*=UTF-8''([^;]+)/i.exec(cd)
  if (star) {
    try {
      return decodeURIComponent(star[1].trim())
    } catch {
      return star[1].trim()
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(cd)
  if (plain) return plain[1].trim()
  // 头缺失时用任务号兜底：不自己拼业务名，避免和后端命名不一致
  return fallbackBase + '.' + (format === 'PDF' ? 'pdf' : 'xlsx')
}

export function useExport() {
  const state = ref('idle')
  const taskId = ref('')
  const fileName = ref('')
  const size = ref(0)
  const rowCount = ref(0)
  const error = ref('')
  const elapsed = ref(0)

  let timer = null
  let startedAt = 0
  let disposed = false

  function stopPolling() {
    if (timer) {
      clearTimeout(timer)
      timer = null
    }
  }

  function reset() {
    stopPolling()
    state.value = 'idle'
    taskId.value = ''
    fileName.value = ''
    size.value = 0
    rowCount.value = 0
    error.value = ''
    elapsed.value = 0
  }

  /**
   * 下载必须带 X-Task-Id：后端 ExportController 用 artifact(taskId) 定位文件，
   * 缺这个头直接 40002；而 downloadUrl 里只有 fileId，不含 taskId。
   * 所以不能用 window.open 或 <a href>，它们无法附加自定义请求头。
   */
  async function download(task, format) {
    const url = '/analytics/export/download/' + (task.fileId ?? '')
    const res = await service.get(url, {
      responseType: 'blob',
      headers: { 'X-Task-Id': task.taskId }
    })
    const blob = res instanceof Blob ? res : new Blob([res])
    // 文件名优先级：服务端 VO 的 fileName（中文业务名）> Content-Disposition > taskId 兜底。
    // 原因是后端 download() 用 path.getFileName() 作为响应头文件名，而磁盘文件叫 taskId.xlsx，
    // 实测下发的是 "exp-xxx.xlsx"；中文名只在 VO.fileName 里。若只读响应头，用户会拿到任务号文件名。
    const name = task.fileName || parseFileName(res?.headers, task.taskId || 'export', format)
    const objectUrl = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = objectUrl
    a.download = name
    document.body.appendChild(a)
    a.click()
    a.remove()
    // 立刻 revoke 会让部分浏览器来不及接管，下一个宏任务再释放
    setTimeout(() => URL.revokeObjectURL(objectUrl), 0)
    return { name, size: blob.size }
  }

  async function poll(t) {
    if (disposed) return
    elapsed.value = Math.round((Date.now() - startedAt) / 1000)
    try {
      const vo = await analyticsApi.exportStatus(t.taskId)
      const status = String(vo?.status || '').toUpperCase()
      rowCount.value = vo?.rowCount || 0
      if (status === 'SUCCESS') {
        state.value = 'success'
        fileName.value = vo.fileName || ''
        size.value = vo.size || 0
        try {
          const got = await download({ ...vo, taskId: t.taskId }, t.format)
          fileName.value = got.name
          size.value = got.size || size.value
        } catch (e) {
          state.value = 'failed'
          error.value = readableError(e, '文件生成成功但下载失败')
        }
        stopPolling()
        return
      }
      if (status === 'FAILED') {
        state.value = 'failed'
        error.value = vo?.message || '后台生成失败，未返回具体原因'
        stopPolling()
        return
      }
      state.value = 'running'
      if (Date.now() - startedAt > POLL_TIMEOUT) {
        state.value = 'failed'
        error.value = '等待超过 2 分钟仍未完成，已停止等待，可稍后重新导出'
        stopPolling()
        return
      }
      timer = setTimeout(() => poll(t), POLL_INTERVAL)
    } catch (e) {
      state.value = 'failed'
      error.value = readableError(e, '查询导出进度失败')
      stopPolling()
    }
  }

  /**
   * 发起导出。同步与异步两种返回都要处理：
   * 契约 §9.3 规定 ≤5 万行同步返回 fileId（直接可下），>5 万行或 async=true 返回 RUNNING。
   */
  async function start({ reportType, format, params }) {
    reset()
    state.value = 'submitted'
    startedAt = Date.now()
    try {
      const vo = await analyticsApi.export({ reportType, format, params, async: true })
      if (!vo?.taskId) {
        state.value = 'failed'
        error.value = '后端没有返回任务号'
        return
      }
      taskId.value = vo.taskId
      const status = String(vo.status || '').toUpperCase()
      if (status === 'SUCCESS' && vo.fileId) {
        state.value = 'success'
        fileName.value = vo.fileName || ''
        size.value = vo.size || 0
        rowCount.value = vo.rowCount || 0
        const got = await download({ ...vo, taskId: vo.taskId }, format)
        fileName.value = got.name
        size.value = got.size || size.value
        return
      }
      state.value = 'running'
      timer = setTimeout(() => poll({ taskId: vo.taskId, format }), POLL_INTERVAL)
    } catch (e) {
      state.value = 'failed'
      error.value = readableError(e, '发起导出失败')
    }
  }

  onUnmounted(() => {
    disposed = true
    stopPolling()
  })

  return { state, taskId, fileName, size, rowCount, error, elapsed, start, reset, dataMode: DATA_MODE }
}
