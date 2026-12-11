-- 企业场景 NL2SQL 白名单视图（建在 campus_data_enterprise）
--
-- 为什么建在业务库而不是 campus_ai：视图数据源是 ent_* 表，跨库不能引用。
-- ai-service 的只读连接按场景路由到这里，企业问题只查本库。
CREATE OR REPLACE VIEW v_employee_profile AS
SELECT e.employee_id, e.name, d.dept_name, e.job_title, e.job_level,
       e.hire_date, e.tenure_months, e.performance_score, e.collab_count,
       e.overtime_hours,
       CASE WHEN e.tenure_months < 12 AND e.performance_score < 3.0 AND e.collab_count < 5
            THEN 'HIGH' ELSE 'LOW' END AS risk_level
FROM ent_employee e LEFT JOIN ent_department d ON d.dept_id = e.dept_id;

CREATE OR REPLACE VIEW v_dept_employee_stats AS
SELECT d.dept_name,
       count(e.employee_id) AS employee_count,
       round(avg(e.performance_score), 2) AS avg_performance,
       round(avg(e.tenure_months), 1) AS avg_tenure_months,
       round(sum(e.overtime_hours), 1) AS total_overtime
FROM ent_department d LEFT JOIN ent_employee e ON e.dept_id = d.dept_id
GROUP BY d.dept_name;

CREATE OR REPLACE VIEW v_project_stats AS
SELECT p.project_name, d.dept_name, p.status, p.headcount, p.budget, p.start_date,
       round(p.budget / NULLIF(p.headcount, 0), 2) AS budget_per_head
FROM ent_project p LEFT JOIN ent_department d ON d.dept_id = p.dept_id;

-- 入职趋势：归因「本月 vs 上月入职人数」用
CREATE OR REPLACE VIEW v_hire_trend AS
SELECT date_trunc('month', hire_date)::date AS biz_month,
       count(*) AS hire_count,
       round(avg(performance_score), 2) AS avg_performance
FROM ent_employee GROUP BY 1 ORDER BY 1;
