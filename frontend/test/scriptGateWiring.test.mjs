// 环境与脚本门禁的接线断言。
//
// 为什么需要这条测试：口令泄漏的修复靠「删掉取值」，但删掉之后能不能被门禁接住
// 是另一件事。这条测试守两件事：
//   1. 统一环境文件不再提供口令默认值，缺失时必须显式失败而不是静默兜底
//   2. 密钥扫描真的会扫脚本目录——判据不覆盖的地方，改完了也没人知道
//
// 判据取自实现本身（脚本里的原文），不另写一份期望值：文本对不上就说明接线断了。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(here, '..', '..')
const read = (p) => readFileSync(join(repoRoot, p), 'utf8')

const envSh = read('scripts/api-smoke/env.sh')
const tracking = read('scripts/check-source-tracking.mjs')

test('统一环境文件不提供演示口令默认值', () => {
  // 有默认值就等于把口令写进仓库，且会让「忘设环境变量」表现为「账号密码错误」
  assert.equal(/export\s+DEMO_PWD\s*=\s*'[^']+'/.test(envSh), false, 'env.sh 仍在导出写死的 DEMO_PWD')
  assert.ok(/smoke_require_demo_pwd\s*\(\)/.test(envSh), 'env.sh 缺少 smoke_require_demo_pwd 校验函数')
  assert.ok(/缺少 DEMO_PWD/.test(envSh), '校验失败时没有可执行的下一步提示')
})

test('缺少 DEMO_PWD 时校验函数返回非零，不静默放行', () => {
  // 用子 shell 跑真实函数：只断言函数返回码，不依赖仓库外的任何环境
  const out = execFileSync(
    'bash',
    ['-c', 'unset DEMO_PWD; source scripts/api-smoke/env.sh >/dev/null 2>&1; smoke_require_demo_pwd >/dev/null 2>&1; echo $?'],
    { cwd: repoRoot, encoding: 'utf8' },
  ).trim()
  assert.equal(out, '1', '缺少 DEMO_PWD 时 smoke_require_demo_pwd 应返回 1，实际返回 ' + out)

  const okOut = execFileSync(
    'bash',
    // 必须是 export 而不是命令前缀赋值：`VAR=x source f` 只在 source 期间可见，
    // 之后调用函数时 VAR 已经没了。这不是实现的问题，是调用方该 export。
    ['-c', 'export DEMO_PWD=dummy-not-a-real-password; source scripts/api-smoke/env.sh >/dev/null 2>&1; smoke_require_demo_pwd >/dev/null 2>&1; echo $?'],
    { cwd: repoRoot, encoding: 'utf8' },
  ).trim()
  assert.equal(okOut, '0', '设置了 DEMO_PWD 时校验应通过，实际返回 ' + okOut)
})

test('起服务脚本不再内嵌口令与第三方密钥', () => {
  // 这七个脚本进版本库，取值写在里面等于提交凭据
  const runScripts = ['auth', 'user', 'data', 'graph', 'analytics', 'gateway', 'notify']
  for (const name of runScripts) {
    const src = read('scripts/.run-' + name + '.sh')
    assert.equal(/export\s+(PG_PASSWORD|NEO4J_PASSWORD|GRAPH_INTERNAL_TOKEN)\s*=\s*'[^'$]/.test(src), false,
      '.run-' + name + '.sh 仍写死口令')
    assert.ok(/\$\{(PG_PASSWORD|NEO4J_PASSWORD|GRAPH_INTERNAL_TOKEN):\?/.test(src),
      '.run-' + name + '.sh 缺少「变量缺失即报错」的写法，会带着空值起服务')
  }
  // 高德 key 是计费凭据，曾被写死在 .run-graph.sh
  const graph = read('scripts/.run-graph.sh')
  assert.equal(/AMAP_KEY\s*=\s*'[^'$]/.test(graph), false, '.run-graph.sh 仍写死 AMAP_KEY')
})

test('密钥扫描覆盖脚本目录', () => {
  // 判据不覆盖 scripts/ 时，13 个脚本带明文口令仍然全绿——这是本次的真实失效
  assert.match(tracking, /\/\^scripts\\\//, 'C-4 扫描范围没有包含 scripts/')
  assert.match(tracking, /\/\^frontend\\\/scripts\\\//, 'C-4 扫描范围没有包含 frontend/scripts/')
  assert.ok(tracking.includes('SECRET_ASSIGN_SHELL'), '缺少 shell 赋值形态的密钥判据（单引号与裸数字都匹配不上原判据）')
})

test('密钥判据自检是绿的（判定逻辑本身成立）', () => {
  // 只验证判定逻辑，不依赖仓库当前状态
  const out = execFileSync('node', ['scripts/check-source-tracking.mjs', '--self-check'], { cwd: repoRoot, encoding: 'utf8' })
  assert.match(out, /SOURCE-TRACKING SELF-CHECK OK/, '判据自检失败：' + out.slice(-400))
})
