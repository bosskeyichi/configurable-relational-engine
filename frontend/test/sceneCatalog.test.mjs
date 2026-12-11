// 场景包清单（scripts/lib/scene-catalog.mjs）与磁盘真实状态的一致性。
//
// 为什么需要这条测试：四个门禁脚本的场景判据都从这份清单取，清单本身写错时，
// 四个脚本会一致地判定「通过」——错得很整齐。这类错误只能靠一条独立于脚本的断言挡住。
//
// 判据全部是双向的：
//   1. 业务域 = 磁盘上 status=active 的包（不是「比三个」）
//   2. 能力包 = 磁盘上 status=draft 的包（不是「比另外三个」）
//   3. 缺口登记必须与磁盘现状一致：登记说缺的确实还缺，登记说有的确实已经有
// 单向判据会退化成既成事实：漏一份和一直缺着长得一样。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

import {
  BUSINESS_SCENES,
  CAPABILITY_PACKS,
  SCENE_PACKS,
  EXTENSION_KEYS,
  EXTENSION_GAPS,
  SCENES_WITHOUT_DEMO,
  diffSet,
} from '../../scripts/lib/scene-catalog.mjs'

const here = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(here, '..', '..')
const scenesDir = join(repoRoot, 'config', 'engine', 'scenes')
const demoDir = join(repoRoot, 'config', 'engine', 'demo')

const readJson = (p) => JSON.parse(readFileSync(p, 'utf8'))
const sceneFiles = readdirSync(scenesDir).filter((f) => f.endsWith('.json'))
const scenes = sceneFiles.map((f) => ({ file: f, id: f.replace(/\.json$/, ''), cfg: readJson(join(scenesDir, f)) }))
const byStatus = (s) => scenes.filter((x) => x.cfg.scene?.status === s).map((x) => x.id).sort()

test('业务域清单等于磁盘上 status=active 的包', () => {
  assert.deepEqual([...BUSINESS_SCENES].sort(), byStatus('active'))
})

test('能力包清单等于磁盘上 status=draft 的包', () => {
  assert.deepEqual([...CAPABILITY_PACKS].sort(), byStatus('draft'))
})

test('SCENE_PACKS 是两类之和，且与磁盘文件全集一致', () => {
  assert.deepEqual([...SCENE_PACKS].sort(), scenes.map((x) => x.id).sort())
  // 两类不能相交：一个包既有 active 又是 draft 时，上面两条会各自成立而总览仍是错的
  const overlap = BUSINESS_SCENES.filter((id) => CAPABILITY_PACKS.includes(id))
  assert.deepEqual(overlap, [], '业务域与能力包重叠：' + overlap.join(','))
})

test('扩展开关缺口登记与磁盘现状一致（双向）', () => {
  for (const s of scenes) {
    const declared = Object.keys(s.cfg.extensions ?? {})
    const registered = EXTENSION_GAPS[s.id] ?? []
    // 登记说缺的，必须确实还缺着
    for (const k of registered) {
      assert.equal(declared.includes(k), false, s.id + ' 已声明 ' + k + '，该删 EXTENSION_GAPS 里的登记')
    }
    // 没登记的，必须五项齐全
    const missing = diffSet(declared, EXTENSION_KEYS.filter((k) => !registered.includes(k)))
    assert.equal(missing, null, s.id + ' 扩展开关与登记不符：' + missing)
  }
  // 登记了不存在的场景，说明改名后没同步
  const unknown = Object.keys(EXTENSION_GAPS).filter((id) => !SCENE_PACKS.includes(id))
  assert.deepEqual(unknown, [], 'EXTENSION_GAPS 里有不存在的场景：' + unknown.join(','))
})

test('演示数据缺口登记与磁盘现状一致（双向）', () => {
  const demoIds = readdirSync(demoDir)
    .filter((f) => f.endsWith('.json') && !/annotated/i.test(f))
    .map((f) => f.replace(/\.demo\.json$/, ''))
  for (const id of Object.keys(SCENES_WITHOUT_DEMO)) {
    assert.equal(demoIds.includes(id), false, id + ' 已有演示数据，该删 SCENES_WITHOUT_DEMO 里的登记')
  }
  const expected = SCENE_PACKS.filter((id) => !(id in SCENES_WITHOUT_DEMO)).sort()
  assert.deepEqual(demoIds.sort(), expected, '演示数据集与登记不符')
})

test('演示数据内部的 sceneId 等于文件名', () => {
  const demoFiles = readdirSync(demoDir).filter((f) => f.endsWith('.json') && !/annotated/i.test(f))
  const bad = demoFiles.filter((f) => readJson(join(demoDir, f)).sceneId !== f.replace(/\.demo\.json$/, ''))
  assert.deepEqual(bad, [], '演示数据 sceneId 与文件名不一致：' + bad.join(','))
})

test('diffSet 只比成员不比个数', () => {
  assert.equal(diffSet(['a', 'b'], ['a', 'b']), null)
  // 个数相同、成员不同：只比长度会误判为通过
  assert.notEqual(diffSet(['a', 'x'], ['a', 'b']), null)
  assert.match(diffSet(['a'], ['a', 'b']), /缺少 b/)
  assert.match(diffSet(['a', 'b'], ['a']), /多出 b/)
})
