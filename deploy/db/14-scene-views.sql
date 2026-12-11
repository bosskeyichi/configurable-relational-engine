-- 企业/医院的 AI 查询视图：直接建在真实业务表上
--
-- 此前 AI 的 v_employee_profile / v_patient_profile 建在 campus_ai，
-- 数据来自 demo_student（学生表改名）——问「各部门员工」返回的是「院系2」。
-- 这里改建在 campus_data（NL2SQL 的 readonly-datasource），指向 ent_*/hos_* 真实表。

-- ---------- 企业 ----------
CREATE OR REPLACE VIEW v_employee_profile AS
SELECT e.employee_id,
       e.name            AS employee_name,
       d.dept_name,
       e.job_title,
       e.job_level,
       e.hire_date,
       e.tenure_months,
       e.performance_score,
       e.collab_count,
       e.overtime_hours,
       e.created_at      AS data_as_of
FROM ent_employee e
LEFT JOIN ent_department d ON d.dept_id = e.dept_id;

CREATE OR REPLACE VIEW v_dept_employee_stats AS
SELECT d.dept_name,
       count(e.employee_id)                        AS employee_count,
       round(avg(e.performance_score), 2)          AS avg_performance,
       round(avg(e.tenure_months), 1)              AS avg_tenure_months,
       d.headcount                                 AS headcount_declared
FROM ent_department d
LEFT JOIN ent_employee e ON e.dept_id = d.dept_id
GROUP BY d.dept_id, d.dept_name, d.headcount;

CREATE OR REPLACE VIEW v_project_stats AS
SELECT d.dept_name,
       count(p.project_id)              AS project_count,
       count(*) FILTER (WHERE p.status = 'published') AS open_projects,
       round(avg(p.headcount), 1)       AS avg_headcount
FROM ent_project p
LEFT JOIN ent_department d ON d.dept_id = p.dept_id
GROUP BY d.dept_name;

-- ---------- 医院 ----------
CREATE OR REPLACE VIEW v_patient_profile AS
SELECT p.patient_id,
       p.name          AS patient_name,
       p.gender,
       p.age_years,
       p.risk_level,
       p.adherence_rate,
       p.visit_count,
       cd.dept_name,
       p.created_at    AS data_as_of
FROM hos_patient p
LEFT JOIN LATERAL (
    SELECT d.dept_name
    FROM hos_visit v
    JOIN hos_clinic_dept d ON d.dept_id = v.dept_id
    WHERE v.patient_id = p.patient_id
    ORDER BY v.visit_date DESC
    LIMIT 1
) cd ON TRUE;

CREATE OR REPLACE VIEW v_dept_patient_stats AS
SELECT d.dept_name,
       count(DISTINCT v.patient_id)     AS patient_count,
       count(v.visit_id)                AS visit_count,
       count(*) FILTER (WHERE v.is_emergency) AS emergency_visits,
       d.bed_count,
       d.staff_count
FROM hos_clinic_dept d
LEFT JOIN hos_visit v ON v.dept_id = d.dept_id
GROUP BY d.dept_id, d.dept_name, d.bed_count, d.staff_count;

CREATE OR REPLACE VIEW v_doctor_profile AS
SELECT dr.doctor_id,
       dr.name       AS doctor_name,
       d.dept_name,
       dr.title,
       dr.specialty,
       dr.shift_name,
       dr.duty_hours,
       dr.on_call_days,
       dr.case_count,
       dr.avg_satisfaction
FROM hos_doctor dr
LEFT JOIN hos_clinic_dept d ON d.dept_id = dr.dept_id;

SELECT 'emp' AS t, (SELECT count(*) FROM v_employee_profile) AS emp,
       (SELECT count(*) FROM v_dept_employee_stats) AS dept_emp,
       (SELECT count(*) FROM v_patient_profile) AS pat,
       (SELECT count(*) FROM v_dept_patient_stats) AS dept_pat,
       (SELECT count(*) FROM v_doctor_profile) AS doc;
