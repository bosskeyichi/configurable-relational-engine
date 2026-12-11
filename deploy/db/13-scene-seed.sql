-- 企业/医院演示数据：与各自的表结构一一对应，不再从学生表转
-- 幂等：先 TRUNCATE 再灌，可反复执行。

-- ---------- 企业：8 部门 / 100 员工 / 20 项目 ----------
TRUNCATE ent_department, ent_employee, ent_project;

INSERT INTO ent_department (dept_id, dept_name, headcount, budget)
SELECT n,
       (ARRAY['研发部','产品部','市场部','销售部','人力资源部','财务部','运营部','客服部'])[n],
       0, 120000 + n * 35000
FROM generate_series(1, 8) AS n;

INSERT INTO ent_employee (employee_id, name, dept_id, job_title, job_level, hire_date,
                          tenure_months, performance_score, collab_count, overtime_hours)
SELECT 1000 + n,
       '员工' || n,
       (n % 8) + 1,
       (ARRAY['工程师','产品经理','市场专员','销售经理','HR专员','会计','运营专员','客服专员'])[(n % 8) + 1],
       3 + (n % 5),
       CURRENT_DATE - ((n * 37 % 2200) || ' days')::interval,
       3 + (n * 7 % 72),
       round((55 + (n * 17 % 45))::numeric, 2),
       3 + (n * 3 % 25),
       round((4 + (n * 11 % 40))::numeric, 2)
FROM generate_series(1, 100) AS n;

UPDATE ent_department d SET headcount = (SELECT count(*) FROM ent_employee e WHERE e.dept_id = d.dept_id);

INSERT INTO ent_project (project_id, project_name, dept_id, status, start_date, headcount, budget)
SELECT n,
       '项目' || n,
       (n % 8) + 1,
       (ARRAY['published','published','published','cancelled','accepted'])[(n % 5) + 1],
       CURRENT_DATE - ((n * 23 % 500) || ' days')::interval,
       3 + (n % 12),
       50000 + n * 8000
FROM generate_series(1, 20) AS n;

-- ---------- 医院：8 科室 / 60 医生 / 60 患者 / 60 就诊 / 60 处方 ----------
TRUNCATE hos_clinic_dept, hos_doctor, hos_patient, hos_visit, hos_prescription;

INSERT INTO hos_clinic_dept (dept_id, dept_name, bed_count, staff_count)
SELECT n,
       (ARRAY['急诊科','内科','外科','儿科','妇产科','骨科','心内科','神经内科'])[n],
       20 + n * 4, 0
FROM generate_series(1, 8) AS n;

INSERT INTO hos_doctor (doctor_id, name, dept_id, title, specialty, shift_name, duty_hours,
                        on_call_days, case_count, avg_satisfaction)
SELECT 7000 + n,
       '医生' || n,
       (n % 8) + 1,
       (ARRAY['主任医师','副主任医师','主治医师','住院医师'])[(n % 4) + 1],
       (ARRAY['心血管','呼吸','消化','创伤','儿科','骨科','神经','急诊'])[(n % 8) + 1],
       (ARRAY['白班 (08:00-16:00)','中班 (16:00-24:00)','夜班 (00:00-08:00)'])[(n % 3) + 1],
       round((6 + (n * 3 % 6))::numeric, 2),
       2 + (n % 8),
       20 + (n * 11 % 160),
       round((4.0 + (n * 7 % 10) / 10.0)::numeric, 2)
FROM generate_series(1, 60) AS n;

UPDATE hos_clinic_dept d SET staff_count = (SELECT count(*) FROM hos_doctor x WHERE x.dept_id = d.dept_id);

INSERT INTO hos_patient (patient_id, name, gender, age_years, risk_level, adherence_rate, visit_count)
SELECT 6000 + n,
       '患者' || n,
       CASE WHEN n % 2 = 0 THEN '女' ELSE '男' END,
       18 + (n * 7 % 72),
       (ARRAY['高风险','中风险','低风险'])[(n % 3) + 1],
       round((0.4 + (n * 13 % 55) / 100.0)::numeric, 2),
       1 + (n % 8)
FROM generate_series(1, 60) AS n;

INSERT INTO hos_visit (visit_id, patient_id, doctor_id, dept_id, visit_date, is_emergency, diagnosis)
SELECT 5000 + n,
       6000 + ((n - 1) % 60 + 1),
       7000 + ((n * 7 - 1) % 60 + 1),
       ((n * 7 - 1) % 60 + 1) % 8 + 1,
       CURRENT_DATE - ((n * 5 % 90) || ' days')::interval,
       (n % 9 = 0),
       (ARRAY['上呼吸道感染','高血压随访','骨折复查','血糖控制','术后复查','急性腹痛'])[(n % 6) + 1]
FROM generate_series(1, 60) AS n;

UPDATE hos_patient p SET visit_count = (SELECT count(*) FROM hos_visit v WHERE v.patient_id = p.patient_id);

INSERT INTO hos_prescription (rx_id, visit_id, drug_name, dosage, days)
SELECT 4000 + n,
       5000 + n,
       (ARRAY['阿莫西林','氨氯地平','布洛芬','二甲双胍','奥美拉唑','头孢克肟'])[(n % 6) + 1],
       (ARRAY['0.5g 每日三次','5mg 每日一次','0.3g 必要时','0.5g 每日两次','20mg 每日一次','0.1g 每日两次'])[(n % 6) + 1],
       3 + (n % 12)
FROM generate_series(1, 60) AS n;

SELECT 'dept' AS t, (SELECT count(*) FROM ent_department) AS ent_dept,
       (SELECT count(*) FROM ent_employee) AS ent_emp,
       (SELECT count(*) FROM ent_project) AS ent_proj,
       (SELECT count(*) FROM hos_clinic_dept) AS hos_dept,
       (SELECT count(*) FROM hos_doctor) AS hos_doc,
       (SELECT count(*) FROM hos_patient) AS hos_pat,
       (SELECT count(*) FROM hos_visit) AS hos_visit;
