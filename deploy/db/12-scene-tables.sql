-- 企业与医院的独立业务表
--
-- 背景：此前 campus_data 只有校园表（ods_student/ods_course/...），
-- 企业/医院的「数据」是从 demo_student 转出来的视图——dept_name 里装的是
-- 院系名，改个名字叫「部门」而已。切换场景看到的是同一批人。
--
-- 这里给两个业务域建各自的表，数据物理分开：一个场景的查询不可能误读到
-- 另一个场景的行。校园沿用现有 ods_*（前缀即校园语义，不必再换名）。

-- ---------- 企业 ----------
CREATE TABLE IF NOT EXISTS ent_department (
    dept_id      BIGINT PRIMARY KEY,
    dept_name    VARCHAR(64) NOT NULL,
    headcount    INT NOT NULL DEFAULT 0,
    budget       NUMERIC(14,2),
    created_at   TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ent_employee (
    employee_id      BIGINT PRIMARY KEY,
    name             VARCHAR(64) NOT NULL,
    dept_id          BIGINT NOT NULL,
    job_title        VARCHAR(64),
    job_level        INT,
    hire_date        DATE,
    tenure_months    INT,
    performance_score NUMERIC(5,2),
    collab_count     INT,
    overtime_hours   NUMERIC(8,2),
    created_at       TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_ent_employee_dept ON ent_employee(dept_id);

CREATE TABLE IF NOT EXISTS ent_project (
    project_id   BIGINT PRIMARY KEY,
    project_name VARCHAR(64) NOT NULL,
    dept_id      BIGINT,
    status       VARCHAR(24),
    start_date   DATE,
    headcount    INT,
    budget       NUMERIC(14,2),
    created_at   TIMESTAMP NOT NULL DEFAULT NOW()
);

-- ---------- 医院 ----------
CREATE TABLE IF NOT EXISTS hos_clinic_dept (
    dept_id     BIGINT PRIMARY KEY,
    dept_name   VARCHAR(64) NOT NULL,
    bed_count   INT,
    staff_count INT,
    created_at  TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS hos_doctor (
    doctor_id       BIGINT PRIMARY KEY,
    name            VARCHAR(64) NOT NULL,
    dept_id         BIGINT NOT NULL,
    title           VARCHAR(32),
    specialty       VARCHAR(64),
    shift_name      VARCHAR(48),
    duty_hours      NUMERIC(6,2),
    on_call_days    INT,
    case_count      INT,
    avg_satisfaction NUMERIC(4,2),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_hos_doctor_dept ON hos_doctor(dept_id);

CREATE TABLE IF NOT EXISTS hos_patient (
    patient_id     BIGINT PRIMARY KEY,
    name           VARCHAR(64) NOT NULL,
    gender         VARCHAR(8),
    age_years      INT,
    risk_level     VARCHAR(16),
    adherence_rate NUMERIC(4,2),
    visit_count    INT,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS hos_visit (
    visit_id     BIGINT PRIMARY KEY,
    patient_id   BIGINT NOT NULL,
    doctor_id    BIGINT NOT NULL,
    dept_id      BIGINT NOT NULL,
    visit_date   DATE NOT NULL,
    is_emergency BOOLEAN NOT NULL DEFAULT FALSE,
    diagnosis    VARCHAR(128),
    created_at   TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_hos_visit_patient ON hos_visit(patient_id);

CREATE TABLE IF NOT EXISTS hos_prescription (
    rx_id      BIGINT PRIMARY KEY,
    visit_id   BIGINT NOT NULL,
    drug_name  VARCHAR(64),
    dosage     VARCHAR(48),
    days       INT,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);
