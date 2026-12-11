-- 清理可观测面板验证数据。只删 tenant_id='t12probe' 的行，不碰真实数据。
-- 与 seed-probe.sql 成对使用；--keep 模式下手工执行本文件。
DELETE FROM event_log       WHERE tenant_id = 't12probe';
DELETE FROM graph_sync_log  WHERE tenant_id = 't12probe';
DELETE FROM event_dup_count WHERE tenant_id = 't12probe';
DELETE FROM audit_operation WHERE tenant_id = 't12probe';
