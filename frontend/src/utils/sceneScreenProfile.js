// 大屏与设置页按业务域取口径。能力包（派单/跑腿/位置）不是场景，
// 只参与实体术语识别，不参与 KPI 命名。

const FALLBACK = {
  business: '',
  sceneLabel: '',
  memberUnit: '',
  deptUnit: '',
  rankUnit: '',
  growthTitle: '',
  rankTitle: '',
  activeTitle: '活跃对象',
  warningTitle: '预警',
  seriesName: '活跃数',
  kpiMember: '成员总数',
  emptyHint: '当前场景暂无该指标'
}

// 用实体的叫法判业务域，比按场景 id 字符串匹配更稳：
// 同一张配置表换 key 名时，只要实体含义没变，口径仍然成立。
//
// 两个来源都要看：/scene/model 只下发 metrics/rules/terminology，不含 entityTypes，
// 早先只读 entityTypes，于是三业务域全部落到中性兜底——大屏标题一律「当前场景暂无该指标」。
// terminology 的键就是实体 key（student / employee / patient 等），与 entityTypes 同源，
// 因此以它为主，entityTypes 保留给能拿到完整模型的调用方。
function detectBusiness(entities, terminology) {
  const parts = []
  if (Array.isArray(entities)) {
    for (const e of entities) parts.push(e?.key, e?.graphLabel, e?.label)
  }
  if (terminology && typeof terminology === 'object') {
    for (const [k, v] of Object.entries(terminology)) parts.push(k, v)
  }
  const text = parts.filter(Boolean).join(' ').toLowerCase()
  if (!text) return ''
  // 医院与企业的部门都叫 department，先按「患者/医生」这类独有实体分，
  // 分不出来再看员工/项目；都分不出来就保持中性，不猜。
  if (/patient|doctor|clinicdept|患者|医生|就诊/.test(text)) return 'hospital'
  if (/employee|project|员工|项目/.test(text)) return 'enterprise'
  if (/student|course|学生|选课/.test(text)) return 'campus'
  return ''
}

/**
 * 场景口径档案。current/model 都允许缺失，
 * 缺失时只给中性兜底，不写死某个业务域的口径。
 */
export function resolveSceneProfile(current, model) {
  const cur = current || {}
  const mdl = model || {}
  const term = mdl.terminology || {}
  const business = detectBusiness(mdl.entityTypes, term)
  const sceneLabel = cur.name || mdl.name || cur.sceneId || ''
  const noData = '当前场景暂无该指标'

  // 字典只承载展示口径；实体字段（count/deptName/pagerank 等）仍取后端原样返回。
  const dictionary = {
    campus: {
      memberUnit: '人', deptUnit: '人', rankUnit: '人',
      growthTitle: '学生增长趋势', rankTitle: '热门课程排行',
      // 活跃口径按「人」算，预警口径按校园的学业风险算
      activeNoun: '学生', warningTitle: '学业预警',
      seriesName: '入馆人次', kpiMember: '学生总数'
    },
    enterprise: {
      memberUnit: '人', deptUnit: '人', rankUnit: '人',
      growthTitle: '员工增长趋势', rankTitle: '项目热度排行',
      activeNoun: '员工', warningTitle: '离职风险预警',
      seriesName: '在岗人次', kpiMember: '员工总数'
    },
    hospital: {
      memberUnit: '人', deptUnit: '人', rankUnit: '人次',
      growthTitle: '患者增长趋势', rankTitle: '医生诊疗排行',
      // 医院的「活跃」是出勤的医护，不是患者；患者侧的指标是就诊与高危预警
      activeNoun: '医护', warningTitle: '高危患者预警',
      seriesName: '就诊人次', kpiMember: '患者总数'
    }
  }

  // 术语表优先级高于内置映射：场景配置改了叫法，文案跟着改。
  const personTerm = business === 'campus' ? term.student : business === 'enterprise' ? term.employee : term.patient
  const deptTerm = term.dept || term.department
  const rankTerm = business === 'campus' ? term.course : business === 'enterprise' ? term.project : term.doctor
  /* 活跃口径的「谁」：企业是员工、校园是学生、医院是出勤的医护。
   * 医院不能复用 personTerm（那是患者）——把患者当「活跃对象」会让大屏读成
   * 「今天来了多少病人」，与排班/出勤的实际口径相反；也不能直接取 doctor，
   * 那会把整个医护团队收窄成医生一个人。优先场景给的医护术语，没配就用「医护」。 */
  const activeNoun = business === 'hospital'
    ? term.staff || term.nurse || term.medic || ''
    : personTerm || ''
  const pat = dictionary[business] || {}

  return {
    ...FALLBACK,
    business,
    sceneLabel,
    memberUnit: personTerm ? '人' : pat.memberUnit,
    deptUnit: deptTerm ? '人' : pat.deptUnit,
    rankUnit: rankTerm && business === 'hospital' ? '人次' : pat.rankUnit,
    growthTitle: pat.growthTitle || FALLBACK.growthTitle,
    rankTitle: pat.rankTitle || FALLBACK.rankTitle,
    // 「今日活跃<名词>」：名词来自场景术语表，取不到就用内置口径
    activeTitle: '今日活跃' + (activeNoun || pat.activeNoun || '对象'),
    warningTitle: pat.warningTitle || FALLBACK.warningTitle,
    seriesName: pat.seriesName || FALLBACK.seriesName,
    kpiMember: personTerm || pat.kpiMember || FALLBACK.kpiMember,
    emptyHint: noData
  }
}

/**
 * 设置页画像权重文案。
 * 优先取 sceneApi.model 的 metrics[{key,label,weight}]，按权重从大到小拼；
 * 没有可用指标时只给中性说明，不把校园的五项权重当通用事实。
 */
export function resolveWeightHint(model, sceneName) {
  const metrics = model?.metrics
  if (!Array.isArray(metrics)) return ''
  const items = metrics
    .filter((m) => Number.isFinite(Number(m?.weight)) && Number(m.weight) > 0)
    .map((m) => ({ label: m.label || m.key || '未命名指标', weight: Number(m.weight) }))
    .sort((a, b) => b.weight - a.weight)
  if (!items.length) return ''
  const sum = items.reduce((acc, item) => acc + item.weight, 0)
  const expr = items.map((i) => i.weight.toFixed(2) + '×' + i.label).join(' + ')
  const scene = sceneName ? sceneName + '的' : ''
  return scene + '画像分 = ' + expr + '，权重合计 ' + sum.toFixed(2) + '。画像分构成随场景配置变化，此处展示当前场景口径。'
}

/**
 * KPI 构造：标签取当前场景口径，数值取后端原样字段。
 *
 * 三个字段名是后端 ScreenOverviewVO 的固定出参（studentTotal / activeToday / warningToday），
 * 换的是它们在界面上的叫法，不是换数据：企业读「员工总数 / 今日活跃员工 / 离职风险预警」，
 * 医院读「患者总数 / 今日活跃医护 / 高危患者预警」。
 *
 * 缺失的字段给「当前场景暂无该指标」，不摆一排 0——0 会被读成「今天确实没人来」。
 */
export function buildSceneKpis(kpi, profile, format) {
  const p = profile || {}
  const fmt = typeof format === 'function' ? format : (v) => v
  const has = (v) => v !== null && v !== undefined && v !== ''
  const value = (v) => (has(v) ? fmt(v) : p.emptyHint || '当前场景暂无该指标')
  return [
    /* 标签只给业务叫法，不加口径后缀。
     *
     * 口径标注由调用方按 sources.memberTotalSource 动态加：这里写死会让
     * 「档案」在档案口径下出现两次（一次这里、一次 ScreenView），
     * 而图口径下又会错标成档案。来源是运行期数据，标注也必须跟着运行期走。 */
    { label: p.kpiMember || '成员总数', value: value(kpi?.studentTotal) },
    { label: p.activeTitle || '活跃对象', value: value(kpi?.activeToday) },
    { label: p.warningTitle || '预警', value: value(kpi?.warningToday) }
  ]
}

/* —— AI 助手与评分权重的场景口径 —— */

/* 三个业务域各自的措辞模板。
 * 术语表能给出叫法时优先用术语表（配置改了叫法，文案跟着改）；
 * 术语表没给就用这里的兜底，不再退回校园口径——
 * 医院场景里问「各学院学生人数分布」，读者只会以为数据串了场景。 */
const AI_NOUNS = {
  campus: {
    person: ['student', '学生'],
    dept: ['dept', 'department', '院系'],
    rank: ['course', '课程'],
    score: ['potentialScore', '潜力分'],
    gpa: ['gpa', '平均绩点'],
    warning: ['warning', '预警'],
    scope: '本校',
    portrait: '画像'
  },
  enterprise: {
    person: ['employee', '员工'],
    dept: ['department', 'dept', '部门'],
    rank: ['project', '项目'],
    score: ['talent', '人才'],
    gpa: null,
    warning: ['attrition', '人员流失'],
    scope: '本单位',
    portrait: '档案'
  },
  hospital: {
    person: ['patient', '患者'],
    dept: ['department', 'dept', '科室'],
    rank: ['doctor', '医生'],
    score: ['patient', '患者'],
    gpa: null,
    warning: ['warning', '预警'],
    scope: '本院',
    portrait: '排班'
  }
}

/* 取不到场景时的中性措辞：不含任何业务域专属名词。 */
const AI_NEUTRAL = {
  person: '成员',
  dept: '部门',
  rank: '对象',
  score: '综合评分',
  gpa: '',
  warning: '预警',
  scope: '本机构',
  portrait: '档案'
}

/* 术语表取值：[键, 兜底]。键取不到就用兜底。 */
function termValue(term, spec) {
  if (!spec) return ''
  const pair = Array.isArray(spec) ? spec : [spec, '']
  const key = pair[0]
  if (key) {
    const hit = term?.[key]
    if (hit) return String(hit)
  }
  return pair[1] || ''
}

/** 当前业务域：实体清单与术语表都能判，判不出就是空串（中性）。 */
export function resolveSceneBusiness(current, model) {
  return detectBusiness(current?.entityTypes, model?.terminology || {})
}

/* 各业务域的示例问句模板。四条分别覆盖：分布、排行、规则命中、维度分布。 */
function buildSuggestions(business, n) {
  if (business === 'campus') {
    return [
      `各${n.dept}${n.person}人数分布`,
      `${n.score}前 10 的${n.person}`,
      `本月${n.warning}数量按规则分布`,
      n.gpa ? `各${n.rank}${n.gpa}分布` : `各${n.rank}人数分布`
    ]
  }
  if (business === 'enterprise') {
    return [
      `各${n.dept}${n.person}人数分布`,
      `${n.score}前 10 的${n.person}`,
      `本月${n.warning}数量按规则分布`,
      `各${n.rank}参与人数分布`
    ]
  }
  if (business === 'hospital') {
    return [
      `各${n.dept}${n.person}人数分布`,
      `${n.score}前 10 的${n.person}`,
      `本月${n.warning}数量按规则分布`,
      `各${n.rank}接诊量分布`
    ]
  }
  return [
    `${n.person}人数分布`,
    `${n.score}前 10 的${n.person}`,
    `本月${n.warning}数量按规则分布`,
    '本月规则命中数量分布'
  ]
}

/**
 * AI 助手的场景口径：示例问句、输入占位、报告叫法与页脚说明。
 *
 * 为什么放在共享工具里：AI 助手在学生端、企业端、医院端是同一个组件，
 * 口径若各页各写一份，改一处必漏另一处。
 */
export function resolveAiCopy(current, model) {
  const cur = current || {}
  const mdl = model || {}
  const term = mdl.terminology || {}
  const business = resolveSceneBusiness(cur, mdl)
  const spec = AI_NOUNS[business] || AI_NEUTRAL
  const person = termValue(term, spec.person) || AI_NEUTRAL.person
  const dept = termValue(term, spec.dept) || AI_NEUTRAL.dept
  const rank = termValue(term, spec.rank) || AI_NEUTRAL.rank
  const warning = termValue(term, spec.warning) || AI_NEUTRAL.warning
  const gpa = termValue(term, spec.gpa)
  const scope = spec.scope || AI_NEUTRAL.scope
  /* 报告叫法按业务域给：校园「画像报告」、企业「档案报告」、医院「患者报告」。
   * 不取 ui.persona.me——那是页面名（医院叫「我的排班」），报告讲的是评分对象，不是排班。 */
  const portrait = spec.portrait || AI_NEUTRAL.portrait

  /* 综合分的叫法：校园是「潜力分」，企业与医院用各自实体的综合分说法。 */
  let score
  if (business === 'campus') score = termValue(term, spec.score)
  else if (business === 'enterprise') score = '综合' + (termValue(term, spec.score) || '人才') + '分'
  else if (business === 'hospital') score = '综合分'
  else score = AI_NEUTRAL.score
  if (!score) score = AI_NEUTRAL.score

  const nouns = { person, dept, rank, warning, gpa, score }
  const suggestions = buildSuggestions(business, nouns)
  const portraitLabel = portrait + '报告'

  return {
    business,
    person,
    dept,
    rank,
    score,
    gpaLabel: gpa,
    scope,
    portrait,
    portraitLabel,
    suggestions,
    queryPlaceholder: '例如：' + suggestions[0],
    /* 页脚能力说明：推理位置与数据边界跟着场景走，不写死「本校」。 */
    footNote:
      '只读查询，仅开放统计视图；推理在' + scope + '服务器完成，数据不出' + scope +
      '；单次请求 30 秒未完成会自动降级。'
  }
}

/**
 * 场景评分构成：按场景配置的指标生成，每个综合分一组。
 *
 * 分组依据是派生指标的 inputs——它列出的就是这一组评分项，
 * 这也是后端校验权重自洽时用的分组口径。
 */
export function resolveSceneWeightGroups(model) {
  const metrics = Array.isArray(model?.metrics) ? model.metrics : []
  if (!metrics.length) return []
  const byKey = new Map()
  for (const m of metrics) byKey.set(String(m?.key || ''), m)

  const groups = []
  for (const m of metrics) {
    if (!m?.derived) continue
    const inputs = Array.isArray(m.inputs) ? m.inputs : []
    const items = inputs
      .map((k) => byKey.get(String(k)))
      .filter(Boolean)
      .map((x) => ({ key: x.key, label: x.label || x.key, weight: Number(x.weight) || 0 }))
    if (!items.length) continue
    const sum = items.reduce((a, b) => a + b.weight, 0)
    groups.push({
      key: String(m.key || ''),
      label: m.label || m.key || '评分项',
      items,
      sum,
      sumOk: Math.abs(sum - 1) < 0.001
    })
  }
  if (groups.length) return groups

  /* 没有派生综合分时退回「有权重的指标」一组，不编造分组。 */
  const items = metrics
    .filter((m) => Number(m?.weight) > 0)
    .map((x) => ({ key: x.key, label: x.label || x.key, weight: Number(x.weight) || 0 }))
  if (!items.length) return []
  const sum = items.reduce((a, b) => a + b.weight, 0)
  return [{ key: 'metrics', label: '评分项', items, sum, sumOk: Math.abs(sum - 1) < 0.001 }]
}

