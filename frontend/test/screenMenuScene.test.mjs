// 大屏首屏失败与菜单场景分组的回归断言。
// 截图里医院场景仍同时显示学生端/员工端/医护端，且大屏失败时一屏空白无重试口径，
// 这两类问题门禁判不出来（门禁只查禁词与样式），必须把口径钉成可执行事实。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')
const has = (text, needle, msg) => assert.equal(text.includes(needle), true, msg || '缺少：' + needle)
const notHas = (text, needle, msg) => assert.equal(text.includes(needle), false, msg || '不该出现：' + needle)

const screen = read('src/views/screen/ScreenView.vue')
const layout = read('src/layouts/BasicLayout.vue')
const sceneX = read('src/utils/sceneX.js')

// —— 大屏：首屏失败给重试与降级口径 ——

test('大屏首屏失败有明确标题、原因、重试按钮与降级说明', () => {
  has(screen, 'v-else-if="firstError"')
  has(screen, '大屏数据没能加载出来')
  has(screen, '@click="reloadAll"')
  has(screen, '当前显示空占位，不会用估算值冒充')
  has(screen, '点「重新加载」立即重试')
  has(screen, '每 60 秒的自动刷新也会回填')
})

test('大屏重试有防重入门闸，且失败也一定放开按钮', () => {
  has(screen, 'const retrying = ref(false)')
  has(screen, ':disabled="retrying"')
  has(screen, 'if (retrying.value) return')
  has(screen, 'retrying.value = true')
  has(screen, 'Promise.all([loadSceneModel(), loadOverview(true)])')
  // 真实浏览器实测：重试时若场景接口抛错，没有 finally 会让按钮永久停在 disabled
  has(screen, 'try {\n    await Promise.all([loadSceneModel(), loadOverview(true)])', '重试未包 try')
  has(screen, '} finally {\n    retrying.value = false\n  }', '重试失败没有 finally 释放按钮')
})

test('大屏仅首屏失败清空数据，轮询失败保留上一次成功快照', () => {
  has(screen, 'async function loadOverview(initial = false)')
  has(screen, "if (DATA_MODE === 'real' && initial)")
  assert.equal(/loadOverview()s*{s*[sS]{0,600}?overview.value = { kpi: {}/.test(screen), false,
    '轮询失败仍可能清空整屏数据')
})

// —— 菜单：三个「端」收敛到当前 persona ——

test('三种端名统一收敛到当前 persona，行业视图与管理后台不被改写', () => {
  // 收敛下沉到 groupLabel：布局只调用一次，不再自留端名清单
  has(layout, 'groupLabel(route.meta?.group, scene.persona.value.label)')
  has(layout, 'groupLabel(r.meta.group, scene.persona.value.label)')
  notHas(layout, 'PERSONA_GROUPS', '布局仍自留一份端名清单')
  notHas(layout, 'asPersonaGroup', '布局仍保留旧的收敛函数')
  // 端名清单只有三种；多写一个就会把「行业视图」这类功能分组也换成 persona
  has(sceneX, "const PERSONA_GROUPS = ['学生端', '员工端', '医护端']")
  has(sceneX, 'PERSONA_GROUPS.includes(group) && personaLabel ? personaLabel : group')
})

test('菜单分组仍按场景 ui.nav 裁剪，没有改成按 sceneId 硬编码', () => {
  has(layout, 'scene.allowsPage(r.meta.page)')
  has(layout, 'scene.allowsAbility(r.meta.ability)')
  notHas(layout, "scene.sceneId.value === 'hospital'")
  notHas(layout, "sceneId === 'hospital'")
})
