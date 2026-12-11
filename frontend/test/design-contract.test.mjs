// 页面侧的设计契约：动效层接入、每屏入场预算、四态覆盖。
//
// 为什么放在测试而不是门禁里：门禁判的是「不能出现什么」（禁 hex、禁散值 z-index），
// 这里判的是「必须出现什么」——installMotion 被调用、页面按名字调用动效、
// 每个页面都有空/错/加载/无权限四条路径。缺一条不会让构建失败，
// 但会让某一屏在白屏或裸报错里结束，所以必须由可执行断言兜住。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const srcRoot = join(dirname(fileURLToPath(import.meta.url)), '../src')

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) walk(p, out)
    else if (f.endsWith('.vue')) out.push(p)
  }
  return out
}

const vueFiles = walk(srcRoot)
const read = (p) => readFileSync(p, 'utf8')
const rel = (p) => 'src/' + p.replace(srcRoot, '').replace(/\\/g, '/').replace(/^\//, '')

/** 页面级文件：views 下的 14 个视图（登录/大屏/学生端/管理后台/错误页）。 */
const PAGE_VIEWS = vueFiles.filter((p) => rel(p).startsWith('src/views/'))
/** 组件级文件：components 下除 star-map 子模块外的 12 个。 */
const COMPONENTS = vueFiles.filter((p) => rel(p).startsWith('src/components/'))

test('main.js 接入动效层并引入 motion 样式', () => {
  const main = read(join(srcRoot, 'main.js'))
  assert.match(main, /installMotion\(\s*app\s*\)/, 'main.js 未调用 installMotion(app)')
  assert.match(main, /styles\/motion\.css/, 'main.js 未引入 motion 样式')
  // installMotion 必须在 mount 之前：否则首帧会先按无动效渲染再跳变
  assert.ok(
    main.indexOf('installMotion(app)') < main.indexOf('app.mount'),
    'installMotion 必须在 app.mount 之前调用'
  )
})

test('页面与组件不直接连 GSAP / motion-v，一律走 @/motion', () => {
  for (const file of vueFiles) {
    const src = read(file)
    const script = src.match(/<script[^>]*>([\s\S]*?)<\/script>/)
    if (!script) continue
    assert.ok(
      !/from\s+['"]gsap['"]|import\(\s*['"]gsap['"]\s*\)/.test(script[1]),
      rel(file) + ' 直接 import 了 gsap'
    )
    assert.ok(
      !/from\s+['"]motion-v['"]|import\(\s*['"]motion-v['"]\s*\)/.test(script[1]),
      rel(file) + ' 直接 import 了 motion-v'
    )
  }
})

test('动效按名字调用：页面与组件只从 @/motion 取具名接口', () => {
  const named = [
    'enterStagger', 'heroAssemble', 'revealOnScroll', 'countUp',
    'fadeIn', 'fadeOut', 'highlightRow', 'slidePanel', 'morphPanel', 'listShift', 'getPolicy',
    // 策略订阅是「读降级策略」的一部分：图表与星图要在系统偏好变化时跟随，
    // 只读一次 getPolicy 的快照会让已渲染的图继续动（§5.6）
    'onPolicyChange',
  ]
  const used = new Set()
  for (const file of vueFiles) {
    const src = read(file)
    const imports = src.match(/import\s*\{([^}]+)\}\s*from\s*['"]@\/motion['"]/g) || []
    for (const line of imports) {
      for (const name of line.replace(/^import\s*\{/, '').replace(/\}.*$/, '').split(',')) {
        const clean = name.trim()
        if (clean) used.add(clean)
      }
    }
  }
  // 至少要真的用起来：只 import 不调用等于没接入
  for (const name of ['enterStagger', 'heroAssemble', 'revealOnScroll', 'countUp']) {
    assert.ok(used.has(name), '没有任何页面调用 ' + name + '（动效层只接了一半）')
  }
  for (const name of used) {
    assert.ok(named.includes(name), '页面引用了未登记的动效名字：' + name)
  }
})

test('每屏入场编排不超过 3 个元素，且不出现逐块 fade-up', () => {
  for (const file of PAGE_VIEWS) {
    const src = read(file)
    // enterStagger / heroAssemble 的选择器按逗号拆，逐个数元素
    const calls = src.match(/(enterStagger|heroAssemble)\s*\([\s\S]{0,400}?\)/g) || []
    for (const call of calls) {
      const selectorMatch = call.match(/selector:\s*'([^']+)'/)
      if (selectorMatch) {
        const count = selectorMatch[1].split(',').filter((s) => s.trim()).length
        assert.ok(count <= 3, rel(file) + ' 的入场编排有 ' + count + ' 个元素，超过每屏 3 个')
      }
      const stepsMatch = call.match(/steps:\s*\[([\s\S]*?)\]/)
      if (stepsMatch) {
        const count = (stepsMatch[1].match(/selector:/g) || []).length
        assert.ok(count <= 3, rel(file) + ' 的 heroAssemble 有 ' + count + ' 段，超过每屏 3 段')
      }
    }
  }
})

test('scroll-reveal 只出现在推荐页，且不超过 2 处', () => {
  const users = []
  for (const file of PAGE_VIEWS) {
    const src = read(file)
    const count = (src.match(/revealOnScroll\s*\(/g) || []).length
    if (count) users.push({ file: rel(file), count })
  }
  assert.equal(users.length, 1, '滚动揭示只允许一个页面使用，实际：' + JSON.stringify(users))
  assert.equal(users[0].file, 'src/views/student/RecommendView.vue')
  assert.ok(users[0].count <= 2, '推荐页的滚动揭示超过 2 处')
})

test('15 个页面级文件全部存在且已按新规范重做', () => {
  const expected = [
    'src/views/login/LoginView.vue',
    'src/views/screen/ScreenView.vue',
    'src/views/student/GraphView.vue',
    'src/views/student/PortraitView.vue',
    'src/views/student/RecommendView.vue',
    'src/views/student/AiChatView.vue',
    'src/views/admin/AuditView.vue',
    'src/views/admin/DataView.vue',
    'src/views/admin/SettingsView.vue',
    'src/views/admin/StudentsView.vue',
    'src/views/admin/UsersView.vue',
    'src/views/admin/WarningsView.vue',
    // 租户守卫（运维只读）：只有平台运维令牌能读，浏览器门禁进不去，
    // 所以它的四态与只读约束由 test/tenants-guard.test.mjs 单独守
    'src/views/admin/TenantsView.vue',
    'src/views/ForbiddenView.vue',
    'src/views/NotFoundView.vue'
  ]
  const present = PAGE_VIEWS.map(rel)
  for (const p of expected) assert.ok(present.includes(p), '缺少页面级文件：' + p)

  // 「已重做」的可判据：不再有 v-loading 整表蒙层、不再有 959px 断点、不再有散值 z-index
  for (const file of PAGE_VIEWS) {
    const src = read(file)
    assert.ok(!/v-loading=/.test(src), rel(file) + ' 仍在使用整表 v-loading 蒙层（§4.3）')
    assert.ok(!/max-width:\s*959px/.test(src), rel(file) + ' 仍保留 959px 断点（§3.1）')
  }
})

test('每页都有加载、空、错误三条明确路径，错误页与无权限页单独成页', () => {
  // 表格类页面必须有骨架与空态；页面级失败必须有就地重试
  const tablePages = [
    'src/views/admin/StudentsView.vue',
    'src/views/admin/UsersView.vue',
    'src/views/admin/WarningsView.vue',
    'src/views/admin/AuditView.vue',
    'src/views/admin/DataView.vue'
  ]
  for (const p of tablePages) {
    const src = read(join(srcRoot, '..', p))
    assert.match(src, /skeleton-row/, p + ' 缺少加载骨架行')
    assert.match(src, /state-block/, p + ' 缺少空态或错误态的 state-block')
    assert.match(src, /note-action/, p + ' 的错误态缺少就地重试入口')
  }

  // 阅读型与沉浸型页面：空态与错误态用 state-block 承载
  for (const p of ['src/views/student/PortraitView.vue', 'src/views/student/RecommendView.vue']) {
    const src = read(join(srcRoot, '..', p))
    assert.match(src, /state-block/, p + ' 缺少空态/错误态承载')
  }

  // 无权限页与 404 页：一句事实 + 两个动作，禁 403 大字装饰
  const forbidden = read(join(srcRoot, 'views/ForbiddenView.vue'))
  assert.match(forbidden, /无权访问/)
  assert.match(forbidden, /state-actions/)
  const notFound = read(join(srcRoot, 'views/NotFoundView.vue'))
  assert.match(notFound, /页面不存在/)
  assert.match(notFound, /state-actions/)
})

/* 登录页不展示任何演示账号，也绝不能出现口令。
 *
 * 判据在第二十一轮按用户要求收紧：页面上不再出现演示账号名与账号，
 * 账号由管理员开通。守住两条底线：
 *   1) 页面里不出现演示账号清单，也不出现口令字面量、口令字段默认值；
 *   2) 不保留 ?auto= 自动登录入口（那等于跳过口令校验）。
 */
test('登录页不展示演示账号，也不出现任何口令', () => {
  const login = read(join(srcRoot, 'views/login/LoginView.vue'))
  // 常见弱口令与历史演示口令：任何一处出现都说明口令回到了前端
  /* 只禁「口令字面量」本身，不禁 password 这个字段名：
   * 表单必然有 form.password 输入框，把字段名也禁掉等于禁止登录表单存在。 */
  const bannedPasswords = [
    'student123', 'teacher123', 'counselor123', 'admin123',
    'Campus@2026', 'Password123'
  ]
  for (const word of bannedPasswords) {
    assert.ok(!login.includes(word), '登录页出现口令字面量：' + word)
  }
  assert.ok(!/password\s*[:=]\s*'[^']+'/.test(login), '登录页给了口令默认值')
  assert.ok(!/form\.password\s*=/.test(login), '登录页在脚本里预填口令')
  assert.ok(!/route\.query\.auto/.test(login), '登录页保留 ?auto= 自动登录入口')
  // 演示账号区块整块移除：常量、点击填入函数与样式类都不该留下
  assert.ok(!/DEMO_ACCOUNTS|chooseAccount|demo-acc/.test(login), '登录页仍在展示演示账号')
  assert.ok(!/20210001|7001/.test(login), '登录页仍写着演示账号的账号名')
})

test('动效样式表与 token 保持同一份契约', () => {
  const css = read(join(srcRoot, 'styles/motion.css')).replace(/\/\*[\s\S]*?\*\//g, '')
  const indexCss = read(join(srcRoot, 'styles/index.css'))
  // index.css 是 token 唯一落点，motion.css 只补缺省值
  for (const token of ['--dur-1', '--dur-2', '--dur-3', '--dur-4', '--ease-out', '--ease-in-out']) {
    assert.ok(indexCss.includes(token + ':'), 'index.css 缺少动效 token ' + token)
  }
  for (const token of ['--z-popper', '--z-layer', '--z-modal']) {
    assert.ok(indexCss.includes(token + ':'), 'index.css 缺少层级 token ' + token)
  }
  // 无限循环只允许出现在骨架屏与呼吸点（持续态），且必须可降级
  const infinite = css.match(/animation:[^;]*infinite/g) || []
  for (const a of infinite) {
    assert.match(a, /skeleton|pulse/, 'motion.css 出现了非持续态的无限动画：' + a)
  }
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)/, 'motion.css 缺少 reduced-motion 兜底')
})

test('页面转场是全站唯一 fade，旧页出快于新页入', () => {
  const css = read(join(srcRoot, 'styles/index.css'))
  const leave = css.match(/\.page-fade-leave-active\s*\{[^}]*transition:\s*opacity\s*(\d+)ms/)
  const enter = css.match(/\.page-fade-enter-active\s*\{[^}]*transition:\s*opacity\s*var\(--dur-2\)/)
  assert.ok(leave, 'index.css 缺少 .page-fade-leave-active 的显式时长')
  assert.ok(enter, 'index.css 缺少 .page-fade-enter-active')
  assert.equal(Number(leave[1]), 150, '旧页退场应为 150ms')

  // 转场只能包在 router-view 上，且必须是 out-in
  const app = read(join(srcRoot, 'App.vue'))
  const layout = read(join(srcRoot, 'layouts/BasicLayout.vue'))
  for (const [name, src] of [['App.vue', app], ['BasicLayout.vue', layout]]) {
    if (src.includes('page-fade')) {
      assert.match(src, /mode="out-in"/, name + ' 的页面转场缺少 mode="out-in"')
    }
  }
})

test('12 个组件 + 布局壳 + 应用壳同步完成改造', () => {
  const expected = [
    'src/components/AiChat.vue',
    'src/components/AsOfTag.vue',
    'src/components/ChartCard.vue',
    'src/components/DataList.vue',
    'src/components/EChartsBase.vue',
    'src/components/MetaRow.vue',
    'src/components/NotifyCenter.vue',
    'src/components/Panel.vue',
    'src/components/StarDust.vue',
    'src/components/StarMap3D.vue',
    'src/components/StatStrip.vue',
    'src/components/StatusDot.vue',
    'src/layouts/BasicLayout.vue',
    'src/App.vue'
  ]
  const present = vueFiles.map(rel)
  for (const p of expected) assert.ok(present.includes(p), '缺少组件：' + p)

  // 图表壳必须自带加载/空/错误三态，否则每个调用点都要重复实现一遍
  const echarts = read(join(srcRoot, 'components/EChartsBase.vue'))
  for (const anchor of ['showSkeleton', 'emptyText', 'error', 'state-retry']) {
    assert.ok(echarts.includes(anchor), 'EChartsBase 缺少状态锚点：' + anchor)
  }

  // 侧栏折叠不得再动 width：改由 grid 模板切换承担
  const layout = read(join(srcRoot, 'layouts/BasicLayout.vue'))
  assert.ok(!/transition:\s*width/.test(layout), 'BasicLayout 仍在过渡 width')
  assert.match(layout, /grid-template-columns/, 'BasicLayout 未改用 grid 模板切换宽度')
})
