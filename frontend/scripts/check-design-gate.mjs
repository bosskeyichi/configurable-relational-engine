#!/usr/bin/env node
// 设计门禁：把 docs/前端设计重构规范.md §7.1 里「静态可判」的规则全部机器化。
//
// 只查两类东西：
//   1. 一旦回退就会悄悄复发的（hex 硬编码、渐变回潮、emoji、内部编号上屏、页面直连 GSAP）
//   2. 人眼评审时容易漏、但会直接毁掉体感的（布局属性动画、散值 z-index、10px 字号、
//      越值间距、无限循环动画、transition: all）
//
// 判定范围是 <style> 块与 .css 文件；模板与脚本里的颜色由常量表承担，
// 那条规则由「脚本 hex」一项单独守。
//
// 为什么注释要先剥掉再扫：本文件的规则说明里就会写到被禁的写法（例如「不写 transition: all」），
// 不剥注释就会自己把自己判红。但 11px 的用途标注恰好写在注释里，
// 所以剥注释前先按规则块把注释取出来，供字号判定使用。

import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const errors = []
const warnings = []

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) walk(p, out)
    else if (f.endsWith('.vue') || f.endsWith('.css') || f.endsWith('.js')) out.push(p)
  }
  return out
}

// 入口 HTML 也是样式与上屏文案的载体（title / description / 内联 style），
// 它的文案同样会直接出现在浏览器标签与搜索结果里，因此与 src 一并扫。
const ENTRY_HTML = join(root, 'index.html')
const files = walk(join(root, 'src'))
const vueFiles = files.filter((f) => f.endsWith('.vue'))
const jsFiles = files.filter((f) => f.endsWith('.js'))
const styleFiles = [...files.filter((f) => f.endsWith('.vue') || f.endsWith('.css')), ENTRY_HTML]
const relOf = (file) => {
  const full = file.replace(/\\/g, '/')
  const at = full.indexOf('/src/')
  // 入口 HTML 不在 src 下，单独给一个相对仓库根的可读名字
  return at < 0 ? 'frontend/index.html' : 'src/' + full.slice(at + 5)
}

const EMOJI = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}]/u

/**
 * 取样式内容（.vue 取 <style> 块，.css 取全文），行号由 styleLineOffset 换算回真实行号。
 * 直接报样式块内的相对行号，排查时要自己数一遍，等于把定位成本推给读日志的人。
 *
 * .css 分支是补上的盲区：walk() 一直把 .css 收进文件列表，但这里只认 <style> 块，
 * 于是 styles/motion.css 从未进入规则块解析——扫描计数里有它，规则一条没跑过。
 */
function styleOf(src, file = '') {
  if (file.endsWith('.css')) return src
  const m = src.match(/<style[^>]*>([\s\S]*?)<\/style>/g)
  if (!m) return ''
  return m.map((b) => b.replace(/^<style[^>]*>/, '').replace(/<\/style>$/, '')).join('\n')
}

/** 样式块第一行在文件里的行号（1 基）；.css 文件恒为 1。 */
function styleLineOffset(file, src) {
  if (file.endsWith('.css')) return 1
  const idx = src.indexOf('<style')
  if (idx < 0) return 1
  const before = src.slice(0, idx)
  const openTagEnd = src.indexOf('>', idx)
  const beforeBody = src.slice(0, openTagEnd + 1)
  return (beforeBody.match(/\n/g) || []).length + 2
}

/** 剥掉注释，保留换行以维持行号。 */
const stripComments = (css) => css.replace(/\/\*[\s\S]*?\*\//g, (b) => b.replace(/[^\n]/g, ' '))

/**
 * 把样式拆成规则块：{ selector, body, line, notes }。
 * notes 收集该块自身与其前一段注释，用于 11px 的用途标注判定。
 * @media 与 @keyframes 会被展开成内部规则，选择器带上外层前缀，行号仍然准确。
 */
function ruleBlocks(css) {
  const blocks = []
  let pendingNotes = ''
  let depth = 0
  let selector = ''
  let body = ''
  let line = 1
  let bodyLine = 1
  let i = 0
  let curLine = 1
  let atRuleStack = []

  const flush = () => {
    if (selector.trim() && body.trim()) {
      // notes 收集块内注释：11px 的用途标注写在声明旁，剥掉注释就永远读不到它
      const innerNotes = (body.match(/\/\*[\s\S]*?\*\//g) || []).join(' ')
      blocks.push({
        selector: [...atRuleStack, selector.trim()].join(' '),
        body: body.replace(/\/\*[\s\S]*?\*\//g, ' '),
        line: bodyLine,
        notes: pendingNotes + ' ' + innerNotes,
      })
    }
    selector = ''
    body = ''
    pendingNotes = ''
  }

  while (i < css.length) {
    const ch = css[i]
    if (ch === '\n') curLine++
    if (ch === '{') {
      depth++
      if (depth === 1) bodyLine = curLine
      if (selector.trim().startsWith('@')) atRuleStack.push(selector.trim())
    } else if (ch === '}') {
      depth--
      if (depth === 0) flush()
      if (depth === 1 && atRuleStack.length) atRuleStack.pop()
    } else if (depth === 0) {
      // 顶层注释同样要收进 notes：写进 selector 会让选择器变成一段注释文本，
      // 既污染 @media / @keyframes 的前缀识别，也让块前的 micro 标注永远读不到。
      if (ch === '/' && css[i + 1] === '*') {
        const end = css.indexOf('*/', i + 2)
        const comment = end < 0 ? css.slice(i) : css.slice(i, end + 2)
        pendingNotes += ' ' + comment
        curLine += (comment.match(/\n/g) || []).length
        i = end < 0 ? css.length : end + 2
        continue
      }
      selector += ch
      line = curLine
    } else {
      // 注释也要进 body：11px 的 micro 标注就在声明之间，先收进来再统一剥离
      if (ch === '/' && css[i + 1] === '*') {
        const end = css.indexOf('*/', i + 2)
        const comment = end < 0 ? css.slice(i) : css.slice(i, end + 2)
        body += comment
        curLine += (comment.match(/\n/g) || []).length
        i = end < 0 ? css.length : end + 2
        continue
      }
      body += ch
    }
    i++
  }
  return blocks
}

// ============ 第 1 组：去 AI 味（v1.1 五项 + 彩色实底 tag） ============

// token 的唯一落点：只有这两份样式表允许出现原始色值，其余文件一律引用变量
const TOKEN_FILES = new Set(['src/styles/index.css', 'src/styles/motion.css'])

for (const file of styleFiles) {
  const rel = relOf(file)
  const src = readFileSync(file, 'utf8')
  const style = styleOf(src, file)
  const isTokenFile = TOKEN_FILES.has(rel)

  const hexes = isTokenFile ? [] : style.match(/#[0-9a-fA-F]{3,8}\b/g) || []
  if (hexes.length) {
    errors.push(rel + ' 的样式里有 ' + hexes.length + ' 处 hex 硬编码：' + hexes.slice(0, 3).join(' '))
  }

  // 图表面积渐隐写在 JS 配置的 colorStops 里，不在样式块，因此不受此条约束
  const grad = isTokenFile ? [] : style.match(/(linear|radial|conic)-gradient/g) || []
  if (grad.length) errors.push(rel + ' 的样式里有 ' + grad.length + ' 处渐变（装饰性渐变已禁用）')

  const emoji = src.match(EMOJI)
  if (emoji) errors.push(rel + ' 含 emoji：' + emoji[0])

  // 模板注释里可以写规范条目（那是给维护者看的），只有渲染出来的文案才算泄漏
  const tplMatch = src.match(/<template>([\s\S]*?)<\/template>/)
  if (tplMatch) {
    const visible = tplMatch[1].replace(/<!--[\s\S]*?-->/g, '')
    const leaks = visible.match(/ADR-\d+|确认\s*Q-[A-Z]|§\d+(\.\d+)?|状态机\s*[A-Z]+/g) || []
    if (leaks.length) errors.push(rel + ' 界面文案出现内部编号：' + leaks.slice(0, 3).join(' '))
  }

  const dark = src.match(/<el-tag[^>]*effect="dark"[^>]*>/g) || []
  if (dark.length) errors.push(rel + ' 使用了彩色实底 tag：' + dark[0].slice(0, 60))
}

// ============ 第 2 组：§7.1 新增六项（静态可判部分） ============

/** 动画属性白名单：动到布局属性必然掉帧，且会让相邻元素跟着重排（§5.7）。 */
const LAYOUT_ANIMATED =
  /\b(width|height|top|left|right|bottom|margin|margin-top|margin-bottom|margin-left|margin-right|padding|padding-top|padding-left|padding-right|padding-bottom)\b/

/** 合法 z-index 档位（§2.6）。0 与 auto 属 base 档，一并放行。 */
const Z_LEVELS = new Set([0, 10, 20, 30, 40, 50])

/** 间距合法取值（§2.4 的 4px 基数归档表）。 */
const SPACING_OK = new Set([0, 1, 2, 3, 4, 8, 12, 16, 24, 32, 48, 64])
const SPACING_FORBIDDEN = new Set([6, 10, 14, 18, 22, 26, 30])

/** 承载间距语义的属性。border-radius、font-size、width 不在其列。 */
const SPACING_PROP =
  /^(padding|margin|gap|row-gap|column-gap|inset|top|right|bottom|left)(-(top|right|bottom|left|inline|block|inline-start|inline-end|block-start|block-end))?$/

for (const file of styleFiles) {
  const rel = relOf(file)
  const src = readFileSync(file, 'utf8')
  const rawStyle = styleOf(src, file)
  if (!rawStyle) continue
  // 交给 ruleBlocks 的是未剥注释的原文：11px 的 micro 标注写在声明之间，
  // 先剥再解析会让它永远读不到。注释在 block.body 里由 ruleBlocks 统一剥离。
  const blocks = ruleBlocks(rawStyle)
  const lineOffset = styleLineOffset(file, src)

  for (const block of blocks) {
    const at = rel + ':' + (block.line + lineOffset - 1)
    const decls = block.body.split(';').map((d) => d.trim()).filter(Boolean)

    for (const text of decls) {
      // —— 6. transition 不得动布局属性，也不得写 all ——
      const trans = text.match(/^transition(?:-property)?\s*:\s*(.+)$/)
      if (trans) {
        const value = trans[1]
        if (/\ball\b/.test(value)) {
          errors.push(at + ' 使用了 transition: all（会动画未预期的属性，且引爆合成层）')
        }
        if (LAYOUT_ANIMATED.test(value)) {
          errors.push(at + ' 的 transition 动了布局属性：' + text.slice(0, 70))
        }
      }

      // —— 7. z-index 只允许语义档位 ——
      const z = text.match(/^z-index\s*:\s*(-?\d+)/)
      if (z && !Z_LEVELS.has(Number(z[1]))) {
        errors.push(at + ' 的 z-index 是散值 ' + z[1] + '（只允许 0/10/20/30/40/50）')
      }

      // —— 8. 字号下限 ——
      const fs = text.match(/^font-size\s*:\s*(\d+)px/)
      if (fs) {
        const px = Number(fs[1])
        if (px <= 10) {
          errors.push(at + ' 出现 ' + px + 'px 字号（10px 及以下全站禁用）')
        } else if (px === 11 && !/micro/.test(block.notes)) {
          // 11px 只允许时间戳与纯角标。规则块前必须写明 micro 用途，
          // 否则评审无从判断这是「合法的角标」还是「漏改的正文」。
          warnings.push(at + ' 的 11px 未标注 micro 用途（合法用途只有时间戳与角标）')
        }
      }

      // —— 9. 间距归档 ——
      const decl = text.match(/^([a-z-]+)\s*:\s*(.+)$/)
      if (decl && SPACING_PROP.test(decl[1])) {
        const values = decl[2].match(/(\d+)px/g) || []
        for (const v of values) {
          const px = Number(v.replace('px', ''))
          if (SPACING_FORBIDDEN.has(px)) {
            errors.push(
              at + ' 的间距 ' + decl[1] + ': ' + px + 'px 不在归档表内（§2.4 只允许 4/8/12/16/24/32/48）'
            )
          }
        }
      }

      // —— 10. 无限循环动画 ——
      // 进度指示与时钟是唯一例外：它们靠旋转表达「还在跑」，停掉会丢失语义
      const anim = text.match(/^animation\s*:\s*(.+)$/)
      if (anim && /\binfinite\b/.test(anim[1]) && !/progress|clock|spinner/i.test(anim[1])) {
        errors.push(at + ' 含无限循环动画：' + text.slice(0, 70))
      }
    }
  }
}

// ============ 第 3 组：动效层接入（契约要求） ============
// 页面直接连 GSAP 会让时长与缓动在十几处各自分叉，改一次设计要改十几遍且必然漏改。
// 这条检查就是防止「图省事直接 import gsap」在评审后回潮。

// 色表的唯一落点：只有这两份文件允许出现 hex 字面量
const COLOR_TOKEN_FILES = new Set(['src/utils/constants.js', 'src/styles/index.css', 'src/styles/motion.css'])

/** 脚本 hex 检查：.vue 的 <script> 与 src 下的 .js 一视同仁。 */
function checkScriptHex(rel, body) {
  if (COLOR_TOKEN_FILES.has(rel)) return
  const hexInScript = body.match(/['"]#[0-9a-fA-F]{3,8}['"]/g) || []
  if (hexInScript.length) {
    errors.push(
      rel + ' 的脚本里有 ' + hexInScript.length + ' 处 hex 字面量（颜色须并入 CHART_COLOR / GRAPH_COLORS）'
    )
  }
}

for (const file of vueFiles) {
  const rel = relOf(file)
  const src = readFileSync(file, 'utf8')
  const script = src.match(/<script[^>]*>([\s\S]*?)<\/script>/)
  if (!script) continue
  const body = script[1]
  if (/from\s+['"]gsap['"]|import\(\s*['"]gsap['"]\s*\)/.test(body)) {
    errors.push(rel + ' 直接 import 了 gsap（动效一律走 @/motion 的具名接口）')
  }
  if (/from\s+['"]motion-v['"]|import\(\s*['"]motion-v['"]\s*\)/.test(body)) {
    errors.push(rel + ' 直接 import 了 motion-v（用 @/motion 的 resolvePreset 预设）')
  }
  checkScriptHex(rel, body)
}

// 同一套约束扩到 src 下的普通 .js：星图场景（scene.js）曾在这里私藏三个字面色值，
// 只查 .vue 脚本时它们永远看不见，色表就形同虚设。
for (const file of jsFiles) {
  const rel = relOf(file)
  checkScriptHex(rel, readFileSync(file, 'utf8'))
}

const mainSrc = readFileSync(join(root, 'src/main.js'), 'utf8')
if (!/installMotion\(\s*app\s*\)/.test(mainSrc)) {
  errors.push('main.js 未调用 installMotion(app)（动效层没有接入应用入口）')
}
if (!/styles\/motion\.css/.test(mainSrc)) {
  errors.push('main.js 未引入 motion 样式（持续态类名会全部失效）')
}

// ============ 输出 ============

// 计数口径写清楚：样式文件数 = .vue + .css（规则块解析范围），.js 另计（只做脚本 hex）
console.log(
  '[设计门禁] 扫描 ' + styleFiles.length + ' 个样式载体（' + vueFiles.length + ' 个单文件组件 + ' +
    (styleFiles.length - vueFiles.length - 1) + ' 个样式表 + 1 个入口 HTML）与 ' + jsFiles.length + ' 个脚本文件'
)
if (warnings.length) {
  console.log('  WARN ' + warnings.length + ' 项：')
  warnings.slice(0, 20).forEach((w) => console.log('    · ' + w))
  if (warnings.length > 20) console.log('    · 其余 ' + (warnings.length - 20) + ' 项省略')
}
if (errors.length) {
  console.error('  FAIL ' + errors.length + ' 项：')
  errors.forEach((e) => console.error('    · ' + e))
  process.exit(1)
}
console.log('[设计门禁] 全部通过')
