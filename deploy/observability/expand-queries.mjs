// deploy/observability/expand-queries.mjs
//
// 把 Grafana dashboard JSON 里的面板 SQL 抽出来，并把 Grafana 宏替换成具体值，
// 交给 psql 直接执行。验证脚本只负责调这个文件、跑 psql、判定结果。
//
// 为什么单独成文件而不是塞进 shell 里用 node -e：
//   node -e 的脚本要穿过 bash 单引号，正则里的反斜杠、引号、$ 符号会被吃一层，
//   改一次错一次。第一次尝试就是这么把 '\$__timeFrom()' 展开成了字面 "+ FROM +"，
//   12 条查询全部语法错误。独立文件里写，引号就是所见即所得。
//
// 用法：
//   node expand-queries.mjs list  <dashboard.json> <out.json>
//   node expand-queries.mjs one   <dashboard.json> <index> <from> <to> <tenant> <scene> <out.sql> <out.meta>
import { readFileSync, writeFileSync } from 'node:fs'

const [mode, dashboardPath, ...rest] = process.argv.slice(2)

const readDashboard = () => {
  const d = JSON.parse(readFileSync(dashboardPath, 'utf8'))
  const out = []
  for (const p of d.panels || []) {
    for (const t of p.targets || []) {
      if (t.sql) out.push({ id: p.id, title: p.title, type: p.type, sql: t.sql })
    }
  }
  return out
}

if (mode === 'list') {
  const [outPath] = rest
  const qs = readDashboard()
  writeFileSync(outPath, JSON.stringify(qs, null, 2))
  process.stdout.write(String(qs.length))
} else if (mode === 'one') {
  const [index, from, to, tenant, scene, outSql, outMeta] = rest
  const q = readDashboard()[Number(index)]
  if (!q) {
    console.error('索引越界: ' + index)
    process.exit(2)
  }
  // 时间宏展开为带引号的字面量。$__timeFilter(col) 展开成 col BETWEEN 'from' AND 'to'。
  const sql = q.sql
    .replaceAll('$__timeFrom()', "'" + from + "'")
    .replaceAll('$__timeTo()', "'" + to + "'")
    .replace(/\$__timeFilter\(([^)]*)\)/g, (_, col) => col + " BETWEEN '" + from + "' AND '" + to + "'")
    .replaceAll('$tenant', tenant)
    .replaceAll('$scene', scene)
  writeFileSync(outSql, sql + '\n')
  writeFileSync(outMeta, q.id + '\t' + q.title)
} else {
  console.error('用法: node expand-queries.mjs list|one ...')
  process.exit(2)
}
