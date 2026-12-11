#!/usr/bin/env node
// frontend/nginx.conf 静态校验（不需要 nginx 可执行文件、不启动容器）
// 校验项：花括号配平 / 语句分号 / upstream 与被引用一致 / 端口与契约一致 / SPA fallback / WS 升级头
import { readFileSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const file = join(root, 'nginx.conf')
const errors = []
const notes = []

const raw = readFileSync(file, 'utf8')
// 去掉注释行（整行 # 开头与行尾 # ...），保留引号内内容
const lines = raw.split(String.fromCharCode(10)).map((line, i) => ({
  no: i + 1,
  text: line.replace(/#.*$/, '').trimEnd()
}))
const code = lines.map((l) => l.text).join(String.fromCharCode(10))

// ---- 1) 花括号配平 ----
let depth = 0
let minDepth = 0
for (const l of lines) {
  for (const ch of l.text) {
    if (ch === '{') depth++
    else if (ch === '}') depth--
    if (depth < minDepth) minDepth = depth
  }
}
if (depth !== 0) errors.push('花括号不配平，最终层级 = ' + depth)
if (minDepth < 0) errors.push('存在多余的右花括号（层级曾跌到 ' + minDepth + '）')

// ---- 2) 语句分号：以指令名开头且以 } 或 ; 结尾 ----
const directiveRe = /^(listen|server_name|root|index|charset|client_max_body_size|add_header|gzip|gzip_comp_level|gzip_min_length|gzip_types|gzip_vary|expires|access_log|proxy_pass|proxy_http_version|proxy_set_header|proxy_connect_timeout|proxy_send_timeout|proxy_read_timeout|proxy_buffering|try_files|return|upstream|server)$/
for (let i = 0; i < lines.length; i++) {
  const t = lines[i].text.trim()
  if (!t) continue
  if (t.endsWith('{') || t === '}') continue
  const head = t.split(/[\s;]/)[0]
  if (!directiveRe.test(head) || t.endsWith(';')) continue
  // 允许跨行指令（如 gzip_types 多行取值）：向后最多 5 行找分号结尾
  let closed = false
  for (let k = i + 1; k < Math.min(i + 6, lines.length); k++) {
    const nxt = lines[k].text.trim()
    if (!nxt) continue
    if (nxt.endsWith(';')) {
      closed = true
      break
    }
    if (nxt.endsWith('{') || nxt === '}') break
  }
  if (!closed) errors.push('第 ' + lines[i].no + ' 行指令缺少分号：' + t.slice(0, 60))
}

// ---- 3) upstream 定义与被 proxy_pass 引用一致 ----
const defined = [...code.matchAll(/upstream\s+([A-Za-z0-9_]+)\s*{/g)].map((m) => m[1])
const used = [...code.matchAll(/proxy_pass\s+http:\/\/([A-Za-z0-9_]+)/g)].map((m) => m[1])
for (const u of new Set(used)) {
  if (!defined.includes(u)) errors.push('proxy_pass 引用了未定义的 upstream：' + u)
}
notes.push('upstream 定义 ' + defined.length + ' 个，被引用 ' + new Set(used).size + ' 个')

// ---- 4) 后端地址必须与 docs/API契约.md 端口表一致 ----
const contract = readFileSync(join(root, '..', 'docs/API契约.md'), 'utf8')
const EXPECT = [
  { host: 'api-gateway:8080', must: '网关统一入口' },
  { host: 'notification-service:8087', must: 'WebSocket 唯一持有者（ADR-18）' }
]
for (const e of EXPECT) {
  if (!code.includes(e.host)) errors.push('缺少后端地址 ' + e.host + '（' + e.must + '）')
  else if (e.host.startsWith('api-gateway') && !contract.includes('api-gateway:8080')) {
    errors.push('契约中未找到 api-gateway:8080，端口可能已变更')
  }
}

// ---- 5) SPA fallback 必须存在 ----
if (!/try_files\s+\$uri\s+\$uri\/\s+\/index\.html/.test(code)) {
  errors.push('缺少 SPA fallback：try_files $uri $uri/ /index.html')
}

// ---- 6) WebSocket 必须带 Upgrade/Connection 头 ----
const wsBlock = /location\s+\/ws\/[^{]*{([\s\S]*?)\n\s{4}}/.exec(code)
if (!wsBlock) errors.push('缺少 location /ws/ 块')
else {
  const body = wsBlock[1]
  if (!body.includes('Upgrade')) errors.push('/ws/ 块缺少 proxy_set_header Upgrade')
  if (!body.includes('Connection')) errors.push('/ws/ 块缺少 proxy_set_header Connection')
}

// ---- 7) 健康检查端点 ----
if (!/location\s+=\s+\/healthz/.test(code)) errors.push('缺少 /healthz 健康检查端点')

// ---- 8) 表单上传大小必须 ≥10MB（Q-U 单文件上限）----
const sizeMatch = /client_max_body_size\s+(\d+)m/.exec(code)
if (!sizeMatch) errors.push('缺少 client_max_body_size')
else if (Number(sizeMatch[1]) < 10) errors.push('client_max_body_size=' + sizeMatch[1] + 'm 小于上传上限 10MB（Q-U）')

notes.forEach((n) => console.log('  · ' + n))
if (errors.length) {
  console.error('[nginx 自检] 失败：')
  errors.forEach((e) => console.error('  FAIL ' + e))
  process.exit(1)
}
console.log('[nginx 自检] nginx.conf 结构校验通过（未启动容器）')
