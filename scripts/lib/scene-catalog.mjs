// 场景包清单的唯一来源。
//
// 为什么抽出来：check-engine-design / check-engine-impl / check-privacy / check-scene-packs
// 各自写了一份 EXPECTED_SCENES，且都停在「四个场景」——新增 enterprise / hospital 后
// 四份清单同时过期，四个脚本一起 FAIL。清单分叉的真实代价不是四处改，而是
// 「改了三处、漏了一处，门禁仍然全绿」。
//
// 三条清单语义不同，不能合并成一个：
//   BUSINESS_SCENES   status=active 的业务域：用户能切换的只有这三个
//   CAPABILITY_PACKS  status=draft 的能力包：被业务域通过 compose.include 叠加，不是可切换场景
//   SCENE_PACKS       两者之和，等于 config/engine/scenes/ 下的文件全集
//
// 判据一律用「集合相等」而不是「个数相等」：个数相同但成员不同时，
// 少一个实验文件、多一个正式场景会互相抵消，门禁照绿。

/** 用户可切换的业务域。 */
export const BUSINESS_SCENES = ['campus', 'enterprise', 'hospital']

/** 能力包：由业务域通过 compose.include 叠加，不进场景切换下拉框。 */
export const CAPABILITY_PACKS = ['location-service', 'service-dispatch', 'service-errand']

/**
 * 扩展开关尚未声明齐全的场景，以及缺哪几项。
 *
 * config/engine/README.md 约定「五项扩展开关放 extensions」。schema 里五项都可选，
 * 缺项不会让配置加载失败，只会让内核在运行期按默认值静默降级——正因为不报错，
 * 才需要这份登记把「已知缺着」和「漏写了」区分开。
 *
 * 登记是双向的：补齐后必须删掉这里，否则报「登记过期」；
 * 单向豁免会变成「名单说缺、实际已补」的假记录。
 *
 * 当前三域都完整：enterprise 与 hospital 补上 multiTenant 与 pluggablePositionSource 后
 * 缺口清零。空对象保留不删——check-engine-design / check-engine-impl / check-scene-packs
 * 都 import 它，将来新增业务域没写全五项时仍要在这里登记。
 */
export const EXTENSION_GAPS = {}

/** 场景配置文件的期望全集。新增场景包时同时改这里，四个门禁一起跟上。 */
export const SCENE_PACKS = [...BUSINESS_SCENES, ...CAPABILITY_PACKS]

/**
 * 尚无演示数据集的场景，以及为什么没有。
 *
 * 为什么要有这份登记而不是直接放宽判据：enterprise / hospital 目前没有
 * config/engine/demo/<sceneId>.demo.json，它们能加载、能切、能查图，
 * 只是「不连湖仓也能演示」这条还没有数据支撑。
 *
 * 判据是双向的：
 *   - 有场景没演示数据、且不在本表 → 失败（新增场景必须带演示数据）
 *   - 在本表却已经有演示数据 → 失败（登记过期，会出现「名单说没有、实际有」）
 * 单向放宽会变成既成事实：漏一份和一直缺着长得一样。
 */
export const SCENES_WITHOUT_DEMO = {
  // 目前三份业务域都已编制演示数据集，缺口清零。
  //
  // 这份登记不删：判据是双向的，将来新增业务域却没带演示数据时，
  // 必须在这里显式登记并写明原因，而不是让「少一份」与「本来就没有」长得一样。
}

/** 五项扩展开关的 key，与 scene.schema.json 的 extensions.properties 一一对应。 */
export const EXTENSION_KEYS = [
  'bilateralMatching',
  'trustPropagation',
  'spatioTemporalAnomaly',
  'multiTenant',
  'pluggablePositionSource',
]

/**
 * 集合相等的判据。
 *
 * 返回 null 表示通过，否则返回可读的差异描述（缺哪些、多哪些）。
 * 只比长度不行：长度相同而成员不同时，缺一个和多一个会互相抵消。
 */
export function diffSet(actual, expected) {
  const a = new Set(actual)
  const e = new Set(expected)
  const missing = [...e].filter((x) => !a.has(x))
  const extra = [...a].filter((x) => !e.has(x))
  if (!missing.length && !extra.length) return null
  const parts = []
  if (missing.length) parts.push('缺少 ' + missing.join(','))
  if (extra.length) parts.push('多出 ' + extra.join(','))
  return parts.join('；')
}
