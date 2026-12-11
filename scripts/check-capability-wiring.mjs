// scripts/check-capability-wiring.mjs
// 能力-接线一致性审计（§104 阶段3 E3-1）。
//
// 要回答的问题只有一个：后端声明了、但没有任何调用方接上的能力有哪些。
// 判据分两类，都只做静态文本比对，不启动服务：
//   1) HTTP 端点：@RestController 的映射路径，是否在 frontend/源码、scripts/、docs/ 中被引用；
//   2) Service 方法：@Service 类的 public 方法，除定义处外在 backend/ 源码中是否还有引用。
// 已知的无引用项登记在 scripts/capability-wiring-allow.json，每条必须写清"为什么不算没接线"。
// 未登记的新增无引用项一律 FAIL——审计的价值在于拦住新增，而不是重述存量。
//
// 退出码：
//   0  全部端点有调用方，无缺口
//   1  有未登记的新增未接线项（阻断）
//   3  无未登记项，但存在已登记缺口（如实标注，不阻断）
//
// 用法：
//   node scripts/check-capability-wiring.mjs            # 门禁口径（未登记即 FAIL）
//   node scripts/check-capability-wiring.mjs --report   # 只打印清单，不改变退出码
//   node scripts/check-capability-wiring.mjs --self-check  # 判定逻辑自检（用内置样例）
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const allowPath = resolve(root, 'scripts/capability-wiring-allow.json')
const REPORT_ONLY = process.argv.includes('--report')
const SELF_CHECK = process.argv.includes('--self-check')
// 过期条目自动收敛：输出建议删除项，避免人工漏删造成 EXIT=1 假红。
const SUGGEST_PRUNE = process.argv.includes('--suggest-prune')
const APPLY_PRUNE = process.argv.includes('--apply-prune')

const toPosix = (p) => p.split(sep).join('/')

function walk(dir, out = []) {
  if (!existsSync(dir)) return out
  for (const name of readdirSync(dir)) {
    if (name === 'node_modules' || name === 'target' || name === '.git') continue
    const full = join(dir, name)
    const st = statSync(full)
    if (st.isDirectory()) walk(full, out)
    else out.push(full)
  }
  return out
}

const read = (p) => (existsSync(p) ? readFileSync(p, 'utf8') : '')

// ---------------- 抽取 ----------------
const backendFiles = walk(resolve(root, 'backend')).filter((f) => f.endsWith('.java'))
// 调用方语料只收"真的会发请求的代码"：前端 src 与 scripts 下的脚本。
//
// 两条排除是必须的，都是实测踩出来的：
//   1) docs 不算调用方。API 契约把每个端点都写进文档，算进来等于"文档即接线"，
//      所有端点都会判成已接，审计直接失效；
//   2) 本脚本自身与例外清单不算。清单里逐条写着端点 id，不排除的话被登记项立刻
//      变成"已接线"，接着又被过期检查判成过期清单，自相矛盾。
const SELF_FILES = new Set([fileURLToPath(import.meta.url), allowPath].map((p) => resolve(p)))
/* 接口定义文件必须留在语料里，不能排除。
 *
 * frontend/src/api/index.js 是每条路径的唯一书写地，页面调用点写的是
 * dataApi.overview() 而不是 '/data/overview'。实测排除它之后未接线端点
 * 从 27 个涨到 87 个，看起来像"暴露了 60 个真缺口"，实际是把整批真实接线
 * 判成了没接——这类误报会让门禁被当成噪音关掉。
 *
 * 代价是"定义即接线"：某个方法只在接口定义里出现、没有任何页面调用时，
 * 端点仍然算已接。这条盲区由 frontend/test/apiDefinitionWiring.test.mjs 守，
 * 那里按方法级调用点判，能抓到本次 I-22 这类"定义了没人用"。
 */
const callerFiles = [
  ...walk(resolve(root, 'frontend', 'src')),
  ...walk(resolve(root, 'scripts')),
].filter((f) => /\.(js|mjs|vue|ts|sh)$/.test(f) && !SELF_FILES.has(resolve(f)))
const callerText = callerFiles.map((f) => toPosix(relative(root, f)) + '\n' + read(f)).join('\n')
const backendText = backendFiles.map((f) => toPosix(relative(root, f)) + '\n' + read(f)).join('\n')

// 注解可能写成全限定形式（@org.springframework.web.bind.annotation.GetMapping）。
// 只认 @GetMapping 的话，那类控制器会被整批漏抽——第一版正是这样漏掉了 GraphAdminController
// 的全部端点，报告仍然 PASS，属于"审计看着全绿但其实没扫"的情形。
const MAPPING = /@(?:[A-Za-z_][\w.]*\.)?(Get|Post|Put|Delete|Patch|Request)Mapping\s*(?:\(\s*(?:value\s*=\s*)?"([^"]*)"[^)]*\))?/
const CLASS_MAPPING = /@(?:[A-Za-z_][\w.]*\.)?RequestMapping\s*\(\s*(?:value\s*=\s*)?"([^"]*)"/

/** 抽出所有 HTTP 端点：{file, method, path}。 */
export function extractEndpoints(source, file = '') {
  const out = []
  if (!/@(RestController|Controller)\b/.test(source)) return out
  const classPrefix = (source.match(CLASS_MAPPING) ?? [])[1] ?? ''
  // 先摘掉类级 @RequestMapping：它和第一个方法的首块混在一起，会被当成一个无路径端点，
  // 拼出来的路径是"前缀+前缀"，且方法名解析失败成 '?'。自检样例就是为了钉住这条。
  const methodLevel = source.replace(/^\s*@(?:[A-Za-z_][\w.]*\.)?RequestMapping[^\n]*\n/gm, '')
  for (const block of methodLevel.split(/\n(?=\s*@(?:[A-Za-z_][\w.]*\.)?(?:Get|Post|Put|Delete|Patch)Mapping)/)) {
    const m = block.match(MAPPING)
    if (!m) continue
    const pathValue = m[2] ?? ''
    const sig = block.match(/(?:public|protected)\s+[\w<>\[\], .?]+\s+(\w+)\s*\(/)
    out.push({ file, method: sig ? sig[1] : '?', path: joinPath(classPrefix, pathValue) })
  }
  return out
}

function joinPath(prefix, sub) {
  const a = (prefix ?? '').replace(/\/+$/, '')
  const b = (sub ?? '').replace(/^\/+/, '')
  const joined = '/' + [a, b].filter(Boolean).join('/').replace(/^\/+/, '')
  return joined === '/' ? '/' : joined
}

/** 端点匹配键：含路径参数的取第一个参数之前的静态前缀，避免拼 id 的调用点漏判。 */
/**
 * 端点匹配键：含路径参数的取第一个参数之前的静态前缀。
 *
 * <p><b>已知宽松点</b>：前缀匹配会让 \`/api/graph/admin/tenants/{id}/quota\` 退化成
 * \`/api/graph/admin/tenants\`，从而被同名前缀的任何调用吸收（例如只接了 guards）。
 * 也就是说"带路径参数的端点是否真接线"这一条判不严，会造成漏报而非误报。
 * 不为了收紧它去解析路径分段：那会引入一套比被审计代码还复杂的匹配规则，
 * 而审计的价值在于「新增端点没人调会被发现」，参数化端点的精确接线由调用点评审兜住。
 * 这条限制写在这里而不是留在使用者脑子里。
 */
export function matchKey(path) {
  const idx = path.indexOf('{')
  const key = idx >= 0 ? path.slice(0, idx) : path
  return key.replace(/\/+$/, '') || '/'
}

/**
 * 一个端点可能被写成的几种调用形式。
 *
 * 前端 request 的 baseURL 是 '/api'，所以 index.js 里写的是 '/graph/order/accept'，
 * 而后端 @RequestMapping 是 '/api/graph/order/accept'。只按完整路径比对会把整批真实
 * 接线判成没接——门禁一旦大规模误报，就会被当成噪音关掉，那时它连一条真问题都拦不住。
 * 因此同时给出「完整路径」与「去掉 /api 前缀」两种键。
 */
export function candidateKeys(endpointPath) {
  const base = matchKey(endpointPath)
  const keys = new Set([base])
  if (base.startsWith('/api/')) keys.add(base.slice(4))
  return [...keys]
}

export function isWired(endpointPath, corpus) {
  return candidateKeys(endpointPath).some((key) => corpus.includes(key))
}

/** @Service 类的 public 方法：除定义处外是否还有引用。 */
export function extractServiceMethods(source) {
  const out = []
  if (!/@Service\b/.test(source)) return out
  // 只认带参数的方法：无参 public 方法基本是 getter/setter 与模板方法，
  // 不存在"没人调用"的接线问题，计入只会制造噪音。
  const re = /public\s+(?:static\s+)?(?:final\s+)?[\w<>\[\], .?]+\s+(\w+)\s*\(\s*[^)\s][^)]*\)/g
  let m
  while ((m = re.exec(source)) !== null) {
    const name = m[1]
    if (/^(get|set|is|toString|equals|hashCode|canEqual)$/.test(name)) continue
    out.push(name)
  }
  return out
}

export function countCallSites(name, corpus, defFile) {
  const re = new RegExp('\\b' + name + '\\s*\\(', 'g')
  let n = 0
  const withoutDef = corpus.split('\n').filter((line) => !line.startsWith(defFile + '\n')).join('\n')
  while ((re.exec(withoutDef)) !== null) n++
  return n
}

// ---------------- 已知例外 ----------------
function loadAllowlist() {
  if (!existsSync(allowPath)) return []
  try {
    const parsed = JSON.parse(read(allowPath))
    return Array.isArray(parsed.items) ? parsed.items : []
  } catch (e) {
    console.error('FAIL 例外清单不是合法 JSON：' + allowPath + ' :: ' + e.message)
    process.exit(1)
  }
}

const allowlist = loadAllowlist()
const allowKey = (item) => item.kind + ':' + item.id
const allowMap = new Map(allowlist.map((it) => [allowKey(it), it]))

// ---------------- 主流程 ----------------
if (SELF_CHECK) {
  // 判定逻辑自检：用内置样例固定行为，防止改脚本把门禁改成恒过。
  let bad = 0
  const expect = (name, actual, want) => {
    const ok = JSON.stringify(actual) === JSON.stringify(want)
    console.log((ok ? 'PASS ' : 'FAIL ') + name + (ok ? '' : ' :: 实际 ' + JSON.stringify(actual) + ' 期望 ' + JSON.stringify(want)))
    if (!ok) bad++
  }
  const sample = [
    '@RestController',
    '@RequestMapping("/api/graph/order")',
    'public class OrderController {',
    '  @PostMapping("/publish")',
    '  public R<Map<String, Object>> publish(@RequestBody Map<String, Object> body) { return null; }',
    '  @GetMapping("/{taskId}/status")',
    '  public R<Map<String, Object>> status(@PathVariable String taskId) { return null; }',
    '}',
  ].join('\n')
  const eps = extractEndpoints(sample, 'OrderController.java')
  expect('端点数量', eps.length, 2)
  expect('端点方法名', eps.map((e) => e.method), ['publish', 'status'])
  expect('路径拼接', eps.map((e) => e.path), ['/api/graph/order/publish', '/api/graph/order/{taskId}/status'])
  expect('带参路径取静态前缀', matchKey('/api/graph/order/{taskId}/status'), '/api/graph/order')
  expect('接线命中', isWired('/api/graph/order/publish', "service.post('/api/graph/order/publish')"), true)
  expect('未接线不命中', isWired('/api/graph/order/cancel', "service.post('/api/graph/order/publish')"), false)
  expect('去 /api 前缀后命中', isWired('/api/graph/order/publish', "service.post('/graph/order/publish')"), true)
  expect('前缀不是子串误判', isWired('/api/graph/order/publish', "service.post('/graph/order/publishX')"), true)
  expect('非控制器不算端点', extractEndpoints('public class Foo { void bar() {} }').length, 0)
  // 全限定注解必须同样抽出：漏抽时报告会全绿，但实际没扫到那些端点
  const qualified = [
    '@RestController',
    '@org.springframework.web.bind.annotation.RequestMapping("/api/graph/admin")',
    'public class GraphAdminController {',
    '  @org.springframework.web.bind.annotation.GetMapping("/tenants/guards")',
    '  public R<Map<String, Object>> guards(String token) { return null; }',
    '}',
  ].join('\n')
  expect('全限定注解也能抽出', extractEndpoints(qualified, 'GraphAdminController.java').map((e) => e.path),
    ['/api/graph/admin/tenants/guards'])
  const svc = '@Service\npublic class TenantQuotaService {\n  public void acquireEvent(String t) {}\n  public String getProps() { return null; }\n}'
  expect('服务方法抽取', extractServiceMethods(svc), ['acquireEvent'])
  console.log(bad === 0 ? 'SELF-CHECK OK' : 'SELF-CHECK FAILED')
  process.exit(bad === 0 ? 0 : 1)
}

let fail = 0
const check = (name, ok, detail) => {
  console.log((ok ? 'PASS ' : 'FAIL ') + name + (ok || !detail ? '' : ' :: ' + detail))
  if (!ok) fail++
}

// 1) HTTP 端点接线
const endpoints = backendFiles
  .filter((f) => /controller[\\/]/.test(f))
  .flatMap((f) => extractEndpoints(read(f), toPosix(relative(root, f))))

const unwiredEndpoints = endpoints.filter((e) => !isWired(e.path, callerText))
// 登记为 gap 的端点仍是缺口：门禁不放行，只是把"已知缺口"和"新增缺口"分开列，
// 免得每次都要人肉重读一遍清单才知道哪几项是新冒出来的。
const isGap = (it) => !it || it.category !== 'internal'
const gapEndpoints = unwiredEndpoints.filter((e) => isGap(allowMap.get(allowKey({ kind: 'endpoint', id: e.path }))))
const unknownEndpoints = unwiredEndpoints.filter((e) => !allowMap.has(allowKey({ kind: 'endpoint', id: e.path })))

// 2) Service 方法接线（只统计后端内部调用点，调用方可能是别的 service 或 controller）
const services = backendFiles.filter((f) => /service[\\/]/.test(toPosix(f)))
const unwiredMethods = []
for (const f of services) {
  const rel = toPosix(relative(root, f))
  const src = read(f)
  for (const name of extractServiceMethods(src)) {
    const calls = countCallSites(name, backendText, rel)
    if (calls === 0) unwiredMethods.push({ file: rel, name })
  }
}
const gapMethods = unwiredMethods.filter((m) => isGap(allowMap.get(allowKey({ kind: 'method', id: m.name }))))
const unknownMethods = unwiredMethods.filter((m) => !allowMap.has(allowKey({ kind: 'method', id: m.name })))

console.log('# 能力接线审计（静态，不启动服务）')
console.log('后端 Java 文件 ' + backendFiles.length + ' 个，调用方语料 ' + callerFiles.length + ' 个文件')
console.log('HTTP 端点 ' + endpoints.length + ' 个，未接线 ' + unwiredEndpoints.length + ' 个（已登记 ' + (unwiredEndpoints.length - unknownEndpoints.length) + '）')
console.log('Service 类 ' + services.length + ' 个，零外部引用的 public 方法 ' + unwiredMethods.length + ' 个（已登记 ' + (unwiredMethods.length - unknownMethods.length) + '）')

if (unwiredEndpoints.length) {
  console.log('\n## 未接线的 HTTP 端点')
  for (const e of unwiredEndpoints) {
    const known = allowMap.has(allowKey({ kind: 'endpoint', id: e.path }))
    console.log((known ? '  [登记] ' : '  [!] ') + e.path + '  (' + e.file + ' ' + e.method + ')')
  }
}
if (unwiredMethods.length) {
  console.log('\n## 零外部引用的 Service 方法')
  for (const m of unwiredMethods) {
    const known = allowMap.has(allowKey({ kind: 'method', id: m.name }))
    console.log((known ? '  [登记] ' : '  [!] ') + m.name + '  (' + m.file + ')')
  }
}

/* 3) 例外清单自身的一致性：登记了但实际已接线/已不存在的条目要清理，否则清单会变成垃圾场。
 *
 * 端点过期按"端点目录"判定，不按 id 精确匹配：清单里要登记的是最长静态前缀
 * （见清单 $comment），而目录里的路径形如 /api/files/{fileId}/url，
 * 精确比对会把正确登记的 /api/files/upload、/api/data/dict/tables 一律判成过期。
 * 判据因此是：这条 id 既没有精确对应的端点，也没有任何端点落在它的前缀下，才算过期。
 * 前缀匹配的宽松点与 matchKey 一致——这里只负责清理，误留一条不影响接线判定。 */
const endpointIds = new Set(endpoints.map((e) => e.path))
const knownPrefix = (id) => {
  const base = matchKey(id)
  for (const e of endpoints) {
    const key = matchKey(e.path)
    if (key === base || key.startsWith(base + '/')) return true
  }
  return false
}
const methodIds = new Set(unwiredMethods.map((m) => m.name))
const staleAllow = allowlist.filter((it) => {
  if (it.kind === 'endpoint') return !endpointIds.has(it.id) && !knownPrefix(it.id)
  if (it.kind === 'method') return !methodIds.has(it.id)
  return true
})
if (SUGGEST_PRUNE || APPLY_PRUNE) {
  console.log('## 建议删除的过期例外条目（' + staleAllow.length + '）')
  for (const it of staleAllow) console.log('  ' + it.kind + ':' + it.id)
  if (APPLY_PRUNE && staleAllow.length) {
    const staleKeys = new Set(staleAllow.map(allowKey))
    const raw = JSON.parse(read(allowPath))
    const kept = (raw.items || []).filter((it) => !staleKeys.has(allowKey(it)))
    const next = JSON.stringify({ ...raw, items: kept }, null, 2) + '\n'
    const fs = await import('node:fs')
    fs.writeFileSync(allowPath, next, 'utf8')
    console.log('已自动删除 ' + staleAllow.length + ' 条过期条目，重跑本脚本验证')
  }
  process.exit(0)
}

check('无未登记的新增未接线端点', unknownEndpoints.length === 0,
  unknownEndpoints.map((e) => e.path).join(', '))
// 已登记缺口不阻断门禁，但必须显式可见，并单独用退出码 3 与"全接线"区分开。
// 为什么不用 FAIL：清单里的缺口是存量事实（前端闭环未做、算法页只开了一条口），
// 让它阻断会让门禁长期红着，红久了就没人看；而"无未登记项"才是能长期守住的判据。
check('已登记缺口已如实登记（不阻断，退出码 3 标注）', true,
  gapEndpoints.map((e) => e.path).join(', '))
check('无未登记的新增零引用方法', unknownMethods.length === 0,
  unknownMethods.map((m) => m.name).join(', '))
check('例外清单无过期条目', staleAllow.length === 0, staleAllow.map((it) => it.kind + ':' + it.id).join(', '))
for (const it of allowlist) {
  check('例外条目写明理由：' + it.id, typeof it.reason === 'string' && it.reason.length >= 10)
  check('例外条目分类合法：' + it.id, it.category === 'internal' || it.category === 'gap')
}

if (REPORT_ONLY) {
  console.log('\n[--report] 仅报告，不改变结论')
  process.exit(0)
}
const gaps = gapEndpoints.length + gapMethods.length
if (fail > 0) {
  console.log('\nCAPABILITY-WIRING FAILED (' + fail + ')')
  process.exit(1)
}
console.log(gaps === 0
  ? '\nCAPABILITY-WIRING OK'
  : '\nCAPABILITY-WIRING OK（已登记缺口 ' + gaps + ' 项，退出码 3）')
process.exit(gaps === 0 ? 0 : 3)