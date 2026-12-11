// 图谱节点属性名的中文显示。
//
// 为什么需要它：后端属性名是英文业务键（collabCount、performanceScore、
// adherenceRate……），共 90 多个，分布在 6 个场景配置里。图谱详情面板直接
// 遍历 props 打印原始 key，页面上就出现一排英文变量名，看起来像没做完。
//
// 为什么放一个共用模块：三个场景的图谱页（student / enterprise / hospital）
// 各自维护一份映射必然漂移——校园页补了 gpa，企业页补了 performanceScore，
// 医院页又漏了 adherenceRate。集中一处，新增场景属性只改一个文件。
//
// 取值来源：config/engine/scenes/*.json 里各 entityTypes[].attributes 的全集。
// 未收录的 key 原样显示（宁可显示英文，也不要显示一个编造的中文）。

export const PROP_LABEL = {
  // ---- 通用 ----
  name: '名称',
  id: '编号',
  status: '状态',
  level: '等级',
  weight: '权重',
  score: '得分',
  capacity: '容量',
  budget: '预算',
  fee: '费用',

  // ---- 校园 ----
  deptName: '所属学院',
  majorName: '专业',
  className: '班级',
  grade: '年级',
  gpa: '绩点',
  attendRate: '出勤率',
  consumeAvg7d: '近7日消费',
  borrowCount30d: '近30日借阅',
  pagerank: '影响力',
  studentCount: '选课人数',
  credit: '学分',
  difficulty: '难度',
  memberCount: '成员数',
  potential: '潜力分',

  // ---- 企业 ----
  collabCount: '协作次数',
  projectCount: '参与项目数',
  performanceScore: '绩效分',
  tenureMonths: '司龄（月）',
  avgTenure: '平均司龄',
  overtimeHours: '加班时长',
  headcount: '人数',
  roleHeadcount: '岗位人数',
  seatUsage: '工位使用率',
  completionRate: '完成率',
  durationDays: '工期（天）',
  budgetUtilization: '预算使用率',
  overBudget: '是否超预算',

  // ---- 医院 ----
  ageYears: '年龄',
  riskLevel: '风险等级',
  adherenceRate: '依从率',
  caseCount: '病例数',
  visitCount: '接诊量',
  bedCount: '床位数',
  occupancyRate: '床位使用率',
  staffCount: '医护人数',
  specialtyLevel: '专科等级',
  shiftCount: '排班次数',
  onCallDays: '值班天数',
  dutyHours: '值班时长',
  avgSatisfaction: '平均满意度',
  durationMin: '时长（分钟）',
  costAmount: '费用',
  totalAmount: '总金额',
  itemCount: '项目数',
  isAntibiotic: '是否抗生素',
  isEmergency: '是否急诊',

  // ---- 接单 / 跑腿 / 位置 ----
  acceptCount: '接单数',
  publishCount: '发布数',
  finishCount: '完成数',
  cancelCount: '取消数',
  urgeLevel: '催单程度',
  demandIndex: '需求指数',
  supplyGap: '供需缺口',
  punctual: '是否准时',
  ratingScore: '评分',
  runnerRatingScore: '跑腿员评分',
  avgRatingGiven: '平均给出评分',
  attitude: '态度',
  stars: '星级',
  distanceKm: '距离（公里）',
  costSeconds: '耗时（秒）',
  slaSeconds: '承诺时限（秒）',
  overdueSeconds: '超时（秒）',
  onTimeRate: '准时率',
  guaranteeCount: '担保次数',
  trustScore: '信任分',
  intimacy: '亲密度',
  acceptAt: '接单时间',
  publishAt: '发布时间',
  pickupAt: '取件时间',
  deliverAt: '送达时间',
  confirmAt: '确认时间',
  deliveredAt: '送达时刻',
  promisedAt: '承诺送达时刻',
  lat: '纬度',
  lng: '经度',
  centerLat: '中心纬度',
  centerLng: '中心经度',
  speedMps: '速度（米/秒）',
  pathLengthM: '路径长度（米）',
  straightDistanceM: '直线距离（米）',
  radiusM: '半径（米）',
  fixAccuracyM: '定位精度（米）',
  lastFixAt: '最近定位时刻',
  reportGapSeconds: '上报间隔（秒）',
  onlineMinutes: '在线时长（分钟）',
  batteryPct: '电量',
  congestion: '拥堵程度'
}

/** 属性名 → 中文标签；未收录的 key 原样返回，不编造中文。 */
export function propLabel(key) {
  return PROP_LABEL[key] || key
}
