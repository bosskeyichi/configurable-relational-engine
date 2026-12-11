// 手动触发画像批处理时传的作业名必须是后端配置里的键。
//
// 触发接口的 jobName 直接拿去查 lake.trigger.commands，名字对不上就回「未知作业」，
// 页面上只会看到一句「触发失败」。这类错误不会被编译或 SFC 自检拦住，
// 只能靠断言把前后端两处的字符串钉在一起。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')

const view = read('src/views/admin/DataView.vue')
const mock = read('src/utils/mock.js')

test('触发画像批处理传后端配置的作业名 PortraitBatchJob', () => {
  assert.equal(view.includes("triggerJob('PortraitBatchJob'"), true, '触发时必须用配置里的作业名')
  assert.equal(view.includes("triggerJob('portrait-batch'"), false, '旧名字查不到配置，后端会回未知作业')
})

test('作业名与 data-service 的触发配置同名', () => {
  const yml = read('../backend/data-service/src/main/resources/application.yml')
  // 前端与后端是两份独立文本，只断言前端写对了字面量并不够：
  // 后端改了键名而前端没跟，接口照样回未知作业，所以这里直接比对配置源。
  assert.equal(yml.includes('PortraitBatchJob:'), true, '后端配置里应有这个键')
  assert.equal(yml.includes('portrait-batch:'), false, '旧键名不应再存在')
})

test('作业名对不上时给可读提示，不落到通用兜底文案', () => {
  assert.equal(view.includes('40001'), true, '作业名错误走参数类错误码，要单独识别')
  assert.equal(view.includes('后端没有这个作业'), true)
})

test('演示数据里的作业名与真实配置一致', () => {
  assert.equal(mock.includes("jobName: 'PortraitBatchJob'"), true, '演示数据不能再用另一套名字')
})
