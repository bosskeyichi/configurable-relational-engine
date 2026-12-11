// scripts/check-deploy-config.mjs
//
// 校验部署编排的关键约束，不启动任何容器、不连任何服务——纯静态解析。
//
// 为什么需要它：编排文件的错误分两类。一类启动时就炸（端口冲突、镜像不存在），
// 另一类要等几分钟、甚至等用户从别的设备访问时才暴露——
//   "nginx 反代写成了 127.0.0.1，局域网设备打不开"
//   "compose 里少了某个服务，网关 lb:// 永远解析不到，表现为该模块 502"
//   "CORS/WS 来源被写成 *，本机测没问题，一上线就是安全问题"
// 后一类正是本脚本要拦的。
//
// 判据（每条对应一种真实失效）：
//   D-1  compose 能解析，且服务数量与期望一致（漏服务 = 网关路由悬空）
//   D-2  每个业务服务都定义了 healthcheck 与 depends_on（否则启动顺序靠运气）
//   D-3  网关依赖全部后端服务且条件为 service_healthy（不是 service_started）
//   D-4  前端端口绑定 0.0.0.0（只绑 127.0.0.1 时局域网访问不了）
//   D-5  nginx 反代 /api 与 /ws，且 /ws 透传 Origin 头
//   D-6  CORS 与 WS 来源默认值不放开为任意来源
//   D-7  .env.full.example 与 compose 的必填变量一一对应
//   D-8  一键脚本存在且可执行、失败路径返回非零
//
// 退出码：0 全部通过；1 有判据不成立（阻断）
// 用法：
//   node scripts/check-deploy-config.mjs
//   node scripts/check-deploy-config.mjs --report    # 只列清单，退出码恒 0
//   node scripts/check-deploy-config.mjs --self-check # 判定逻辑自检
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync, statSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const REPORT_ONLY = process.argv.includes('--report')
const SELF_CHECK = process.argv.includes('--self-check')

const COMPOSE = 'deploy/docker-compose.full.yml'
const ENV_EXAMPLE = 'deploy/.env.full.example'
const NGINX = 'frontend/nginx.conf'
const UP_SH = 'scripts/deploy-up.sh'
const HEALTH_SH = 'scripts/deploy-health.sh'

const read = (rel) => (existsSync(resolve(root, rel)) ? readFileSync(resolve(root, rel), 'utf8') : '')

// 剥掉 Java 注释。判据只看代码：CorsConfig 的类注释里就写着"之前写死
// allowedOriginPatterns(\"*\")"，全文正则会命中那句说明，把已修好的代码判成还在用通配。
const stripJavaComments = (src) => src
  .replace(/\/\*[\s\S]*?\*\//g, '')
  .split('\n').map((l) => l.replace(/\/\/.*$/, '')).join('\n')

let fail = 0
// 未验证的判据要计数并进结论行：只报 FAILED(n) 时，读的人不知道还有几条根本没跑，
// 会把"少验了几条"当成"只错了几条"。
let skipped = 0
const check = (name, ok, detail) => {
  console.log((ok ? '  [PASS] ' : '  [FAIL] ') + name + (ok || !detail ? '' : '  → ' + detail))
  if (!ok) fail++
}

// 期望覆盖的服务：中间件 7 个 + 业务 9 个 + 前端 1 个。
// 写死清单而不是从 compose 反推：反推只能证明"文件里有什么"，证明不了"该有的都有"。
const EXPECTED_SERVICES = [
  'postgres', 'redis', 'nacos', 'kafka', 'neo4j', 'minio',
  'auth-service', 'user-service', 'data-service', 'graph-service',
  'realtime-service', 'ai-service', 'notification-service',
  'file-service', 'analytics-service', 'api-gateway', 'web',
]
const BACKEND_SERVICES = EXPECTED_SERVICES.filter((s) =>
  s.endsWith('-service') && s !== 'api-gateway')
const INFRA_SERVICES = ['postgres', 'redis', 'nacos', 'kafka', 'neo4j', 'minio']

// ---------------- 自检：只验证判定逻辑 ----------------
if (SELF_CHECK) {
  console.log('== 判定逻辑自检 ==')
  const cases = [
    ['绑定 0.0.0.0 判为局域网可达', /0\.0\.0\.0:/.test('listen 0.0.0.0:80;'), true],
    ['绑定 127.0.0.1 判为不可达', /0\.0\.0\.0:/.test('listen 127.0.0.1:80;'), false],
    ['通配来源被识别', /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test('allowedOriginPatterns("*")'), true],
    ['空来源不误判为通配', /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test('allowedOriginPatterns("")'), false],
    // 剥注释后，块注释里的通配不应再被正则命中
    ['块注释里的通配被剥离', /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test(
      stripJavaComments('/* 之前写死 allowedOriginPatterns("*") */\n.allowedOriginPatterns(p.getPatterns())')), false],
    ['行注释里的通配被剥离', /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test(
      stripJavaComments('// 旧代码 allowedOriginPatterns("*")\n.allowedOriginPatterns(p.getPatterns())')), false],
    ['真实代码里的通配仍被识别', /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test(
      stripJavaComments('/* 说明 */\n.allowedOriginPatterns("*")')), true],
    ['service_healthy 被识别', /condition:\s*service_healthy/.test('condition: service_healthy'), true],
    ['service_started 不被当成 healthy', /condition:\s*service_healthy/.test('condition: service_started'), false],
    // 404 分支的判定必须能区分 ck 第二参数
    ['404 分支判 0 被识别为失败处理', /404\)\s+ck\s+"[^"]*"\s+(\d)/.exec('404)        ck "下游 x 可达" 0 "..." ;;')?.[1], '0'],
    ['404 分支判 1 被识别为放过', /404\)\s+ck\s+"[^"]*"\s+(\d)/.exec('404)        ck "下游 x 可达" 1 "..." ;;')?.[1], '1'],
  ]
  for (const [name, actual, expected] of cases) check(name, actual === expected, 'actual=' + actual)
  console.log(fail === 0 ? '\nDEPLOY-CONFIG SELF-CHECK OK' : '\nDEPLOY-CONFIG SELF-CHECK FAILED (' + fail + ')')
  process.exit(fail === 0 ? 0 : 1)
}

console.log('== 部署编排自检 ==')

const compose = read(COMPOSE)
const envExample = read(ENV_EXAMPLE)
const nginx = read(NGINX)

check('D-1a compose 文件存在', compose.length > 0, COMPOSE)

// 用 docker compose config 做真实解析，比正则可靠：它能发现 YAML 结构错误、
// 变量插值失败、锚点引用错等正则看不出来的问题。
// 无 docker 时退回纯文本判定，并如实标注未做解析验证。
let composeParsed = false
let parsedServices = []
// docker 是否可用要单独记：可用但解析失败 = 编排有错（必须 FAIL），
// 不可用才是"没法验证"（降级 + 标注）。两者混为一谈会让语法错误被降级掩盖。
let dockerAvailable = false
try {
  execFileSync('docker', ['compose', 'version'], { stdio: ['ignore', 'pipe', 'pipe'], timeout: 15000 })
  dockerAvailable = true
} catch { dockerAvailable = false }
if (compose.length > 0) {
  try {
    const out = execFileSync('docker', ['compose', '-f', COMPOSE, '--env-file', ENV_EXAMPLE, 'config', '--services'], {
      cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], timeout: 60000,
    })
    parsedServices = out.split('\n').map((s) => s.trim()).filter(Boolean)
    composeParsed = true
  } catch (e) {
    // 环境变量仍是占位值时 compose 会拒绝解析，这是预期行为；
    // 此时用 .env.full.example 里的占位值临时注入再试一次。
    try {
      const probe = read(ENV_EXAMPLE)
        .split('\n')
        .filter((l) => /^[A-Z_]+=/.test(l))
        .map((l) => l.replace(/=.*/, '=probe-value-0123456789abcdef'))
        .join('\n')
      const out = execFileSync('docker', ['compose', '-f', COMPOSE, 'config', '--services'], {
        cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], timeout: 60000,
        env: { ...process.env, ...Object.fromEntries(probe.split('\n').filter(Boolean).map((l) => {
          const i = l.indexOf('=')
          return [l.slice(0, i), l.slice(i + 1)]
        })) },
      })
      parsedServices = out.split('\n').map((s) => s.trim()).filter(Boolean)
      composeParsed = true
    } catch {
      composeParsed = false
    }
  }
}
if (composeParsed) {
  const missing = EXPECTED_SERVICES.filter((s) => !parsedServices.includes(s))
  check('D-1b compose 解析成功且服务齐全（' + parsedServices.length + ' 个）',
    missing.length === 0, '缺少：' + missing.join(', '))
} else if (dockerAvailable) {
  // docker 在但 compose config 失败：这是编排本身的错（YAML 结构、锚点引用、
  // 变量插值、depends_on 指向不存在的服务），必须 FAIL。
  // 第一版在这里降级成文本判定，结果"删掉一个服务"仍能靠文本扫描蒙混过关。
  check('D-1b compose 可解析', false, 'docker compose config 执行失败，编排有结构错误（详见上方 compose 输出）')
} else {
  // 没有 docker 时不假装验证过：用文本扫描兜底，并明确标注未做解析验证
  const missing = EXPECTED_SERVICES.filter((s) => !new RegExp('^\\s{2}' + s + ':', 'm').test(compose))
  check('D-1b compose 服务齐全（无 docker，仅文本判定，未做解析验证）',
    missing.length === 0, '缺少：' + missing.join(', '))
  console.log('  [NOTE] 本机无可用 docker compose，D-1b 降级为文本判定')
}

// D-2/D-3 依赖 compose 的结构块切分。compose 解析失败时切出来的块不可信，
// 此时这些判据必须报"无法验证"而不是 PASS——否则一条 FAIL 会带着五条假 PASS 一起出现，
// 读的人会以为只有一处问题。
const structureUsable = composeParsed || !dockerAvailable
const skipStructure = (name) => {
  console.log('  [SKIP] ' + name + '  compose 解析失败，结构块不可信，本判据未验证')
  skipped++
}

// D-2：每个业务服务要有 healthcheck 与 depends_on
if (!structureUsable) {
  skipStructure('D-2 业务服务均有 healthcheck 与 depends_on')
  skipStructure('D-3a 网关依赖全部后端服务')
  skipStructure('D-3b 网关依赖条件是 service_healthy')
  skipStructure('D-4 前端默认绑定 0.0.0.0')
} else {
  const blocks = splitServices(compose)
  const bad = []
  for (const svc of [...BACKEND_SERVICES, 'api-gateway', 'web']) {
    const b = blocks.get(svc)
    if (!b) { bad.push(svc + '(缺定义)'); continue }
    if (!/healthcheck:/.test(b)) bad.push(svc + '(无 healthcheck)')
    if (svc !== 'web' && !/depends_on:/.test(b)) bad.push(svc + '(无 depends_on)')
  }
  check('D-2 业务服务均有 healthcheck 与 depends_on', bad.length === 0, bad.join(', '))

  // D-3：网关等全部后端，且条件是 service_healthy
  const gw = splitServices(compose).get('api-gateway') || ''
  const missingDep = BACKEND_SERVICES.filter((s) => !new RegExp('^\\s+' + s + ':', 'm').test(gw))
  const startedOnly = (gw.match(/condition:\s*service_started/g) || []).length
  check('D-3a 网关依赖全部后端服务', missingDep.length === 0, '未依赖：' + missingDep.join(', '))
  check('D-3b 网关依赖条件是 service_healthy（不是 started）', startedOnly === 0,
    startedOnly + ' 处用了 service_started')

  // D-4：前端端口绑定 0.0.0.0
  const web = splitServices(compose).get('web') || ''
  // WEB_BIND 默认值必须是 0.0.0.0:80；写成 127.0.0.1 时局域网访问不了
  const bindsLan = /WEB_BIND:-0\.0\.0\.0:/.test(web)
  check('D-4 前端默认绑定 0.0.0.0（局域网可达）', bindsLan,
    'WEB_BIND 默认值不是 0.0.0.0，其它设备访问不到')
}

// D-5：nginx 反代与 Origin 透传
{
  check('D-5a nginx 显式监听 0.0.0.0', /listen\s+0\.0\.0\.0:80/.test(nginx), '未显式绑定 0.0.0.0')
  check('D-5b nginx 反代 /api 到网关', /location\s+\/api\/\s*\{[^}]*proxy_pass\s+http:\/\/campus_gateway/s.test(nginx), '未找到 /api 反代')
  check('D-5c nginx 反代 /ws 到通知服务', /location\s+\/ws\/\s*\{[^}]*proxy_pass\s+http:\/\/campus_notify/s.test(nginx), '未找到 /ws 反代')
  check('D-5d nginx 在 /ws 透传 Origin（WS 来源校验依赖它）',
    /location\s+\/ws\/\s*\{[^}]*proxy_set_header\s+Origin\s+\$http_origin/s.test(nginx),
    '未透传 Origin，WS 握手会因来源为空被拒')
}

// D-6：来源默认值不放开为任意来源
{
  const corsSrc = stripJavaComments(read('backend/api-gateway/src/main/java/com/campus/gateway/config/CorsConfig.java'))
  const corsWildcard = /CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS:\s*\$\{CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS:-\*\}/.test(compose)
    || /allowedOriginPatterns\s*\(\s*"\*"\s*\)/.test(corsSrc)
  check('D-6a 网关 CORS 默认值不是通配 *', !corsWildcard, '默认放开了任意来源')

  const wsRequired = /NOTIFY_WS_ALLOWED_ORIGINS:\s*\$\{NOTIFY_WS_ALLOWED_ORIGINS:\?/.test(compose)
  check('D-6b WS 来源是必填项（缺了直接拒绝启动，不是静默全拒）', wsRequired,
    'NOTIFY_WS_ALLOWED_ORIGINS 未用 :? 声明为必填')

  const envHasWs = /^NOTIFY_WS_ALLOWED_ORIGINS=/m.test(envExample)
  check('D-6c .env.full.example 里有 WS 来源条目', envHasWs, '示例文件缺 NOTIFY_WS_ALLOWED_ORIGINS')
}

// D-7：compose 里带 :? 的必填变量，示例文件里都要有
{
  const required = [...new Set((compose.match(/\$\{([A-Z_]+):\?/g) || [])
    .map((m) => m.replace(/^\$\{/, '').replace(/:\?$/, '')))]
  const missing = required.filter((k) => !new RegExp('^' + k + '=', 'm').test(envExample))
  check('D-7 compose 必填变量与 .env 示例一一对应（' + required.length + ' 个）',
    missing.length === 0, '示例文件缺少：' + missing.join(', '))
}

// D-8：一键脚本存在、可执行、失败路径非零
{
  for (const [name, rel] of [['D-8a 一键启动脚本', UP_SH], ['D-8b 一键健康检查脚本', HEALTH_SH]]) {
    const abs = resolve(root, rel)
    if (!existsSync(abs)) { check(name + '存在', false, rel); continue }
    // eslint-disable-next-line no-unused-expressions
    const body = readFileSync(abs, 'utf8')
    // 可执行位在 Windows 上不可靠（git 会按 core.filemode 处理），改为检查 shebang + 是否被调用
    const hasShebang = body.startsWith('#!/usr/bin/env bash')
    const exitsNonZero = /exit\s+1/.test(body)
    check(name + '有 shebang 且失败路径返回非零', hasShebang && exitsNonZero,
      (!hasShebang ? '缺 shebang；' : '') + (!exitsNonZero ? '无 exit 1 失败路径' : ''))
  }

  // D-9：健康检查必须先做身份校验。
  // 80 是公共端口，Windows 上 IIS/系统进程常占着并返回 200；
  // 只看"首页 200"会把别人的默认页判成我们的前端，得出"部署成功"的假结论。
  // 实测踩过：本机 80 是 IIS，第一版健康检查报了 PASS。
  {
    const healthBody = read(HEALTH_SH)
    check('D-9a 健康检查有身份校验（/healthz 或 Vue 挂载点）',
      /\/healthz/.test(healthBody) && /id="app"/.test(healthBody),
      '缺少身份校验，会把别的服务当成自己的前端')
    // 判据必须落到结构上：IDENTIFIED 为 0 且未加 --allow-unidentified 时，
    // 必须真的进入一个以 exit 1 结束的分支。
    // 第一版只查两个标识符出现过——把 if 条件改成 false 仍然 PASS，等于没判。
    const abortBlock = /if\s+\[\s*"\$IDENTIFIED"\s+-eq\s+0\s*\]\s*&&\s*\[\s*"\$ALLOW_UNIDENTIFIED"\s+-eq\s+0\s*\];\s*then([\s\S]{0,600}?)exit\s+1/s.exec(healthBody)
    check('D-9b 身份校验失败时中止并退出 1（结构完整）',
      abortBlock !== null,
      '未找到"IDENTIFIED=0 且未加 --allow-unidentified → exit 1"的分支')
    // 下游 404 必须判失败：那是"网关路由不到该服务"的典型表现。
    // 判据必须精确到"404 分支的 ck 第二参数是 0"。
    // 第一版写成 /404\)\s+ck/ ——只要出现 "404) ck" 就算通过，
    // 于是把 0 改成 1（放过 404）仍然 PASS。这种判据等于没判。
    // 必须遍历全部 404 分支：脚本里有两个（WS 鉴权、下游路由），
    // exec 只取第一个匹配，第一版就是这样让"下游 404 改成放过"仍然 PASS 的。
    const branches404 = [...healthBody.matchAll(/^\s*404\)\s+ck\s+"[^"]*"\s+(\d)/gm)].map((m) => m[1])
    const bad404 = branches404.filter((v) => v !== '0')
    check('D-9c 全部 404 分支判为失败（共 ' + branches404.length + ' 处，ck 第二参数均为 0）',
      branches404.length >= 2 && bad404.length === 0,
      branches404.length < 2 ? '只找到 ' + branches404.length + ' 处 404 分支（期望 ≥2）'
        : bad404.length + ' 处判成了 ' + bad404.join(',') + '（应为 0）')
  }
}

// D-10：一键启动脚本的必填项检查要与 compose 的 :? 变量对齐
{
  const upBody = read(UP_SH)
  const required = [...new Set((compose.match(/\$\{([A-Z_]+):\?/g) || [])
    .map((m) => m.replace(/^\$\{/, '').replace(/:\?$/, '')))]
  const missing = required.filter((k) => !new RegExp('\\b' + k + '\\b').test(upBody))
  check('D-10 一键启动脚本检查了全部必填变量（' + required.length + ' 个）',
    missing.length === 0, '脚本未检查：' + missing.join(', '))
}

if (REPORT_ONLY) {
  console.log('\n[--report] 仅报告，不改变结论')
  process.exit(0)
}
if (fail === 0) {
  console.log('\nDEPLOY-CONFIG OK' + (skipped > 0 ? '（未验证 ' + skipped + ' 条）' : ''))
} else {
  console.log('\nDEPLOY-CONFIG FAILED (' + fail + ')' + (skipped > 0 ? '，另有 ' + skipped + ' 条未验证' : ''))
}
process.exit(fail === 0 ? 0 : 1)

// 按二级缩进切出每个服务的配置块。YAML 的缩进是结构，用它切比正则全文扫更稳。
function splitServices(text) {
  const map = new Map()
  const lines = text.split('\n')
  let cur = null
  let buf = []
  const flush = () => { if (cur) map.set(cur, buf.join('\n')) }
  for (const line of lines) {
    const m = /^ {2}([a-zA-Z0-9_-]+):\s*$/.exec(line)
    if (m) { flush(); cur = m[1]; buf = [line]; continue }
    if (/^ {2}[a-zA-Z0-9_-]+:/.test(line) === false && /^[a-zA-Z]/.test(line)) {
      // 顶层键（services:/volumes: 等）结束当前服务块
      flush(); cur = null; buf = []; continue
    }
    if (cur) buf.push(line)
  }
  flush()
  return map
}
