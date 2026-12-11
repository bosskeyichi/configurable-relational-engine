#!/usr/bin/env node
// SFC 编译自检：对 src 下每个 .vue 走一遍 @vue/compiler-sfc 的 parse + compileScript + compileTemplate。
//
// 为什么需要它：vite build 在部分环境里起不来（沙箱禁止创建 pipe 型子进程，esbuild 服务 spawn EPERM），
// 而"构建通过"里真正容易出错的是模板与 <script setup> 的编译，不是产物落盘。
// 这一步与 vite 用的是同一个编译器，能把模板语法错、脚本编译错挡在提交前，且不依赖 esbuild 与网络。
// 它不替代 vite build（产物、打包、chunk 拆分仍以 build 为准），是提交前的一道快速门。
import { readdirSync, statSync, readFileSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parse, compileScript, compileTemplate } from 'vue/compiler-sfc'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) walk(p, out)
    else if (f.endsWith('.vue')) out.push(p)
  }
  return out
}

const files = walk(join(root, 'src'))
const errors = []
let compiled = 0

for (const file of files) {
  const rel = file.replace(root, 'frontend')
  const src = readFileSync(file, 'utf8')
  const { descriptor, errors: parseErrors } = parse(src, { filename: file })
  if (parseErrors.length) {
    errors.push(rel + ' 解析失败：' + parseErrors[0].message)
    continue
  }
  // 纯模板组件（无 <script>）不需要编译脚本；compileScript 对它们会直接报错
  if (descriptor.script || descriptor.scriptSetup) {
    try {
      compileScript(descriptor, { id: 'sfc-check' })
    } catch (e) {
      errors.push(rel + ' 脚本编译失败：' + e.message)
      continue
    }
  }
  if (descriptor.template) {
    const t = compileTemplate({ source: descriptor.template.content, filename: file, id: 'sfc-check' })
    if (t.errors.length) {
      errors.push(rel + ' 模板编译失败：' + (t.errors[0].message || t.errors[0]))
      continue
    }
  }
  compiled++
}

console.log('[SFC 自检] 编译 ' + compiled + '/' + files.length + ' 个单文件组件')
if (errors.length) {
  errors.forEach((e) => console.error('  FAIL ' + e))
  process.exit(1)
}
console.log('[SFC 自检] 全部通过')
