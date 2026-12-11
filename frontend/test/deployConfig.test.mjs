// 部署配置的自检：把「容器里到底有没有场景配置」这件事钉成可执行判据。
//
// 背景：graph-service 找不到 config/engine 时只打一行 warn 就退化成内置 campus 枚举，
// 进程照跑、健康检查照绿，但企业/医院切不过去、/scene/list 空壳、两个行业页全空。
// 这类问题在容器层看不出来，只能从编排文件本身判定。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, existsSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '..', '..')
/* 行尾先归一化：仓库在 Windows 上检出时 compose 可能是 CRLF，
 * 而按行精确比对服务名（'  graph-service:'）会因为行尾的 \\r 匹配不上，
 * 表现为「找不到 graph-service 段」这种与内容无关的假失败。 */
const compose = readFileSync(join(root, 'deploy', 'docker-compose.full.yml'), 'utf8').replace(/\r\n/g, '\n')

/* 取出某个服务在 compose 里的整段。
 * 用按行扫描而不是一条正则：服务名里有连字符（graph-service），
 * 段内又有嵌套键（deploy.resources.limits），正则的环视边界很容易切错。
 * 逐行找到服务名那行，再收到下一个「两个空格缩进 + 名字 + 冒号」为止。 */
function serviceBlock(name) {
  const lines = compose.split('\n')
  const start = lines.findIndex((l) => l === '  ' + name + ':')
  if (start < 0) return ''
  const out = []
  for (let i = start + 1; i < lines.length; i++) {
    const l = lines[i]
    /* 段边界只有两种：下一个同级服务（恰好两个空格缩进），或文件末尾的顶层 volumes。
     *
     * 不能用 /^  [a-z-]+:$/ 判：^ 只锚住前两个空格，`    volumes:` 这种四个空格的行
     * 也会命中，于是把服务自己的挂载声明当成段边界提前 break，
     * 断言就看不见 volumes，表现成「挂载缺失」这种假失败。
     * 这里数前导空格，只有恰好 2 个才算同级键。 */
    const indent = l.length - l.trimStart().length
    if (indent === 2 && /^[a-z][a-z0-9-]*:$/.test(l.trim())) break
    if (indent === 0 && l === 'volumes:') break
    out.push(l)
  }
  return out.join('\n')
}

test('graph-service 挂载了场景配置目录', () => {
  const block = serviceBlock('graph-service')
  assert.ok(block, 'compose 里找不到 graph-service 段')
  assert.ok(block.includes('volumes:'), 'graph-service 没有 volumes：容器内将找不到 config/engine')
  /* 用 includes 而不是正则：挂载串里全是 . / : 这些正则元字符，
   * 一层层转义写下来极易出错，而出错时的失败信息看起来像「挂载真的没了」。 */
  assert.ok(block.includes('../config:/app/config'), 'volumes 里没有 ../config:/app/config，场景配置进不了容器')
})

test('镜像构建不依赖 config 目录（配置走挂载，改场景包不用重建镜像）', () => {
  const df = readFileSync(join(root, 'backend', 'deploy', 'Dockerfile.graph'), 'utf8')
  // 不 COPY 是刻意的：配置改一次就重建镜像会把部署时间从秒级拖到分钟级。
  // 这里断言的是「不 COPY」这个选择本身，防止有人为了省事加回去、与挂载重复。
  assert.ok(!/^COPY\s+config/m.test(df), 'Dockerfile.graph 不应 COPY config：配置由 compose 挂载提供')
})

test('compose 声明的场景配置文件都真实存在', () => {
  for (const sid of ['campus', 'enterprise', 'hospital']) {
    const p = join(root, 'config', 'engine', 'scenes', sid + '.json')
    assert.ok(existsSync(p), '缺少场景配置 ' + p)
  }
  assert.ok(existsSync(join(root, 'config', 'engine', 'scene.schema.json')), '缺少 scene.schema.json')
})

test('健康检查覆盖场景配置加载，且排在登录之后', () => {
  const sh = readFileSync(join(root, 'scripts', 'deploy-health.sh'), 'utf8')
  assert.match(sh, /scene\/current/, '健康检查没探 scene/current：容器能起但配置没进去时查不出来')
  assert.match(sh, /scene\/list/, '健康检查没探 scene/list：只加载了部分场景时查不出来')
  // 场景接口要 JWT，登录前调只会拿到 401，那一项会永远失败并淹掉真问题
  const loginIdx = sh.indexOf('/api/auth/login')
  const sceneIdx = sh.indexOf('scene/current')
  assert.ok(loginIdx > 0 && sceneIdx > loginIdx, '场景检查必须排在登录之后，否则拿不到 token')
})
