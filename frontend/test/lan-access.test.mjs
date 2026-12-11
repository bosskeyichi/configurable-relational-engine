// 局域网多设备访问：监听地址与来源白名单的结构契约。
//
// 为什么要这条测试：监听地址只有一行配置，改回写死 127.0.0.1 或直接开成 0.0.0.0
// 都不会让任何现有门禁变红——前者让别的设备连不进来（产品级需求不成立），
// 后者等于默认给同网段所有人开门。两种退化都要靠断言兜住。
//
// 断言的取向：
//   1. 默认必须是回环地址，放开只能通过环境变量显式开启；
//   2. HMR 不得写死主机名，否则局域网设备打开后热更新静默失效；
//   3. 开发启动脚本默认不带 --host，局域网是单独一条显式命令；
//   4. 生产容器里 nginx 必须显式绑 0.0.0.0；
//   5. CORS 白名单是显式枚举，不允许回落成 *。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')

const vite = read('vite.config.js')
const pkg = JSON.parse(read('package.json'))
const nginx = read('nginx.conf')
const readme = read('README.md')

test('开发服务默认只绑回环，放开必须显式传环境变量', () => {
  // 默认值就是安全现状：不配任何变量时别的设备连不进来
  assert.match(vite, /host:\s*process\.env\.VITE_DEV_HOST\s*\|\|\s*'127\.0\.0\.1'/, 'vite server.host 默认值不是 127.0.0.1')
  // 不允许把 0.0.0.0 写成默认值
  assert.ok(!/host:\s*'0\.0\.0\.0'/.test(vite), 'vite server.host 被写死成 0.0.0.0')
  assert.ok(!/host:\s*true/.test(vite), 'vite server.host 开了 true（等于 0.0.0.0）')
})

test('HMR 不写死主机名，避免局域网设备热更新静默失效', () => {
  // 写死 localhost 时，别的设备会去连它自己的 localhost：页面能开，热更新一直连不上，且不报错
  assert.ok(!/hmr\s*:\s*\{[^}]*host\s*:/.test(vite), 'HMR 写死了 host')
  assert.ok(!/hmr\s*:\s*\{[^}]*localhost/.test(vite), 'HMR 配置里出现 localhost')
  // 端口只在外部反代换了端口时才需要覆盖
  assert.match(vite, /VITE_DEV_HMR_PORT/, '缺少 VITE_DEV_HMR_PORT 覆盖入口')
})

test('开发脚本默认不带 --host，局域网是独立的一条显式命令', () => {
  assert.ok(!/--host/.test(pkg.scripts.dev || ''), 'dev 脚本仍带 --host（等于默认对局域网开放）')
  assert.match(pkg.scripts['dev:lan'] || '', /--host 0\.0\.0\.0/, '缺少 dev:lan 显式放开脚本')
  assert.ok(!/--host/.test(pkg.scripts.preview || ''), 'preview 脚本默认对局域网开放')
})

test('生产容器里 nginx 显式绑 0.0.0.0', () => {
  // 只写 listen 80 时 nginx 默认也是全网卡，但跨机器排障时「默认」看不见，必须写出来
  assert.match(nginx, /listen\s+0\.0\.0\.0:80;/, 'nginx 未显式绑定 0.0.0.0:80')
})

test('来源白名单是显式枚举，不允许通配', () => {
  // 网关侧通配 + allowCredentials 等于任意站点可借凭证读响应
  const corsDoc = readme.includes('CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS')
  assert.ok(corsDoc, 'README 未说明局域网部署要设置 CORS 来源变量')
  assert.ok(/不允许|禁止|不要/.test(readme), 'README 未写明来源不得回落成通配')
  assert.ok(!/allowedOriginPatterns\(\s*"\*"\s*\)/.test(vite), '前端出现了通配来源写法')
})

test('README 写明放开监听的风控边界', () => {
  assert.ok(readme.includes('127.0.0.1'), 'README 未说明默认只有本机可访问')
  assert.ok(/同一网段/.test(readme), 'README 未提示放开后同一网段任意设备可访问')
})
