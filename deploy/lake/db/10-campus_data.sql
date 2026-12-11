-- =====================================================================
-- 个人关系智能引擎 · 数据底座建表脚本（T4b 湖仓数据工程师）
-- 依据：docs/数据库设计.md §4 campus_data（唯一权威）+ §3.2~3.4 student_portrait 等
-- 幂等：全部 IF NOT EXISTS，可重复执行
-- 用法：mysql -uroot -p < 10-campus_data.sql
-- =====================================================================

CREATE DATABASE IF NOT EXISTS campus_data DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS campus_user DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE campus_data;

-- ---------------------------------------------------------------- 维度表
CREATE TABLE IF NOT EXISTS dept (
  dept_id       INT          NOT NULL COMMENT '院系 ID',
  dept_name     VARCHAR(64)  NOT NULL,
  dept_code     VARCHAR(16)  NOT NULL,
  college_type  VARCHAR(16)  NOT NULL COMMENT '工科/理科/文科/经管/艺术',
  PRIMARY KEY (dept_id),
  UNIQUE KEY uk_code (dept_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='院系维度';

CREATE TABLE IF NOT EXISTS major (
  major_id    INT         NOT NULL,
  major_name  VARCHAR(64) NOT NULL,
  dept_id     INT         NOT NULL,
  major_code  VARCHAR(16) NOT NULL,
  PRIMARY KEY (major_id),
  KEY idx_dept (dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='专业维度';

-- ---------------------------------------------------------------- ODS 源表（CDC 源）
CREATE TABLE IF NOT EXISTS ods_student (
  student_id  BIGINT       NOT NULL COMMENT '学号',
  name        VARCHAR(32)  NOT NULL,
  gender      TINYINT      NOT NULL COMMENT '1男 2女',
  dept_id     INT          NOT NULL,
  major_id    INT          NOT NULL,
  class_id    INT          NOT NULL,
  grade       SMALLINT     NOT NULL COMMENT '年级=入学年',
  enroll_year SMALLINT     NOT NULL,
  created_at  DATETIME     NOT NULL,
  PRIMARY KEY (student_id),
  KEY idx_dept (dept_id),
  KEY idx_class (class_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 学生源表（CDC 源）';

CREATE TABLE IF NOT EXISTS ods_score (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  student_id  BIGINT       NOT NULL,
  course_id   BIGINT       NOT NULL,
  course_name VARCHAR(128) NOT NULL,
  teacher_id  BIGINT       NOT NULL COMMENT '授课教师（教师数据范围依据）',
  term        VARCHAR(16)  NOT NULL COMMENT '学期 2024-2025-1',
  score       DECIMAL(5,2) NOT NULL,
  credit      DECIMAL(3,1) NOT NULL,
  is_fail     TINYINT      NOT NULL COMMENT 'score<60',
  created_at  DATETIME     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stu_course_term (student_id, course_id, term),
  KEY idx_course (course_id),
  KEY idx_teacher (teacher_id),
  KEY idx_term (term)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 成绩';

CREATE TABLE IF NOT EXISTS ods_consume (
  id            BIGINT        NOT NULL AUTO_INCREMENT,
  student_id    BIGINT        NOT NULL,
  amount        DECIMAL(10,2) NOT NULL,
  merchant      VARCHAR(64)   NOT NULL,
  merchant_type VARCHAR(32)   NOT NULL COMMENT 'CANTEEN/SUPERMARKET/PRINT/OTHER',
  consume_at    DATETIME      NOT NULL,
  created_at    DATETIME      NOT NULL,
  PRIMARY KEY (id),
  KEY idx_student_time (student_id, consume_at),
  KEY idx_consume_at (consume_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 消费（CDC 源）';

CREATE TABLE IF NOT EXISTS ods_borrow (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  student_id  BIGINT       NOT NULL,
  book_id     BIGINT       NOT NULL,
  book_name   VARCHAR(128) NOT NULL,
  category    VARCHAR(32)  NOT NULL,
  borrow_at   DATETIME     NOT NULL,
  return_at   DATETIME     NULL,
  created_at  DATETIME     NOT NULL,
  PRIMARY KEY (id),
  KEY idx_student_time (student_id, borrow_at),
  KEY idx_category (category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 借阅（CDC 源）';

CREATE TABLE IF NOT EXISTS ods_lib_gate (
  id          BIGINT   NOT NULL AUTO_INCREMENT,
  student_id  BIGINT   NOT NULL,
  gate_at     DATETIME NOT NULL,
  PRIMARY KEY (id),
  KEY idx_gate_at (gate_at),
  KEY idx_student (student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 图书馆入馆（CDC 源）';

CREATE TABLE IF NOT EXISTS ods_course (
  course_id   BIGINT       NOT NULL,
  course_name VARCHAR(128) NOT NULL,
  dept_id     INT          NOT NULL,
  credit      DECIMAL(3,1) NOT NULL,
  course_type VARCHAR(16)  NOT NULL COMMENT '必修/选修/公选',
  term        VARCHAR(16)  NOT NULL,
  teacher_id  BIGINT       NOT NULL,
  capacity    INT          NOT NULL,
  enrolled    INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (course_id),
  KEY idx_teacher (teacher_id),
  KEY idx_term (term)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 课程';

CREATE TABLE IF NOT EXISTS ods_course_selection (
  id          BIGINT      NOT NULL AUTO_INCREMENT,
  student_id  BIGINT      NOT NULL,
  course_id   BIGINT      NOT NULL,
  term        VARCHAR(16) NOT NULL,
  select_at   DATETIME    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stu_course_term (student_id, course_id, term),
  KEY idx_course (course_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 选课';

CREATE TABLE IF NOT EXISTS ods_club (
  club_id      BIGINT      NOT NULL,
  club_name    VARCHAR(64) NOT NULL,
  category     VARCHAR(32) NOT NULL COMMENT '学术/体育/文艺/公益/科技',
  dept_id      INT         NOT NULL,
  founded_at   DATE        NULL,
  member_count INT         NOT NULL DEFAULT 0,
  PRIMARY KEY (club_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 社团';

CREATE TABLE IF NOT EXISTS ods_club_member (
  id         BIGINT      NOT NULL AUTO_INCREMENT,
  club_id    BIGINT      NOT NULL,
  student_id BIGINT      NOT NULL,
  role       VARCHAR(16) NOT NULL COMMENT 'MEMBER/LEADER',
  join_at    DATE        NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_club_student (club_id, student_id),
  KEY idx_student (student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 社团成员';

CREATE TABLE IF NOT EXISTS ods_dorm (
  dorm_id  BIGINT      NOT NULL,
  building VARCHAR(32) NOT NULL,
  room     VARCHAR(16) NOT NULL,
  capacity TINYINT     NOT NULL,
  gender   TINYINT     NOT NULL COMMENT '1男 2女',
  PRIMARY KEY (dorm_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 宿舍';

CREATE TABLE IF NOT EXISTS ods_dorm_assign (
  id         BIGINT NOT NULL AUTO_INCREMENT,
  student_id BIGINT NOT NULL,
  dorm_id    BIGINT NOT NULL,
  since      DATE   NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_student (student_id),
  KEY idx_dorm (dorm_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 宿舍分配';

CREATE TABLE IF NOT EXISTS ods_honor (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  student_id BIGINT       NOT NULL,
  honor_name VARCHAR(128) NOT NULL,
  level      VARCHAR(16)  NOT NULL COMMENT 'NATIONAL/PROVINCE/SCHOOL',
  awarded_at DATE         NULL,
  PRIMARY KEY (id),
  KEY idx_student (student_id),
  KEY idx_level (level)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ODS 竞赛荣誉';

-- ---------------------------------------------------------------- 湖仓作业元数据（Q-E3 失败恢复）
CREATE TABLE IF NOT EXISTS lake_job (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  job_name    VARCHAR(64)  NOT NULL,
  job_type    VARCHAR(16)  NOT NULL COMMENT 'SPARK/FLINK/DATAX',
  biz_date    DATE         NOT NULL,
  status      VARCHAR(16)  NOT NULL COMMENT 'RUNNING/SUCCESS/FAILED',
  start_at    DATETIME     NULL,
  end_at      DATETIME     NULL,
  duration_ms INT          NULL,
  input_rows  BIGINT       NULL,
  output_rows BIGINT       NULL,
  error       VARCHAR(1000) NULL,
  retry_count TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_job_date (job_name, biz_date),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='湖仓作业元数据';

CREATE TABLE IF NOT EXISTS data_quality_report (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  biz_date   DATE         NOT NULL,
  check_code VARCHAR(16)  NOT NULL,
  check_name VARCHAR(128) NOT NULL,
  passed     TINYINT      NOT NULL,
  actual     VARCHAR(255) NULL,
  expected   VARCHAR(255) NULL,
  created_at DATETIME     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_date_code (biz_date, check_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据质量报告（8 项校验）';

CREATE TABLE IF NOT EXISTS data_generate_task (
  id            BIGINT      NOT NULL AUTO_INCREMENT,
  task_id       VARCHAR(64) NOT NULL,
  seed          BIGINT      NOT NULL,
  scenario      VARCHAR(16) NOT NULL,
  student_total INT         NOT NULL,
  status        VARCHAR(16) NOT NULL,
  progress      TINYINT     NOT NULL DEFAULT 0,
  started_at    DATETIME    NULL,
  finished_at   DATETIME    NULL,
  error         VARCHAR(500) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模拟数据生成任务';

-- =====================================================================
-- campus_user：下游依赖的最小表（班级/教师/学生/画像宽表/标签明细）
-- =====================================================================
USE campus_user;

CREATE TABLE IF NOT EXISTS class_info (
  class_id      INT          NOT NULL,
  class_name    VARCHAR(64)  NOT NULL,
  dept_id       INT          NOT NULL,
  grade         SMALLINT     NOT NULL,
  counselor_id  BIGINT       NOT NULL COMMENT '辅导员-班级绑定（Q-C2 数据范围核心）',
  student_count INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (class_id),
  KEY idx_counselor (counselor_id),
  KEY idx_dept (dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='班级维度（辅导员数据范围依据）';

CREATE TABLE IF NOT EXISTS teacher_info (
  teacher_id BIGINT       NOT NULL,
  name       VARCHAR(32)  NOT NULL,
  dept_id    INT          NOT NULL,
  dept_name  VARCHAR(64)  NULL,
  title      VARCHAR(32)  NULL,
  email      VARCHAR(64)  NULL,
  avatar_url VARCHAR(255) NULL,
  created_at DATETIME     NULL,
  PRIMARY KEY (teacher_id),
  KEY idx_dept (dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='教师信息';

CREATE TABLE IF NOT EXISTS student_info (
  student_id  BIGINT       NOT NULL,
  name        VARCHAR(32)  NOT NULL,
  gender      TINYINT      NOT NULL,
  dept_id     INT          NOT NULL,
  dept_name   VARCHAR(64)  NULL COMMENT '冗余（禁跨库 JOIN）',
  major_id    INT          NOT NULL,
  major_name  VARCHAR(64)  NULL COMMENT '冗余',
  class_id    INT          NOT NULL,
  class_name  VARCHAR(64)  NULL COMMENT '冗余',
  grade       SMALLINT     NOT NULL,
  enroll_year SMALLINT     NOT NULL,
  created_at  DATETIME     NOT NULL,
  PRIMARY KEY (student_id),
  KEY idx_dept (dept_id),
  KEY idx_class (class_id),
  KEY idx_grade_activity (grade),
  KEY idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学生信息（含冗余维度名）';

CREATE TABLE IF NOT EXISTS student_portrait (
  student_id               BIGINT       NOT NULL,
  interest_tags            VARCHAR(255) NULL COMMENT '逗号分隔 Top5 标签名',
  activity_level           VARCHAR(16)  NULL COMMENT 'VERY_HIGH/HIGH/MEDIUM/LOW/VERY_LOW',
  potential_score          DECIMAL(5,2) NULL COMMENT '0-100，权重见 ADR-08',
  score_component          DECIMAL(5,2) NULL,
  borrow_component         DECIMAL(5,2) NULL,
  course_breadth_component DECIMAL(5,2) NULL,
  club_component           DECIMAL(5,2) NULL,
  honor_component          DECIMAL(5,2) NULL,
  community_label          VARCHAR(64)  NULL COMMENT 'GraphX 标签传播结果',
  fail_course_count        INT          NOT NULL DEFAULT 0,
  gpa                      DECIMAL(4,2) NULL,
  consume_avg_30d          DECIMAL(10,2) NULL,
  borrow_count_90d         INT          NOT NULL DEFAULT 0,
  lib_gate_count_30d       INT          NOT NULL DEFAULT 0,
  login_count_30d          INT          NOT NULL DEFAULT 0,
  activity_raw             DECIMAL(5,4) NULL,
  data_as_of               DATETIME     NULL COMMENT '数据截止时间（ADR-09 前端展示）',
  algo_version             VARCHAR(16)  NOT NULL DEFAULT 'v1',
  updated_at               DATETIME     NOT NULL,
  PRIMARY KEY (student_id),
  KEY idx_activity (activity_level),
  KEY idx_potential (potential_score),
  KEY idx_community (community_label)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='画像宽表（Spark 回写）';

CREATE TABLE IF NOT EXISTS portrait_tag (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  student_id BIGINT       NOT NULL,
  tag_code   VARCHAR(32)  NOT NULL,
  tag_name   VARCHAR(32)  NOT NULL,
  weight     DECIMAL(5,4) NULL,
  data_as_of DATETIME     NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_student_tag (student_id, tag_code),
  KEY idx_tag (tag_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='画像标签明细';