-- campus_user 演示学生（PostgreSQL 版，§103 任务1）
-- 用法：psql -h $PG_HOST -p $PG_PORT -U $PG_USER -d campus_user -f deploy/db/05-demo-student.sql
INSERT INTO student_info (student_id, name, gender, dept_id, dept_name, major_name, grade, class_id, class_name, phone, email)
VALUES (20210001, '张三', 1, 1, '计算机学院', '软件工程', 2021, 301, '软工2101', '13800001234', 'zhangsan@edu.cn')
ON CONFLICT (student_id) DO UPDATE SET name = EXCLUDED.name, class_name = EXCLUDED.class_name;
INSERT INTO student_info (student_id, name, gender, dept_id, dept_name, major_name, grade, class_id, class_name)
VALUES (20210002, '李四', 2, 1, '计算机学院', '软件工程', 2021, 302, '软工2102')
ON CONFLICT (student_id) DO UPDATE SET name = EXCLUDED.name;
INSERT INTO student_portrait (student_id, interest_tags, activity_level, potential_score, score_component,
  borrow_component, course_breadth_component, club_component, honor_component, community_label,
  fail_course_count, gpa, consume_avg30d, borrow_count90d, data_as_of, algo_version)
VALUES (20210001, '计算机/编程,科幻小说,科技创新', 'HIGH', 78.40, 82.00, 66.70, 50.00, 80.00, 60.00, '考研党',
  1, 3.42, 23.50, 8, '2026-11-23 02:15:00', 'v1'),
  (20210002, '文学/阅读', 'MEDIUM', 61.20, 70.00, 55.00, 40.00, 60.00, 50.00, '考研党',
  0, 3.10, 18.00, 5, '2026-11-23 02:15:00', 'v1')
ON CONFLICT (student_id) DO UPDATE SET activity_level = EXCLUDED.activity_level;
INSERT INTO portrait_tag (student_id, tag_code, tag_name, weight, data_as_of) VALUES
  (20210001, 'BOOKWORM', '书虫型', 0.8231, '2026-11-23 02:15:00'),
  (20210001, 'EXAM_PREP', '考研党', 0.6412, '2026-11-23 02:15:00')
ON CONFLICT (student_id, tag_code) DO UPDATE SET weight = EXCLUDED.weight;
