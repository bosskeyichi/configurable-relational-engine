// 场景口径的纯转换：面包屑分组称谓与 403 的拦截原因都在这里定，避免两处各写一份。

/* 三种端名是同一个本人视角在不同业务域的叫法：路由为兼容历史路径分别写成
 * 学生端/员工端/医护端，切到企业或医院场景后三种写法都要收敛成当前 persona。
 * 只认这三种。「行业视图」「管理后台」是并列的功能分组，不是 persona 别名，
 * 一并替换会把组织架构、租户守卫的面包屑改成「学生端」。 */
const PERSONA_GROUPS = ['学生端', '员工端', '医护端']

/** 菜单与面包屑共用的分组名口径：三种端名按当前场景 persona 换称谓，其余分组原样返回。 */
export function groupLabel(rawGroup, personaLabel) {
  const group = rawGroup || '总览'
  return PERSONA_GROUPS.includes(group) && personaLabel ? personaLabel : group
}

/* 403 只区分两类：场景拦截与权限拦截。
 * need 由路由守卫写入；以「场景」开头的是场景配置没启用该页/能力，
 * 其它（角色编号或权限点）一律按权限不足解释。角色编号只进控制台，不上屏。 */
export function refusalKind(need) {
  return String(need || '').startsWith('场景') ? 'scene' : 'permission'
}

export function refusalText(need) {
  if (refusalKind(need) !== 'scene') {
    return {
      title: '无权访问',
      desc: '当前账号没有这个页面的权限。权限由管理员按角色与数据范围分配，换一个账号或请管理员开通后即可进入。',
      note: '要开通权限，把需要访问的页面名称告诉管理员即可。'
    }
  }
  return {
    title: '当前场景不支持',
    desc: '这个功能在当前场景未启用或没有对应能力。场景可以在场景页切换；切换只换业务域，已配置的能力包会随场景一起生效。',
    note: '去场景页换个业务域后再打开这个功能。'
  }
}

/* 图谱页节点选项：从场景模型的实体清单取，不用场景 id 硬判。
 * 配置没来时返回空清单，由页面给出明确提示，而不是留一个空白下拉。 */
export function entityOptions(model) {
  const list = Array.isArray(model?.entityTypes) ? model.entityTypes : []
  return list
    .map((e) => ({
      value: String(e?.graphLabel || e?.key || '').trim(),
      label: String(e?.label || e?.key || '').trim(),
      /* 示例编号：/scene/current 目前只下发 key/label/graphLabel，
       * 这里保留几个前向兼容的字段名，拿到就用、拿不到留空。
       * 不能拿 key 或 label 冒充编号——那样会把「学生」当成可查询的实体 ID。 */
      centerId: String(e?.sampleId || e?.exampleId || e?.businessExample || '').trim()
    }))
    .filter((o) => o.value)
}

/**
 * 节点类型中文名：以当前场景实体清单的 label 为准，静态表只作历史标签兜底。
 * 图谱页此前把八种校园/接单类型写死在页面里，切到企业或医院场景后
 * 详情浮层只能显示 Patient/Doctor 这类英文标签——场景换了、文案没换。
 */
export function typeLabelMap(entityTypes, fallback = {}) {
  const map = { ...fallback }
  for (const e of Array.isArray(entityTypes) ? entityTypes : []) {
    // 实体定义用 graphLabel，图谱下拉用 value；两种形状都来自同一份配置
    const value = String(e?.graphLabel || e?.value || '').trim()
    const label = String(e?.label || '').trim()
    if (value && label) map[value] = label
  }
  return map
}

/** 按实体 key 找图上的标签（如 student → Student）；配置里没有就返回空串。 */
export function graphLabelOf(entityTypes, key) {
  const want = String(key || '').trim().toLowerCase()
  if (!want) return ''
  const hit = (Array.isArray(entityTypes) ? entityTypes : []).find(
    (e) => String(e?.key || '').trim().toLowerCase() === want
  )
  return hit ? String(hit.graphLabel || '').trim() : ''
}

/** 图里有没有数据：节点目录 stats.byType 的键就是图上的实体标签。 */
export function nodeCountOf(stats, type) {
  const byType = stats?.byType
  if (!byType || typeof byType !== 'object') return null
  const direct = byType[type]
  if (typeof direct === 'number') return direct
  const folded = String(type || '').toLowerCase()
  for (const [k, v] of Object.entries(byType)) {
    if (String(k).toLowerCase() === folded && typeof v === 'number') return v
  }
  return 0
}
