-- 4 个演示账号（学生/教师/辅导员/管理员）+ 角色与权限点（PostgreSQL 版，§103 任务1）
-- 用法：psql -h $PG_HOST -p $PG_PORT -U $PG_USER -d campus_auth -f deploy/db/04-demo-user.sql
-- 说明：密码统一为演示口令的 BCrypt(cost=10) 摘要，明文不进仓库。
-- 幂等：全部 ON CONFLICT，可重复执行。

INSERT INTO sys_user (account, student_id, password, name, role_code, scope_type, scope_value, status, is_deleted) VALUES
  ('20210001', 20210001, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '张三', 'STUDENT', 'SELF', NULL, 1, 0),
  ('10001', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '李老师', 'TEACHER', 'COLLEGE', '1', 1, 0),
  ('20001', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '王辅导员', 'COUNSELOR', 'CLASS', '301', 1, 0),
  ('admin', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '系统管理员', 'ADMIN', 'ALL', NULL, 1, 0)
ON CONFLICT (account) DO UPDATE SET password = EXCLUDED.password, name = EXCLUDED.name,
  student_id = EXCLUDED.student_id, role_code = EXCLUDED.role_code;

INSERT INTO sys_role (role_code, role_name, default_scope) VALUES
  ('STUDENT', '学生', 'SELF'), ('TEACHER', '教师', 'COLLEGE'),
  ('COUNSELOR', '辅导员', 'CLASS'), ('ADMIN', '管理员', 'ALL')
ON CONFLICT (role_code) DO UPDATE SET role_name = EXCLUDED.role_name;

INSERT INTO sys_permission (code, name, service) VALUES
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
  ('realtime:warning:list', '查看实时预警', 'realtime'),
  ('data:overview', '查看数据总览', 'data'),
  ('data:overview:read', '数据概览读取', 'data'),
  ('data:job:read', '数据任务查看', 'data'),
  ('data:job:trigger', '数据任务触发', 'data'),
  ('data:quality:read', '数据质量查看', 'data'),
  ('data:dict:read', '数据字典查看', 'data'),
  ('data:ods:read', 'ODS 明细查看', 'data'),
  ('data:portrait:read', '画像数据查看', 'data')
ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name;


-- ---------------------------------------------------------------------------
-- 企业域与医院域的业务账号
--
-- 为什么需要：三个业务域共用同一套引擎，但账号是按业务域区分身份的。
-- 只给校园账号时，切到企业或医院场景就没有对应角色能登录，页面看起来像「功能没做」，
-- 实际是「没有这个域的人」。
--
-- 为什么只加 1 个管理员：admin 的 scene_id 为空，是跨场景通用的平台管理员。
-- 三个域各建一个管理员只会增加维护成本——权限完全相同，登录后看到的还是同一套后台。
-- 业务身份按域分开（员工/医生），平台身份只留一个。
--
-- 口令与上面四个账号相同（同一个 BCrypt 摘要），明文不进仓库。
INSERT INTO sys_user (account, student_id, password, name, role_code, scope_type, scope_value, scene_id, status, is_deleted) VALUES
  ('1001', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '陈立', 'EMPLOYEE', 'ALL', NULL, 'enterprise', 1, 0),
  ('1002', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '周敏', 'EMPLOYEE', 'ALL', NULL, 'enterprise', 1, 0),
  ('7001', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '医生7001', 'DOCTOR', 'ALL', NULL, 'hospital', 1, 0),
  ('7002', NULL, '$2a$10$uhB0CpRcGQtYfI2BpgKd/es3mVmwUNKgLcWlnAG/QaRt6gruaPHH2', '医生7002', 'DOCTOR', 'ALL', NULL, 'hospital', 1, 0)
ON CONFLICT (account) DO UPDATE SET password = EXCLUDED.password, name = EXCLUDED.name,
  role_code = EXCLUDED.role_code, scene_id = EXCLUDED.scene_id;

INSERT INTO sys_role (role_code, role_name, default_scope) VALUES
  ('EMPLOYEE', '企业员工', 'ALL'), ('DOCTOR', '医护人员', 'ALL')
ON CONFLICT (role_code) DO UPDATE SET role_name = EXCLUDED.role_name;

INSERT INTO sys_user_role (user_id, role_code)
SELECT u.id, u.role_code FROM sys_user u
 WHERE NOT EXISTS (SELECT 1 FROM sys_user_role r WHERE r.user_id = u.id);

INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'STUDENT', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:profile:update','user:portrait:self','user:behavior:write')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='STUDENT' AND rp.permission_id=sys_permission.id);
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'COUNSELOR', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:portrait:read','user:student:list','user:warning:follow','user:behavior:write','realtime:warning:list')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='COUNSELOR' AND rp.permission_id=sys_permission.id);
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'TEACHER', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:portrait:read','user:student:list','user:behavior:write','data:overview','data:overview:read')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='TEACHER' AND rp.permission_id=sys_permission.id);
/* 企业员工与医护的权限。
 *
 * 这两个角色是「三场景隔离」改造时新增的角色码（账号用 EMPLOYEE / DOCTOR
 * 区分业务场景），但当时只加了 sys_role 的一行，没有配 sys_role_permission。
 * 后果是所有带 @PreAuthorize 的接口对这两个角色一律 403：
 * 企业/医院账号连「我的档案」都打不开，页面提示「账号资料接口没返回」。
 * 这类缺失不会在启动日志里报错，只有真的用企业/医院账号登录才会暴露。
 *
 * 授权口径：与 STUDENT 同级的「读改自己资料」+ 大屏只读。
 * 不给 user:portrait:read —— 那是看学生画像的权限，企业/医院场景没有对应实体。 */
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'EMPLOYEE', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:profile:update','data:overview','data:overview:read')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='EMPLOYEE' AND rp.permission_id=sys_permission.id);
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'DOCTOR', id FROM sys_permission WHERE code IN
  ('user:profile:read','user:profile:update','data:overview','data:overview:read')
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='DOCTOR' AND rp.permission_id=sys_permission.id);
INSERT INTO sys_role_permission (role_code, permission_id)
SELECT 'ADMIN', p.id FROM sys_permission p
 WHERE NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_code='ADMIN' AND rp.permission_id=p.id);
