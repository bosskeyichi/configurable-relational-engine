-- 自检种子数据（PostgreSQL 版，§103 任务2）。只覆盖接口必需行，不代表真实规模。
-- 幂等：全部 ON CONFLICT DO NOTHING —— 自检档每次启动都会重跑，重复插入会撞主键。
INSERT INTO dept (dept_id, dept_name, dept_code, college_type) VALUES (1, '计算机科学与技术学院', 'CS', '工科') ON CONFLICT (dept_id) DO NOTHING;
INSERT INTO dept (dept_id, dept_name, dept_code, college_type) VALUES (2, '数学与统计学院', 'MATH', '理科') ON CONFLICT (dept_id) DO NOTHING;
INSERT INTO major (major_id, major_name, dept_id, major_code) VALUES (1, '计算机科学与技术', 1, 'CS001') ON CONFLICT (major_id) DO NOTHING;

INSERT INTO ods_student (student_id, name, gender, dept_id, major_id, class_id, grade, enroll_year, created_at)
VALUES (2022000001, '张伟', 1, 1, 1, 101, 2022, 2022, TIMESTAMP '2024-09-01 09:00:00') ON CONFLICT (student_id) DO NOTHING;
INSERT INTO ods_student (student_id, name, gender, dept_id, major_id, class_id, grade, enroll_year, created_at)
VALUES (2022000002, '李芳', 2, 1, 1, 101, 2022, 2022, TIMESTAMP '2024-09-01 09:00:00') ON CONFLICT (student_id) DO NOTHING;

INSERT INTO ods_course (course_id, course_name, dept_id, credit, course_type, term, teacher_id, capacity, enrolled)
VALUES (1, '数据结构', 1, 4.0, '必修', '2024-2025-1', 10001, 100, 80) ON CONFLICT (course_id) DO NOTHING;

INSERT INTO ods_club (club_id, club_name, category, dept_id, founded_at, member_count)
VALUES (1, 'ACM 程序设计协会', '学术', 1, DATE '2015-03-01', 60) ON CONFLICT (club_id) DO NOTHING;

INSERT INTO ods_consume (id, student_id, amount, merchant, merchant_type, consume_at, created_at)
VALUES (1, 2022000001, 12.50, 'CANTEEN-3号窗口', 'CANTEEN', TIMESTAMP '2026-11-24 12:10:00', TIMESTAMP '2026-11-24 12:10:00') ON CONFLICT (id) DO NOTHING;
INSERT INTO ods_consume (id, student_id, amount, merchant, merchant_type, consume_at, created_at)
VALUES (2, 2022000002, 8.00, 'SUPERMARKET-1号窗口', 'SUPERMARKET', TIMESTAMP '2026-11-24 12:20:00', TIMESTAMP '2026-11-24 12:20:00') ON CONFLICT (id) DO NOTHING;

INSERT INTO ods_borrow (id, student_id, book_id, book_name, category, borrow_at, return_at, created_at)
VALUES (1, 2022000001, 5001, '算法导论', '计算机', TIMESTAMP '2026-11-01 10:00:00', TIMESTAMP '2026-11-20 10:00:00', TIMESTAMP '2026-11-01 10:00:00') ON CONFLICT (id) DO NOTHING;

INSERT INTO ods_score (id, student_id, course_id, course_name, teacher_id, term, score, credit, is_fail, created_at)
VALUES (1, 2022000001, 1, '数据结构', 10001, '2024-2025-1', 88.50, 4.0, 0, TIMESTAMP '2025-01-10 09:00:00') ON CONFLICT (id) DO NOTHING;

INSERT INTO ods_lib_gate (id, student_id, gate_at) VALUES (1, 2022000001, TIMESTAMP '2026-11-24 09:00:00') ON CONFLICT (id) DO NOTHING;

INSERT INTO data_quality_report (biz_date, check_code, check_name, passed, actual, expected, created_at) VALUES
  (DATE '2026-11-24', 'DQ-01', '学生总数=20000', 1, '20000', '20000', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-02', '画像覆盖率=100%', 1, '20000/20000', '100%', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-03', '画像主键无重复', 1, '0', '0', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-04', '潜力分区间[0,100]', 1, 'min=0,max=100', '[0,100]', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-05', '成绩分项区间[0,100]', 1, '0', '0', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-06', '活跃度/标签无空值', 1, '0', '0', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-07', '潜力分非全 0', 1, 'max=100.00', '>0', TIMESTAMP '2026-11-24 02:05:00'),
  (DATE '2026-11-24', 'DQ-08', '活跃度至少 4 档', 1, '4', '>=4', TIMESTAMP '2026-11-24 02:05:00')
ON CONFLICT DO NOTHING;
