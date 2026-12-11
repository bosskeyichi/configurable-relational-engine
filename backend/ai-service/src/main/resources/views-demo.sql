-- ============================================================================
-- ai-service 只读库演示脚本（PostgreSQL 18 + pgvector；§103 任务1）
-- 内容：8 个 NL2SQL 白名单视图 + 演示数据 + 向量列示例，使 NL2SQL / 画像报告 / 周报在
--       无外部服务时也能被演示与自动化测试覆盖。
-- 生产：deploy/db/03-views-postgres.sql（同 8 个视图，建立在业务实体表上）。
-- 幂等：全部用 ON CONFLICT 表达 upsert（MySQL 的 ON DUPLICATE KEY UPDATE 已移除）。
-- ============================================================================

-- 8 个 NL2SQL 白名单只读视图（PostgreSQL 版本，结构对齐 docs/架构设计.md §7.3）
-- 演示数据用 ON CONFLICT 保证可重复执行；生产由 DBA 按 01-schema 建实体表后建同名视图。
CREATE TABLE IF NOT EXISTS demo_student (
    student_id BIGINT PRIMARY KEY, name VARCHAR(50), dept_name VARCHAR(64), major_name VARCHAR(64),
    class_name VARCHAR(64), grade SMALLINT, interest_tags VARCHAR(255), activity_level VARCHAR(16),
    potential_score NUMERIC(5,2), community_label VARCHAR(64), fail_course_count INT, gpa NUMERIC(4,2),
    consume_avg_30d NUMERIC(10,2), borrow_count_90d INT, data_as_of TIMESTAMP,
    embedding vector(1024)
);
CREATE TABLE IF NOT EXISTS demo_course (
    course_id BIGINT PRIMARY KEY, course_name VARCHAR(128), dept_name VARCHAR(64),
    select_count INT, avg_score NUMERIC(5,2)
);
CREATE TABLE IF NOT EXISTS demo_club (
    club_id BIGINT PRIMARY KEY, club_name VARCHAR(64), category VARCHAR(32),
    member_count INT, activity_count INT
);
CREATE TABLE IF NOT EXISTS demo_dept (
    dept_name VARCHAR(64) PRIMARY KEY, student_count INT, avg_gpa NUMERIC(4,2), fail_rate NUMERIC(5,4)
);
CREATE TABLE IF NOT EXISTS demo_warning_stat (
    biz_date DATE, rule_code VARCHAR(32), warning_count INT, closed_count INT,
    PRIMARY KEY (biz_date, rule_code)
);
CREATE TABLE IF NOT EXISTS demo_consume_daily (
    biz_date DATE, dept_name VARCHAR(64), consume_total NUMERIC(12,2), student_count INT,
    PRIMARY KEY (biz_date, dept_name)
);
CREATE TABLE IF NOT EXISTS demo_borrow_cat (
    category VARCHAR(32) PRIMARY KEY, borrow_count INT, reader_count INT
);
CREATE TABLE IF NOT EXISTS demo_score_stat (
    dept_name VARCHAR(64), course_name VARCHAR(128), avg_score NUMERIC(5,2), pass_rate NUMERIC(5,4),
    PRIMARY KEY (dept_name, course_name)
);

INSERT INTO demo_dept (dept_name, student_count, avg_gpa, fail_rate) VALUES
 ('计算机学院', 3201, 3.21, 0.0620),
 ('软件学院',   2804, 3.28, 0.0540),
 ('电子信息学院', 2103, 3.05, 0.0810)
ON CONFLICT (dept_name) DO UPDATE SET student_count = EXCLUDED.student_count, avg_gpa = EXCLUDED.avg_gpa, fail_rate = EXCLUDED.fail_rate;

INSERT INTO demo_student (student_id, name, dept_name, major_name, class_name, grade, interest_tags,
    activity_level, potential_score, community_label, fail_course_count, gpa, consume_avg_30d, borrow_count_90d,
    data_as_of, embedding) VALUES
 (20210001, '张三', '计算机学院', '软件工程', '软工2101', 2021, '书虫型,考研党,竞赛型', 'HIGH',
  78.40, '考研党', 1, 3.42, 23.50, 8, TIMESTAMP '2026-11-23 02:15:00',
  -- 演示向量：1024 维全 0.1。真实链路由 Ollama qwen3-embedding:0.6b 产出，这里只保证维数一致可插入
  array_fill(0.1::real, ARRAY[1024])::vector),
 (20210002, '李四', '软件学院', '软件工程', '软工2102', 2021, '社交达人,运动型', 'VERY_HIGH',
  85.10, '社交达人', 0, 3.81, 31.20, 2, TIMESTAMP '2026-11-23 02:15:00',
  -- 与张三的向量方向不同（前半 1、后半 0），余弦召回才有区分度，不会两条都判成完全相似
  array_cat(array_fill(1.0::real, ARRAY[512]), array_fill(0.0::real, ARRAY[512]))::vector)
ON CONFLICT (student_id) DO UPDATE SET name = EXCLUDED.name, potential_score = EXCLUDED.potential_score,
    embedding = EXCLUDED.embedding;

INSERT INTO demo_course (course_id, course_name, dept_name, select_count, avg_score) VALUES
 (1001, '高等数学', '计算机学院', 9821, 76.40),
 (1002, '数据结构', '计算机学院', 8734, 79.10),
 (1003, '机器学习', '软件学院', 6420, 82.30)
ON CONFLICT (course_id) DO UPDATE SET select_count = EXCLUDED.select_count, avg_score = EXCLUDED.avg_score;

INSERT INTO demo_club (club_id, club_name, category, member_count, activity_count) VALUES
 (2001, '算法竞赛社', '学术科技', 320, 18),
 (2002, '篮球社', '体育竞技', 210, 25)
ON CONFLICT (club_id) DO UPDATE SET member_count = EXCLUDED.member_count, activity_count = EXCLUDED.activity_count;

INSERT INTO demo_borrow_cat (category, borrow_count, reader_count) VALUES
 ('计算机', 12800, 4200), ('文学', 9600, 3800), ('经济管理', 6300, 2400)
ON CONFLICT (category) DO UPDATE SET borrow_count = EXCLUDED.borrow_count, reader_count = EXCLUDED.reader_count;

INSERT INTO demo_warning_stat (biz_date, rule_code, warning_count, closed_count) VALUES
 (DATE '2026-11-20', 'LOW_CONSUME_3D', 12, 7),
 (DATE '2026-11-21', 'LOW_CONSUME_3D', 9, 5),
 (DATE '2026-11-22', 'LOW_CONSUME_3D', 15, 11)
ON CONFLICT (biz_date, rule_code) DO UPDATE SET warning_count = EXCLUDED.warning_count, closed_count = EXCLUDED.closed_count;

INSERT INTO demo_consume_daily (biz_date, dept_name, consume_total, student_count) VALUES
 (DATE '2026-11-20', '计算机学院', 42890.50, 3102),
 (DATE '2026-11-21', '计算机学院', 44120.00, 3098),
 (DATE '2026-11-22', '计算机学院', 40120.75, 2987)
ON CONFLICT (biz_date, dept_name) DO UPDATE SET consume_total = EXCLUDED.consume_total, student_count = EXCLUDED.student_count;

INSERT INTO demo_score_stat (dept_name, course_name, avg_score, pass_rate) VALUES
 ('计算机学院', '高等数学', 76.40, 0.9120),
 ('软件学院', '机器学习', 82.30, 0.9460)
ON CONFLICT (dept_name, course_name) DO UPDATE SET avg_score = EXCLUDED.avg_score, pass_rate = EXCLUDED.pass_rate;

CREATE OR REPLACE VIEW v_student_portrait AS
SELECT student_id, name, dept_name, major_name, class_name, grade, interest_tags, activity_level,
       potential_score, community_label, fail_course_count, gpa, consume_avg_30d, borrow_count_90d, data_as_of
FROM demo_student;
CREATE OR REPLACE VIEW v_course_popularity AS
SELECT course_id, course_name, dept_name, select_count, avg_score FROM demo_course;
CREATE OR REPLACE VIEW v_club_stats AS
SELECT club_id, club_name, category, member_count, activity_count FROM demo_club;
CREATE OR REPLACE VIEW v_dept_stats AS
SELECT dept_name, student_count, avg_gpa, fail_rate FROM demo_dept;
CREATE OR REPLACE VIEW v_warning_stats AS
SELECT biz_date, rule_code, warning_count, closed_count FROM demo_warning_stat;
CREATE OR REPLACE VIEW v_consume_daily AS
SELECT biz_date, dept_name, consume_total, student_count FROM demo_consume_daily;
CREATE OR REPLACE VIEW v_borrow_category AS
SELECT category, borrow_count, reader_count FROM demo_borrow_cat;
CREATE OR REPLACE VIEW v_score_stats AS
SELECT dept_name, course_name, avg_score, pass_rate FROM demo_score_stat;