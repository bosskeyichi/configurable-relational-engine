#!/usr/bin/env node
// 中文 Windows 下 esbuild 清理系统 Temp 会报「Access denied」（构建陷阱 D-05，qa 实测）
// 这不是代码问题：esbuild 在 Windows 用 os.tmpdir()，指向 C:\Users\<中文名>\AppData\Local\Temp
// 中文用户名路径 + 权限/杀软占用 -> EPERM。解法是把 TMPDIR/TEMP/TMP 指向项目内目录。
//
// 本脚本自动完成这件事，避免依赖每个成员记住环境变量：
//   pnpm run build  ->  node scripts/build.mjs  ->  内部设置临时目录后调用 vite build
//
// Windows 下 os.tmpdir() 读的是 TEMP（其次 TMP），所以两个都要设；
// 同时设 TMPDIR 兼容 git-bash / MSYS 与 Linux 开发者。
import { spawn } from 'node:child_process'
import { mkdirSync, rmSync, existsSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const tmpDir = join(root, '.tmp-build')

// 覆盖既有构建陷阱说明里提到的目录名，保持团队文档一致（qa 的 §3.1 用的也是 .tmp-build）
mkdirSync(tmpDir, { recursive: true })

const env = {
  ...process.env,
  TMPDIR: tmpDir,
  TEMP: tmpDir,
  TMP: tmpDir
}

// 提示当前实际使用的是哪个临时目录，便于排错时一眼确认
console.log('[build] 临时目录 -> ' + tmpDir)

const isWin = process.platform === 'win32'
// 依赖由 pnpm 管理，直接走 pnpm exec 调 vite：npx 会另起 npm 层解析，多一层版本来源
// Windows 上 pnpm 的 bin 是 .cmd，需要 shell 才能正确拉起
const child = spawn(isWin ? 'pnpm.cmd' : 'pnpm', ['exec', 'vite', 'build', ...process.argv.slice(2)], {
  cwd: root,
  env,
  stdio: 'inherit',
  shell: isWin
})

child.on('exit', (code) => {
  // 构建结束后清理临时目录；失败也不影响产物判定（vite 已自行报告）
  try {
    if (existsSync(tmpDir)) rmSync(tmpDir, { recursive: true, force: true })
  } catch {
    // 清理失败不阻断构建结果，通常是文件仍被占用，下次会覆盖
  }
  process.exit(code ?? 0)
})

child.on('error', (err) => {
  console.error('[build] 启动 vite 失败：' + err.message)
  process.exit(1)
})
