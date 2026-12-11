-- 8 个 NL2SQL 白名单只读视图（数据源：campus_data 的 ODS 明细表）+ 1 个学生-社团关联视图
--
-- 为什么换库：原视图建在 campus_readonly 的 demo_ 表上，那套数据只有 2 个学生 / 2 个社团，
-- 且 v_club_stats.member_count（320/210）无法由库内任何数据推出。campus_data 有 20000 学生 /
-- 300 社团 / 80000 条成员明细，member_count 与明细实测 300/300 一致。
--
-- 约束边界：
-- 1. 有源的列一律从真实数据推导；无源的列输出 NULL（不是 0、不是空串、不是固定值）。
--    NULL 表示「该字段当前没有数据源」，与「编造一个值」是两件事，不能混。
-- 2. 保留原有列名不改名：PortraitRepository / WeeklyReportRepository 按列名硬编码读取，
--    改名会让这两个仓储直接抛 SQLException。需要表达不同口径时另加新列，不改旧列语义。
-- 3. 视图只读；NL2SQL 账号只授 SELECT。
--
-- 无源列清单（逐列理由见 docs/第十七轮数据口径切换.md §5）
--   v_student_portrait.class_name        campus_data 无班级维度表（class_info 在 campus_user 也没有）
--   v_student_portrait.interest_tags     无任何源表
--   v_student_portrait.activity_level    无任何源表
--   v_student_portrait.potential_score   无任何源表
--   v_student_portrait.community_label   无任何源表
--   v_student_portrait.gpa               原语义为 4.0 制 GPA，campus_data 只有百分制成绩；
--                                        改写会串量纲，故置 NULL，另给 score_avg_100
--   v_club_stats.activity_count          campus_data 无社团活动事实表
--   v_dept_stats.avg_gpa                 同上，量纲问题，故置 NULL，另给 score_avg_100
--   v_warning_stats（整视图）            campus_data 16 张表里无任何告警/规则事实表

-- 先 DROP 再 CREATE：CREATE OR REPLACE 不允许改列名/列序，而本次列集合有变化。
-- 视图无依赖对象，DROP 安全；下游是 JdbcTemplate 按列名取值，不受影响。
DROP VIEW IF EXISTS v_warning_stats, v_club_member_detail, v_score_stats, v_borrow_category,
    v_consume_daily, v_dept_stats, v_club_stats, v_course_popularity, v_student_portrait;

-- ---------------------------------------------------------------- 画像
CREATE VIEW v_student_portrait AS
SELECT s.student_id,
       s.name,
       d.dept_name,
       m.major_name,
       NULL::varchar(64)              AS class_name,
       s.grade,
       NULL::varchar(255)             AS interest_tags,
       NULL::varchar(16)              AS activity_level,
       NULL::numeric(5,2)             AS potential_score,
       NULL::varchar(64)              AS community_label,
       COALESCE(f.fail_course_count, 0) AS fail_course_count,
       NULL::numeric(4,2)             AS gpa,
       c.consume_avg_30d,
       COALESCE(b.borrow_count_90d, 0) AS borrow_count_90d,
       s.created_at                   AS data_as_of,
       -- 新增：百分制学分加权均分。与 gpa（4.0 制，无源）不同量纲，单独成列。
       f.score_avg_100,
       s.enroll_year,
       -- 新增：该生是否有任何画像类数据源；false 表示上排 NULL 列确实只是缺源，不是数据错误
       (f.student_id IS NOT NULL)     AS has_score_data
FROM ods_student s
LEFT JOIN dept d ON d.dept_id = s.dept_id
LEFT JOIN major m ON m.major_id = s.major_id
LEFT JOIN (
    SELECT student_id,
           count(*) FILTER (WHERE is_fail = 1) AS fail_course_count,
           round(sum(score * credit) / NULLIF(sum(credit), 0), 2) AS score_avg_100
    FROM ods_score GROUP BY student_id
) f ON f.student_id = s.student_id
LEFT JOIN (
    -- 近 30 天以表内最新消费时间为基准，不用 now()：视图结果不随查询时刻漂移，便于复现
    SELECT student_id, round(sum(amount), 2) AS consume_avg_30d
    FROM ods_consume
    WHERE consume_at >= (SELECT max(consume_at) FROM ods_consume) - INTERVAL '30 days'
    GROUP BY student_id
) c ON c.student_id = s.student_id
LEFT JOIN (
    SELECT student_id, count(*) AS borrow_count_90d
    FROM ods_borrow
    WHERE borrow_at >= (SELECT max(borrow_at) FROM ods_borrow) - INTERVAL '90 days'
    GROUP BY student_id
) b ON b.student_id = s.student_id;

-- ---------------------------------------------------------------- 课程
-- select_count 取实际选课记录数，不用 ods_course.enrolled：后者是预置值，无明细口径可校验。
CREATE VIEW v_course_popularity AS
SELECT co.course_id,
       co.course_name,
       d.dept_name,
       COALESCE(sel.select_count, 0) AS select_count,
       sc.avg_score
FROM ods_course co
LEFT JOIN dept d ON d.dept_id = co.dept_id
LEFT JOIN (SELECT course_id, count(*) AS select_count FROM ods_course_selection GROUP BY course_id) sel
       ON sel.course_id = co.course_id
LEFT JOIN (SELECT course_id, round(avg(score), 2) AS avg_score FROM ods_score GROUP BY course_id) sc
       ON sc.course_id = co.course_id;

-- ---------------------------------------------------------------- 社团
-- member_count 改为从 ods_club_member 真实聚合，不再读 ods_club.member_count 预置值。
-- 两者实测 300/300 一致，但以明细为准则该列永远可校验；预置值将来漂移也不会污染结果。
CREATE VIEW v_club_stats AS
SELECT c.club_id,
       c.club_name,
       c.category,
       COALESCE(mm.member_count, 0) AS member_count,
       NULL::int                    AS activity_count,
       d.dept_name,
       c.founded_at
FROM ods_club c
LEFT JOIN dept d ON d.dept_id = c.dept_id
LEFT JOIN (SELECT club_id, count(*) AS member_count FROM ods_club_member GROUP BY club_id) mm
       ON mm.club_id = c.club_id;

-- ---------------------------------------------------------------- 院系
CREATE VIEW v_dept_stats AS
SELECT d.dept_name,
       count(DISTINCT s.student_id) AS student_count,
       NULL::numeric(4,2)           AS avg_gpa,
       round(avg(sc.is_fail), 4)    AS fail_rate,
       -- 新增：百分制加权均分，替代无源的 avg_gpa
       round(avg(sc.score), 2)      AS score_avg_100
FROM dept d
LEFT JOIN ods_student s ON s.dept_id = d.dept_id
LEFT JOIN ods_score sc ON sc.student_id = s.student_id
GROUP BY d.dept_name;

-- ---------------------------------------------------------------- 消费
CREATE VIEW v_consume_daily AS
SELECT c.consume_at::date          AS biz_date,
       d.dept_name,
       round(sum(c.amount), 2)     AS consume_total,
       count(DISTINCT c.student_id) AS student_count
FROM ods_consume c
LEFT JOIN ods_student s ON s.student_id = c.student_id
LEFT JOIN dept d ON d.dept_id = s.dept_id
GROUP BY c.consume_at::date, d.dept_name;

-- ---------------------------------------------------------------- 借阅
CREATE VIEW v_borrow_category AS
SELECT category,
       count(*)                    AS borrow_count,
       count(DISTINCT student_id)  AS reader_count
FROM ods_borrow
GROUP BY category;

-- ---------------------------------------------------------------- 成绩
CREATE VIEW v_score_stats AS
SELECT d.dept_name,
       sc.course_name,
       round(avg(sc.score), 2)      AS avg_score,
       round(1 - avg(sc.is_fail), 4) AS pass_rate
FROM ods_score sc
LEFT JOIN ods_course co ON co.course_id = sc.course_id
LEFT JOIN dept d ON d.dept_id = co.dept_id
GROUP BY d.dept_name, sc.course_name;

-- ---------------------------------------------------------------- 学生-社团关联（t62 原始目标）
-- t62 当时补不了，是因为只读库里双方键空间不重叠。换到 campus_data 后，
-- ods_club_member 的 club_id/student_id 与 ods_club/ods_student 完全对得上（外键孤儿 0）。
CREATE VIEW v_club_member_detail AS
SELECT mm.id,
       mm.club_id,
       c.club_name,
       c.category,
       mm.student_id,
       s.name AS student_name,
       d.dept_name,
       mm.role,
       mm.join_at
FROM ods_club_member mm
JOIN ods_club c ON c.club_id = mm.club_id
JOIN ods_student s ON s.student_id = mm.student_id
LEFT JOIN dept d ON d.dept_id = s.dept_id;

-- ---------------------------------------------------------------- 告警（不可用，仅登记）
-- campus_data 16 张表里没有任何告警/规则事实表，4 列全部无源。
-- 按「不许用常量填充冒充」，这里不建 v_warning_stats。
-- 但 WeeklyReportRepository 会查它，直接删视图会让周报整体抛异常。
-- 折中：建一个 0 行的空视图（保留列结构），语义是「无告警数据」，而不是「告警为 0」。
-- 调用方拿到 NULL→0 的聚合结果时，含义是「没有数据」，不是「没有告警」。
-- 这个区别已写进报告 §7。
CREATE VIEW v_warning_stats AS
SELECT NULL::date          AS biz_date,
       NULL::varchar(32)   AS rule_code,
       NULL::int           AS warning_count,
       NULL::int           AS closed_count
WHERE false;
