-- T4a 本地自检用 H2 建表（仅 campus_user，MySQL 语法子集，供 application-h2selfcheck.yml）
CREATE TABLE IF NOT EXISTS student_info (
  student_id BIGINT PRIMARY KEY,
  name VARCHAR(50) NOT NULL,
  gender TINYINT,
  dept_id BIGINT NOT NULL,
  dept_name VARCHAR(64) NOT NULL,
  major_id BIGINT,
  major_name VARCHAR(64),
  grade SMALLINT NOT NULL,
  class_id BIGINT,
  class_name VARCHAR(64),
  enroll_year SMALLINT,
  phone VARCHAR(20),
  email VARCHAR(64),
  avatar_url VARCHAR(255),
  signature VARCHAR(200),
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS student_portrait (
  student_id BIGINT PRIMARY KEY,
  interest_tags VARCHAR(255),
  activity_level VARCHAR(16),
  potential_score DECIMAL(5,2),
  score_component DECIMAL(5,2),
  borrow_component DECIMAL(5,2),
  course_breadth_component DECIMAL(5,2),
  club_component DECIMAL(5,2),
  honor_component DECIMAL(5,2),
  community_label VARCHAR(64),
  fail_course_count INT DEFAULT 0,
  gpa DECIMAL(4,2),
  consume_avg30d DECIMAL(10,2),
  borrow_count90d INT DEFAULT 0,
  lib_gate_count30d INT DEFAULT 0,
  login_count30d INT DEFAULT 0,
  activity_raw DECIMAL(5,4),
  data_as_of TIMESTAMP,
  algo_version VARCHAR(16) DEFAULT 'v1',
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS portrait_tag (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  student_id BIGINT NOT NULL,
  tag_code VARCHAR(32) NOT NULL,
  tag_name VARCHAR(32),
  -- 可空：展示名已改由场景配置提供（第十六轮 t34），本列只保留历史值供追溯。
  -- 不删列是因为要动 6 个文件且不可回滚，而该列本就无写入方、误用风险低；
  -- 去掉 NOT NULL 是为了不给未来的写入方「必须编一个名字」的诱导。
  weight DECIMAL(5,4) DEFAULT 0,
  data_as_of TIMESTAMP,
  CONSTRAINT uk_student_tag UNIQUE (student_id, tag_code)
);

CREATE TABLE IF NOT EXISTS user_profile_ext (
  user_id BIGINT PRIMARY KEY,
  nickname VARCHAR(50),
  theme VARCHAR(32),
  language VARCHAR(16),
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS warning_follow_up (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  warning_id BIGINT,
  student_id BIGINT,
  counselor_id BIGINT,
  remark VARCHAR(500),
  next_follow_at TIMESTAMP,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 演示学生（对应演示账号 20210001，班级 301）
MERGE INTO student_info (student_id, name, gender, dept_id, dept_name, major_name, grade, class_id, class_name, phone, email)
KEY(student_id) VALUES (20210001, '张三', 1, 1, '计算机学院', '软件工程', 2021, 301, '软工2101', '13800001234', 'zhangsan@edu.cn');

-- 第二个学生（跨班 302）：用于验证「辅导员越权查非本班」返回 30002
MERGE INTO student_info (student_id, name, gender, dept_id, dept_name, major_name, grade, class_id, class_name)
KEY(student_id) VALUES (20210002, '李四', 2, 1, '计算机学院', '软件工程', 2021, 302, '软工2102');

MERGE INTO student_portrait (student_id, interest_tags, activity_level, potential_score, score_component,
  borrow_component, course_breadth_component, club_component, honor_component, community_label,
  fail_course_count, gpa, consume_avg30d, borrow_count90d, data_as_of, algo_version)
KEY(student_id) VALUES (20210001, '计算机/编程,科幻小说,科技创新', 'HIGH', 78.40, 82.00, 66.70, 50.00, 80.00, 60.00, '考研党',
  1, 3.42, 23.50, 8, '2026-11-23 02:15:00', 'v1'),
  (20210002, '文学/阅读', 'MEDIUM', 61.20, 70.00, 55.00, 40.00, 60.00, 50.00, '考研党',
  0, 3.10, 18.00, 5, '2026-11-23 02:15:00', 'v1');

MERGE INTO portrait_tag (student_id, tag_code, tag_name, weight, data_as_of) KEY(student_id, tag_code) VALUES
  (20210001, 'BOOKWORM', '书虫型', 0.8231, '2026-11-23 02:15:00'),
  (20210001, 'EXAM_PREP', '考研党', 0.6412, '2026-11-23 02:15:00');