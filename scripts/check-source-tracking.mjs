// scripts/check-source-tracking.mjs
//
// 守的是「源文件必须进版本管理」这条底线。
//
// 背景：第十六轮之前，backend 下有 170 个源文件参与构建与 686 项单测，
// 却从没进过 Git——工作区一丢就没了。这次把它们全部纳管，但纳管本身不会
// 防止复发：下一个人新建文件忘了 add，git status 里多几行 ??，没人会注意。
// 所以把判据固化成脚本，失败即非零退出。
//
// 判据（每条对应一个真实失效模式）：
//   C-1 源码不能被 .gitignore 吞掉
//       .gitignore 写宽（比如 data/ 而非 data/out/）会把源码一起忽略，
//       这种错误 git status 看不出来，只有 check-ignore 能暴露。
//   C-2 构建必需文件必须被跟踪
//       各模块 pom.xml、AutoConfiguration.imports、schema-*.sql 缺一个就构建失败，
//       但本地构建过的人不会发现——target/ 里还有旧的 class。
//   C-3 已跟踪的 Java 不得残留调试输出
//       System.out/err.print 与 printStackTrace 在服务里是噪声，
//       一旦进了版本管理就会被后来者照抄。
//   C-4 已跟踪文件不得出现明文密钥默认值
//       密码只从环境变量读（AGENTS.md 第 4 条）。存量违规登记在 KNOWN_SECRETS，
//       未登记的新增一律 FAIL——审计的价值是拦住新增。
//   C-5 部署脚本不得写死项目根绝对路径
//       写死路径的脚本换机器就失败，且失败点往往在错误目录里启动了服务。
//
// 退出码：0 通过；1 有判据不成立（阻断）
// 用法：
//   node scripts/check-source-tracking.mjs              # 门禁口径
//   node scripts/check-source-tracking.mjs --report     # 只列清单，退出码恒 0
//   node scripts/check-source-tracking.mjs --self-check # 判定逻辑自检（不依赖仓库状态）
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const REPORT_ONLY = process.argv.includes('--report')
const SELF_CHECK = process.argv.includes('--self-check')

const git = (args) =>
  execFileSync('git', args, { cwd: root, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 })

// 构建产物目录里的文件不算「源码被忽略」：target/ 下的 xml 与 sql 是编译/打包副产物。
const BUILD_DIR = /(^|\/)(target|node_modules|dist|build|\.git)\//

// C-1 只判"手写源码"：json/xml/sql/csv 在 data/out 与 surefire 报告里大量存在，
// 它们本来就是产物，算进源码会让判据天天误报。构建必需的非源码文件由 C-2 单独守。
const SOURCE_EXT = /\.(java|scala|kt|vue|mjs|js|ts|sh|ps1|py|cypher|bat)$/

// C-2 的固定清单。写死而不是扫描，是因为「扫描到的 pom 都在跟踪中」是同义反复，
// 挡不住有人新建模块只提交 java 不提交 pom。新增模块时同步往这里加一行。
const REQUIRED_TRACKED = [
  'backend/pom.xml',
  'backend/pom-backend.xml',
  'backend/campus-common/pom.xml',
  'backend/campus-common-web/pom.xml',
  'backend/api-gateway/pom.xml',
  'backend/auth-service/pom.xml',
  'backend/user-service/pom.xml',
  'backend/data-service/pom.xml',
  'backend/file-service/pom.xml',
  'backend/analytics-service/pom.xml',
  'backend/notification-service/pom.xml',
  'backend/realtime-core/pom.xml',
  'backend/realtime-service/pom.xml',
  'backend/ai-service/pom.xml',
  'backend/flink-jobs/pom.xml',
  'backend/graph-service/pom.xml',
  'backend/campus-common/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports',
  'backend/campus-common-web/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports',
  'backend/file-service/src/main/resources/schema-file.sql',
  'backend/analytics-service/src/main/resources/schema-analytics.sql',
  'backend/data-service/src/main/resources/db/h2-schema-data.sql',
  'backend/data-service/src/main/resources/db/h2-data-data.sql',
]

// C-4 的存量登记。每条都必须能说清「为什么留着」；说不清就该改代码，不该加到这里。
// 只登记 src/main 下的生产代码：测试目录里的固定串是测试夹具，不是运行时会用到的密钥，
// 把测试也算进来会让判据长期红着，红久了就没人看。
// 存量明文密钥登记表。
//
// 原登记的两条（JwtProperties / JwtConfigProperties 的默认密钥）已在第十六轮 t27 修复：
// 默认值改空串 + 启动校验，缺失时启动失败。修好后不该再有豁免——豁免表一旦长期留着条目，
// 就会变成"这些文件允许有明文密钥"的既成事实。
//
// 判据本身没变：未登记的文件里出现明文密钥仍然 FAIL。本表现在为空。
const KNOWN_SECRETS = []

/*
 * C-5 占位摘要不得对应任何已知口令。
 *
 * 为什么单列一条：schema 里的 BCrypt 摘要是占位值（真实口令由 DemoAccountSeeder
 * 启动时按环境变量重算覆盖），但历史上那个占位值恰好是 Campus@2026 的有效摘要——
 * 仓库里躺着一个「能登录」的 hash，等于把口令公开。单测只在改代码时跑，门禁每次提交都跑。
 */
const BCRYPT_HASH = /\$2[aby]\$\d{2}\$[./A-Za-z0-9]{53}/g
const HASH_FILES = ['backend/auth-service/src/main/resources/db/h2-schema-auth.sql',
  'backend/auth-service/src/main/resources/db/pg-schema-auth.sql']
/* 已知口令对应的摘要黑名单。bcrypt 无法用 node:crypto 直接算，
 * 因此登记「历史泄漏过的摘要」并固定比对——命中即说明仓库里又躺回了一个可用口令。 */
const KNOWN_BAD_HASHES = [
  '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2'
]


// 明文密钥判据：赋值右侧是带引号的字面量，且不是环境变量占位（${...}）也不是空串。
const SECRET_ASSIGN = /(?:secret|password|passwd|apikey|api_key|accessKey|access_key)\s*[=:]\s*"([^"$]{8,})"/i

/* shell 赋值形态的判据。上面的 SECRET_ASSIGN 只认「双引号字面量」，
 * 而脚本里写的是 export PG_PASSWORD=123456 或 DEMO_PWD='Campus@2026'：
 *   - 不带引号的数字 123456 匹配不上要求双引号的 SECRET_ASSIGN
 *   - 单引号也不在字符类里
 * 所以单独一条，并且排除「右侧是变量引用或占位符」的写法（见下面的自检用例）。 */
const SECRET_ASSIGN_SHELL = /\b(?:PG_PASSWORD|DB_PASSWORD|GRAPH_DB_PASSWORD|PGPASSWORD|JWT_SECRET|DEMO_PWD|ADMIN_PWD|REDIS_PASSWORD|CDC_PASSWORD)\s*=\s*(?!["']?\$)(?:'([^'$]{6,})'|"([^"$]{6,})"|([A-Za-z0-9@!._-]{6,}))/

let fail = 0
const check = (name, ok, detail) => {
  console.log((ok ? '  [PASS] ' : '  [FAIL] ') + name + (ok || !detail ? '' : '  → ' + detail))
  if (!ok) fail++
}

// ---------------- 自检：只验证判定逻辑本身 ----------------
if (SELF_CHECK) {
  console.log('== 判定逻辑自检 ==')
  const cases = [
    ['SECRET_ASSIGN 命中默认密钥', SECRET_ASSIGN.test('private String secret = "abc12345xyz";'), true],
    ['SECRET_ASSIGN 不命中环境变量占位', SECRET_ASSIGN.test('secret: ${JWT_SECRET:}'), false],
    ['SECRET_ASSIGN 不命中空串', SECRET_ASSIGN.test('password = ""'), false],
    // shell 形态：脚本里最常见的三种写法都必须命中，两种安全写法必须放过
    ['SECRET_ASSIGN_SHELL 命中不带引号的数字口令', SECRET_ASSIGN_SHELL.test('export PG_PASSWORD=123456 PG_SCHEMA=public'), true],
    ['SECRET_ASSIGN_SHELL 命中单引号口令', SECRET_ASSIGN_SHELL.test("export DEMO_PWD='Campus@2026'"), true],
    ['SECRET_ASSIGN_SHELL 命中双引号口令', SECRET_ASSIGN_SHELL.test('export JWT_SECRET="qa-t76-secret-2026-12-05-0123456789abcdef"'), true],
    ['SECRET_ASSIGN_SHELL 不命中变量引用', SECRET_ASSIGN_SHELL.test('DEMO_PWD="${DEMO_PWD:-}"'), false],
    ['SECRET_ASSIGN_SHELL 不命中占位符', SECRET_ASSIGN_SHELL.test('PG_PASSWORD=... bash scripts/cdc-up.sh'), false],
    ['SECRET_ASSIGN_SHELL 不命中环境变量赋值转发', SECRET_ASSIGN_SHELL.test('export PGPASSWORD="$PG_PASSWORD"'), false],
    ['SOURCE_EXT 认 java', SOURCE_EXT.test('A.java'), true],
    ['SOURCE_EXT 不认二进制', SOURCE_EXT.test('minio.exe'), false],
    ['BUILD_DIR 认 target', BUILD_DIR.test('backend/auth-service/target/x.xml'), true],
    ['BUILD_DIR 不认 src', BUILD_DIR.test('backend/auth-service/src/x.xml'), false],
  ]
  for (const [name, actual, expected] of cases) check(name, actual === expected, 'actual=' + actual)
  console.log(fail === 0 ? '\nSOURCE-TRACKING SELF-CHECK OK' : '\nSOURCE-TRACKING SELF-CHECK FAILED (' + fail + ')')
  process.exit(fail === 0 ? 0 : 1)
}

console.log('== 源文件纳管自检 ==')

// ---------------- C-1 源码不能被忽略 ----------------
// --others --ignored：只列未跟踪且被忽略的文件，已跟踪文件即使命中规则也不出现，
// 正是我们要找的那一类——本来该进库、却被规则挡在外面的源码。
const ignored = git(['ls-files', '--others', '--ignored', '--exclude-standard'])
  .split('\n')
  .filter(Boolean)
// .local/ 是本地临时区（历史验证快照、探针脚本），按设计不进版本管理，
// 它被忽略是规则生效的证据，不是源码被吞。判据只针对会进库的源码目录。
const swallowed = ignored.filter(
  (p) => SOURCE_EXT.test(p) && !BUILD_DIR.test(p) && !p.startsWith('.local/') && !p.startsWith('.agent-teams/'),
)
check('C-1 源码未被 .gitignore 吞掉', swallowed.length === 0, swallowed.slice(0, 8).join(', '))
if (swallowed.length && REPORT_ONLY) console.log('    被忽略的源码：\n      ' + swallowed.join('\n      '))

// ---------------- C-2 构建必需文件必须被跟踪 ----------------
const tracked = new Set(git(['ls-files']).split('\n').filter(Boolean))
const missing = REQUIRED_TRACKED.filter((p) => existsSync(resolve(root, p)) && !tracked.has(p))
check('C-2 构建必需文件全部被跟踪', missing.length === 0, missing.join(', '))

// ---------------- C-3 / C-4 / C-5 逐个已跟踪文本文件扫描 ----------------
const SELF = resolve(root, 'scripts/check-source-tracking.mjs')
const TEXT_EXT = /\.(java|scala|mjs|js|ts|sh|ps1|py|sql|xml|ya?ml|json|bat|cypher|imports)$/
const scanTargets = [...tracked].filter((p) => TEXT_EXT.test(p) && !BUILD_DIR.test(p))

const debugHits = []
const secretHits = []
const absPathHits = []
const knownSecretFiles = new Set(KNOWN_SECRETS.map((k) => k.file))

for (const rel of scanTargets) {
  const abs = resolve(root, rel)
  if (!existsSync(abs) || abs === SELF) continue
  let text
  try {
    text = readFileSync(abs, 'utf8')
  } catch {
    continue
  }
  // 本脚本自身与盘点文档会引用这些模式串，跳过以免自指
  const isDoc = rel.startsWith('docs/')
  if (/\.java$/.test(rel)) {
    const lines = text.split('\n')
    lines.forEach((line, i) => {
      if (/System\.(out|err)\.print|printStackTrace\(/.test(line)) {
        // 注释里提到这些词不算残留
        if (!/^\s*(\/\/|\*|\/\*)/.test(line)) debugHits.push(rel + ':' + (i + 1))
      }
    })
  }
  /* 判据范围：src/main、deploy/，以及 scripts/ 与 frontend/scripts/。
   *
   * 脚本曾经不在范围里，代价是 13 个临时脚本把演示口令和内网口令直接写在 export 行上，
   * C-4 全绿——判据只覆盖「服务运行时会读的代码」，而口令泄漏发生在「人会执行的脚本」里，
   * 两件事本来就不同。测试夹具（src/test）仍排除：那里的固定串不是运行时会用到的密钥。 */
  const isMainCode = /\/src\/main\//.test(rel)
    || /^backend\/deploy\//.test(rel)
    || /^deploy\//.test(rel)
    || /^scripts\//.test(rel)
    || /^frontend\/scripts\//.test(rel)
  if (!isDoc && isMainCode && !knownSecretFiles.has(rel)) {
    const lines = text.split('\n')
    lines.forEach((line, i) => {
      if (/^\s*(#|\/\/|\*)/.test(line)) return
      if (SECRET_ASSIGN.test(line) || SECRET_ASSIGN_SHELL.test(line)) secretHits.push(rel + ':' + (i + 1) + ' ' + line.trim().slice(0, 80))
    })
  }
  if (/^backend\/deploy\//.test(rel) && /\.(ps1|sh|bat|py)$/.test(rel)) {
    const lines = text.split('\n')
    lines.forEach((line, i) => {
      if (/D:\\zuoye|D:\/zuoye|\/d\/zuoye/.test(line)) absPathHits.push(rel + ':' + (i + 1))
    })
  }
}

check('C-3 已跟踪 Java 无调试输出残留', debugHits.length === 0, debugHits.slice(0, 8).join(', '))
check('C-4 无未登记的明文密钥默认值', secretHits.length === 0, secretHits.slice(0, 5).join(' | '))
check('C-5 部署脚本无项目根绝对路径', absPathHits.length === 0, absPathHits.slice(0, 8).join(', '))

// ---------------- 已登记密钥的时效性：文件不存在或已不再命中就该删登记 ----------------
const staleSecrets = KNOWN_SECRETS.filter((k) => {
  const abs = resolve(root, k.file)
  if (!existsSync(abs)) return true
  return !SECRET_ASSIGN.test(readFileSync(abs, 'utf8'))
})
check('C-4 密钥登记表无过期条目', staleSecrets.length === 0, staleSecrets.map((k) => k.file).join(', '))

/* C-6 占位摘要不得对应任何已知口令。
 * 与 C-4 的区别：C-4 查的是「源码里写没写明文口令」，C-6 查的是
 * 「schema 里那个看起来安全的 hash 是不是某个已知口令的摘要」——后者更隐蔽，
 * 因为它长得像正常占位值，但拿 Campus@2026 一试就能登录。 */
const badHashes = []
for (const rel of HASH_FILES) {
  const p = resolve(root, rel)
  if (!existsSync(p)) continue
  const text = readFileSync(p, 'utf8')
  for (const h of new Set(text.match(BCRYPT_HASH) || [])) {
    if (KNOWN_BAD_HASHES.includes(h)) badHashes.push(rel + ' → ' + h.slice(0, 24) + '…')
  }
}
check('C-6 占位摘要不对应任何已知口令', badHashes.length === 0, badHashes.join(' | '))

if (REPORT_ONLY) {
  console.log('\n[--report] 仅报告，不改变结论')
  process.exit(0)
}
console.log(fail === 0 ? '\nSOURCE-TRACKING OK' : '\nSOURCE-TRACKING FAILED (' + fail + ')')
process.exit(fail === 0 ? 0 : 1)
