-- 医院场景 NL2SQL 白名单视图（建在 campus_data_hospital）
--
-- 视图数据源是 hos_* 表，必须建在本库；ai-service 只读连接按场景路由到这里。
CREATE OR REPLACE VIEW v_patient_profile AS
SELECT p.patient_id, p.name, p.gender, p.age_years, p.risk_level,
       p.adherence_rate, p.visit_count,
       CASE WHEN p.risk_level = 'HIGH' AND p.adherence_rate < 0.6 THEN 'P1'
            WHEN p.risk_level = 'HIGH' OR p.adherence_rate < 0.6 THEN 'P2'
            ELSE 'P3' END AS follow_up_priority
FROM hos_patient p;

CREATE OR REPLACE VIEW v_dept_patient_stats AS
SELECT d.dept_name,
       count(DISTINCT v.patient_id) AS patient_count,
       count(v.visit_id) AS visit_count,
       round(avg(p.adherence_rate), 3) AS avg_adherence
FROM hos_clinic_dept d
LEFT JOIN hos_visit v ON v.dept_id = d.dept_id
LEFT JOIN hos_patient p ON p.patient_id = v.patient_id
GROUP BY d.dept_name;

CREATE OR REPLACE VIEW v_doctor_profile AS
SELECT d.doctor_id, d.name, c.dept_name, d.title, d.specialty,
       d.duty_hours, d.on_call_days, d.case_count, d.avg_satisfaction
FROM hos_doctor d LEFT JOIN hos_clinic_dept c ON c.dept_id = d.dept_id;

-- 就诊趋势：归因「本周 vs 上周就诊量」用
CREATE OR REPLACE VIEW v_visit_trend AS
SELECT visit_date AS biz_date,
       count(*) AS visit_count,
       count(*) FILTER (WHERE is_emergency) AS emergency_count,
       count(DISTINCT patient_id) AS patient_count
FROM hos_visit GROUP BY visit_date ORDER BY visit_date;
