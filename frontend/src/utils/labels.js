/**
 * 图表与表格里的字段中文名。
 *
 * 为什么需要这一层：后端返回的行数统计键名是数据库表名（ods_consume 等），
 * 直接丢给 ECharts 图例，用户看到的就是一串下划线英文表名。
 * 表名是存储实现细节，不该出现在界面上。
 *
 * 这份映射与后端 DictService 的表注释保持一致；
 * 后端改表名时这里也要改，两边不一致会在界面上露出原始键名（见 labelOf 的兜底）。
 */

/** 数仓源表的中文名。键是后端 odsRowCounts 返回的原始键名。 */
const TABLE_LABELS = {
  ods_student: '学生基本信息',
  ods_score: '成绩流水',
  ods_course: '课程信息',
  ods_course_selection: '选课记录',
  ods_consume: '消费流水',
  ods_borrow: '借阅流水',
  ods_lib_gate: '图书馆入馆记录',
  ods_club_member: '社团成员',
  ods_honor: '竞赛荣誉',
  student_portrait: '学生画像宽表',
  student_info: '学生基本信息',
};

/** 消费类型的中文名。 */
const MERCHANT_LABELS = {
  canteen: '食堂',
  market: '超市',
  print: '打印店',
  laundry: '洗衣房',
  bookshop: '书店',
  other: '其他',
};

/**
 * 取中文名。找不到时返回原键名，并把下划线换成空格——
 * 宁可显示「ods foo」也不静默显示空字符串：
 * 空图例会让用户以为图表坏了，露出原名至少能看出是哪个字段没配中文。
 */
export function labelOf(key) {
  if (key === null || key === undefined || key === '') return '';
  const text = String(key);
  return TABLE_LABELS[text] || MERCHANT_LABELS[text] || text.replace(/_/g, ' ');
}

/** 是否已知中文名（用于在界面上区分「配置齐全」与「透出原名」）。 */
export function hasLabel(key) {
  const text = String(key ?? '');
  return Boolean(TABLE_LABELS[text] || MERCHANT_LABELS[text]);
}
