-- 本地自检用 H2 建表（仅 campus_data；MySQL 语法子集，供 application-h2selfcheck.yml）
CREATE TABLE IF NOT EXISTS dept (
  dept_id INT PRIMARY KEY,
  dept_name VARCHAR(64) NOT NULL,
  dept_code VARCHAR(16),
  college_type VARCHAR(16)
);

CREATE TABLE IF NOT EXISTS major (
  major_id INT PRIMARY KEY,
  major_name VARCHAR(64) NOT NULL,
  dept_id INT,
  major_code VARCHAR(16)
);

CREATE TABLE IF NOT EXISTS ods_student (
  student_id BIGINT PRIMARY KEY,
  name VARCHAR(50) NOT NULL,
  gender TINYINT,
  dept_id INT NOT NULL,
  major_id INT,
  class_id INT,
  grade SMALLINT,
  enroll_year SMALLINT,
  created_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ods_course (
  course_id BIGINT PRIMARY KEY,
  course_name VARCHAR(128) NOT NULL,
  dept_id INT,
  credit DECIMAL(3,1),
  course_type VARCHAR(16),
  term VARCHAR(16),
  teacher_id BIGINT,
  capacity INT,
  enrolled INT
);

CREATE TABLE IF NOT EXISTS ods_club (
  club_id BIGINT PRIMARY KEY,
  club_name VARCHAR(64) NOT NULL,
  category VARCHAR(32),
  dept_id INT,
  founded_at DATE,
  member_count INT
);

CREATE TABLE IF NOT EXISTS ods_consume (
  id BIGINT PRIMARY KEY,
  student_id BIGINT NOT NULL,
  amount DECIMAL(10,2),
  merchant VARCHAR(64),
  merchant_type VARCHAR(32),
  consume_at TIMESTAMP,
  created_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ods_borrow (
  id BIGINT PRIMARY KEY,
  student_id BIGINT NOT NULL,
  book_id BIGINT,
  book_name VARCHAR(128),
  category VARCHAR(32),
  borrow_at TIMESTAMP,
  return_at TIMESTAMP,
  created_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ods_score (
  id BIGINT PRIMARY KEY,
  student_id BIGINT NOT NULL,
  course_id BIGINT,
  course_name VARCHAR(128),
  teacher_id BIGINT,
  term VARCHAR(16),
  score DECIMAL(5,2),
  credit DECIMAL(3,1),
  is_fail TINYINT,
  created_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ods_lib_gate (
  id BIGINT PRIMARY KEY,
  student_id BIGINT NOT NULL,
  gate_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ods_club_member (
  id BIGINT PRIMARY KEY,
  club_id BIGINT,
  student_id BIGINT,
  role VARCHAR(16),
  join_at DATE
);

CREATE TABLE IF NOT EXISTS ods_dorm (
  dorm_id BIGINT PRIMARY KEY,
  building VARCHAR(32),
  room VARCHAR(16),
  capacity TINYINT,
  gender TINYINT
);

CREATE TABLE IF NOT EXISTS ods_dorm_assign (
  id BIGINT PRIMARY KEY,
  student_id BIGINT,
  dorm_id BIGINT,
  since DATE
);

CREATE TABLE IF NOT EXISTS ods_honor (
  id BIGINT PRIMARY KEY,
  student_id BIGINT,
  honor_name VARCHAR(128),
  level VARCHAR(16),
  awarded_at DATE
);

CREATE TABLE IF NOT EXISTS ods_course_selection (
  id BIGINT PRIMARY KEY,
  student_id BIGINT,
  course_id BIGINT,
  term VARCHAR(16),
  select_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS lake_job (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  job_name VARCHAR(64) NOT NULL,
  job_type VARCHAR(16) NOT NULL,
  biz_date DATE NOT NULL,
  status VARCHAR(16) NOT NULL,
  start_at TIMESTAMP,
  end_at TIMESTAMP,
  duration_ms INT,
  input_rows BIGINT,
  output_rows BIGINT,
  error VARCHAR(1000),
  retry_count TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS data_quality_report (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  biz_date DATE NOT NULL,
  check_code VARCHAR(16) NOT NULL,
  check_name VARCHAR(128) NOT NULL,
  passed TINYINT NOT NULL,
  actual VARCHAR(255),
  expected VARCHAR(255),
  created_at TIMESTAMP
);
