-- T4a 本地自检用 H2 建表（仅 campus_auth + campus_user 两库，MySQL 语法子集）
-- 用途：无 MySQL/Docker 时验证服务可启动、接口可跑通（README §2.6）

CREATE TABLE IF NOT EXISTS sys_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  account VARCHAR(32) NOT NULL,
  -- 学号：账号与业务主键的显式映射。教师/辅导员/管理员为 NULL。
  -- 之前没有这一列，画像靠「account 是纯数字就当学号」推断（A-03），
  -- 换个非学号账号注册就查不到画像。唯一约束防同一学号绑到两个账号。
  student_id BIGINT,
  password VARCHAR(100) NOT NULL,
  name VARCHAR(50) NOT NULL,
  role_code VARCHAR(32) NOT NULL,
  scope_type VARCHAR(16) DEFAULT 'SELF',
  scope_value VARCHAR(64),
  -- 所属业务场景：登录响应据此告诉前端该落到哪个场景。
  -- 之前没有这一列，前端只能按角色猜场景，企业员工与医院医护都被当成校园学生。
  scene_id VARCHAR(32),
  status TINYINT DEFAULT 1,
  last_login_at TIMESTAMP,
  is_deleted TINYINT DEFAULT 0,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_account UNIQUE (account),
  CONSTRAINT uk_student_id UNIQUE (student_id)
);
-- 存量自检库补列：与 pg-schema 同口径，避免旧 H2 库缺 scene_id 启动失败。
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS scene_id VARCHAR(32);

CREATE TABLE IF NOT EXISTS sys_role (
  role_code VARCHAR(32) PRIMARY KEY,
  role_name VARCHAR(32),
  default_scope VARCHAR(16),
  description VARCHAR(255)
);

CREATE TABLE IF NOT EXISTS sys_permission (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(64) NOT NULL,
  name VARCHAR(64) NOT NULL,
  service VARCHAR(32) NOT NULL,
  CONSTRAINT uk_perm_code UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS sys_user_role (
  user_id BIGINT NOT NULL,
  role_code VARCHAR(32) NOT NULL,
  PRIMARY KEY (user_id, role_code)
);

CREATE TABLE IF NOT EXISTS sys_role_permission (
  role_code VARCHAR(32) NOT NULL,
  permission_id BIGINT NOT NULL,
  PRIMARY KEY (role_code, permission_id)
);

CREATE TABLE IF NOT EXISTS login_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  account VARCHAR(32) NOT NULL,
  success TINYINT NOT NULL,
  ip VARCHAR(64),
  ua VARCHAR(255),
  fail_reason VARCHAR(64),
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS sys_config (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  cfg_key VARCHAR(64) NOT NULL,
  cfg_value VARCHAR(512) NOT NULL,
  remark VARCHAR(255),
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_cfg_key UNIQUE (cfg_key)
);

-- 演示账号占位：口令只从环境变量注入，schema 里不含任何明文与真实摘要。
-- 账号名与 user-service 演示数据（学生 20210001）和前端登录页按场景列出的账号一致。
-- 不写死 id：id 是自增，写死会在唯一键上引入第二处冲突源；角色关联改用 account 反查。
/* 演示账号：每业务场景一个普通账号（校园学生 / 企业员工 / 医院医护）+ 管理员。
 * 口令各自独立，只从环境变量注入（DEMO_PWD_CAMPUS / DEMO_PWD_ENTERPRISE /
 * DEMO_PWD_HOSPITAL / DEMO_PWD_ADMIN），启动时由 DemoAccountSeeder 重算覆盖。
 * 这里写的摘要只是占位，不代表任何真实口令；明文不进仓库。 */
MERGE INTO sys_user (account, student_id, password, name, role_code, scope_type, scope_value, scene_id, status, is_deleted) KEY(account) VALUES
  ('20210001', 20210001, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '张三', 'STUDENT', 'SELF', NULL, 'campus', 1, 0),
  ('10001', NULL, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '李老师', 'TEACHER', 'COLLEGE', '1', 'campus', 1, 0),
  ('20001', NULL, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '王辅导员', 'COUNSELOR', 'CLASS', '301', 'campus', 1, 0),
  ('admin', NULL, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '系统管理员', 'ADMIN', 'ALL', NULL, NULL, 1, 0),
  -- 企业员工与医院医护：普通账号，数据范围 SELF，scene_id 决定登录后落到哪个场景。
  -- 账号名与 demo 数据集的业务主键一致（employee 1001 / doctor 7001），
  -- 这样登录后「我的档案」「我的排班」查到的就是同一个人。
  ('1001', NULL, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '陈立', 'STUDENT', 'SELF', NULL, 'enterprise', 1, 0),
  ('7001', NULL, '$2a$10$MCNbkUvBtEWCJ13tGDdHaOsWPxMbS40GJw0W2rw9Mwx/eKU7K5TVa', '林医生', 'STUDENT', 'SELF', NULL, 'hospital', 1, 0)
;

-- 角色关联：只补没有关联的用户，重复执行不会产生重复行
INSERT INTO sys_user_role (user_id, role_code)
SELECT u.id, u.role_code FROM sys_user u
 WHERE NOT EXISTS (SELECT 1 FROM sys_user_role r WHERE r.user_id = u.id);

MERGE INTO sys_role (role_code, role_name, default_scope) KEY(role_code) VALUES
  ('STUDENT', '学生', 'SELF'), ('TEACHER', '教师', 'COLLEGE'),
  ('COUNSELOR', '辅导员', 'CLASS'), ('ADMIN', '管理员', 'ALL');

MERGE INTO sys_permission (code, name, service) KEY(code) VALUES
  ('user:profile:read', '查看本人资料', 'user'),
  ('user:profile:update', '更新本人资料', 'user'),
  ('user:portrait:self', '查看本人画像', 'user'),
  ('user:portrait:read', '查看他人画像', 'user'),
  ('user:portrait:config', '画像权重配置', 'user'),
  ('user:student:list', '学生列表', 'user'),
  ('user:behavior:write', '行为埋点', 'user'),
  ('user:warning:follow', '预警跟进', 'user'),
  ('auth:user:list', '用户管理列表', 'auth'),
  ('auth:user:status', '禁用/启用用户', 'auth'),
  ('auth:user:logout', '强制下线', 'auth'),
  ('auth:role:update', '角色权限配置', 'auth'),
  -- 实时预警与湖仓数据的权限点。缺这两个 code 时 ADMIN 虽然 scope=ALL 也拿不到：
  -- 下方 ADMIN 映射是按 sys_permission 全量展开的，权限点不存在就没有可授的项，
  -- 前端路由守卫 hasPerm 直接判 false 踢 403（预警中心、湖仓数据两页打不开）。
  ('realtime:warning:list', '查看实时预警', 'realtime'),
  ('data:overview', '查看数据总览', 'data'),
  -- 下面这批是 data-service 里 @PreAuthorize 实际校验的权限点（DataController）。
  -- 前端路由用的是不带后缀的 data:overview，后端查的是 data:overview:read，
  -- 两处口径都要有，否则页面能进、接口仍 403。
  ('data:overview:read', '数据概览读取', 'data'),
  ('data:job:read', '数据任务查看', 'data'),
  ('data:job:trigger', '数据任务触发', 'data'),
  ('data:quality:read', '数据质量查看', 'data'),
  ('data:dict:read', '数据字典查看', 'data'),
  ('data:ods:read', 'ODS 明细查看', 'data'),
  ('data:portrait:read', '画像数据查看', 'data'),
  ('analytics:export', '导出报表', 'analytics');

-- 角色-权限点映射：与数据库设计 §2.4 一致，演示账号登录后 perms 非空
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'STUDENT', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:profile:update','user:portrait:self','user:behavior:write')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='STUDENT' AND rp.permission_id=sys_permission.id);

INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'COUNSELOR', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:portrait:read','user:student:list','user:warning:follow','user:behavior:write',
   'realtime:warning:list')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='COUNSELOR' AND rp.permission_id=sys_permission.id);

INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'TEACHER', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:portrait:read','user:student:list','user:behavior:write',
   'data:overview','data:overview:read')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='TEACHER' AND rp.permission_id=sys_permission.id);

INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'ADMIN', p.id FROM sys_permission p
 WHERE NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='ADMIN' AND rp.permission_id=p.id);