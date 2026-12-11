-- 可观测面板验证用的临时数据。
--
-- 为什么要造数：四张表在干净库里都是空的，空库上跑任何查询都返回 0 行，
-- 于是"查询写错了"与"确实没异常"在输出上完全一样。造数后仍返回 0 行，才是查询有问题。
--
-- 全部行带 tenant_id='t12probe'，清理按此过滤，不碰真实数据。
-- 时间语义按生产链路造：occurred_at 是上游事件发生时间，created_at 是落库时间，
-- 正常 created_at >= occurred_at，两者之差即同步延迟。
BEGIN;

DELETE FROM event_log       WHERE tenant_id = 't12probe';
DELETE FROM graph_sync_log  WHERE tenant_id = 't12probe';
DELETE FROM event_dup_count WHERE tenant_id = 't12probe';
DELETE FROM audit_operation WHERE tenant_id = 't12probe';

-- event_log：三种状态齐全。detail 文本按 graph-service BizException 的真实构造写
-- （super(errorCode.getMsg() + "：" + detail)），面板的错误码映射按此前缀匹配。
INSERT INTO event_log (tenant_id, event_key, scene_id, event_type, occurred_at, status, trace_id, detail, created_at, updated_at) VALUES
 ('t12probe', repeat('a',64), 'campus', 'CONSUME',  now() - interval '3 min 10 sec', 'APPLIED', 'tr-1', NULL, now() - interval '3 min', now() - interval '2 min 59 sec'),
 ('t12probe', repeat('b',64), 'campus', 'CONSUME',  now() - interval '3 min 5 sec',  'APPLIED', 'tr-2', NULL, now() - interval '3 min', now() - interval '2 min 58 sec'),
 ('t12probe', repeat('c',64), 'campus', 'LIB_GATE', now() - interval '2 min 2 sec',  'FAILED',  'tr-3', '参数不合法：nodeType 不能为空', now() - interval '2 min', now() - interval '2 min'),
 ('t12probe', repeat('d',64), 'campus', 'LIB_GATE', now() - interval '2 min 1 sec',  'FAILED',  'tr-4', '参数不合法：未知关系类型 FRIEND', now() - interval '2 min', now() - interval '2 min'),
 ('t12probe', repeat('e',64), 'campus', 'LIB_GATE', now() - interval '2 min',        'FAILED',  'tr-5', '参数不合法：未知关系类型 FRIEND', now() - interval '2 min', now() - interval '2 min'),
 -- 卡死样本：created_at 早于 5 分钟阈值，status 仍停在 PENDING
 ('t12probe', repeat('f',64), 'runners','ORDER',    now() - interval '30 min 3 sec', 'PENDING', 'tr-6', NULL, now() - interval '30 min', now() - interval '30 min'),
 ('t12probe', repeat('g',64), 'runners','ORDER',    now() - interval '10 sec',       'PENDING', 'tr-7', NULL, now() - interval '8 sec',  now() - interval '8 sec');

-- graph_sync_log：成功/失败混合，两种 source，一条 BATCH（scene_id 为空的真实形态）
INSERT INTO graph_sync_log (tenant_id, op, node_type, node_id, edge_count, source, scene_id, success, error, created_at) VALUES
 ('t12probe','UPSERT','Student',20210001,3,'KAFKA','campus',1,NULL, now() - interval '3 min'),
 ('t12probe','UPSERT','Student',20210002,2,'KAFKA','campus',1,NULL, now() - interval '3 min'),
 ('t12probe','UPSERT','Student',20210003,0,'KAFKA','campus',0,'参数不合法：nodeType 不能为空', now() - interval '2 min'),
 ('t12probe','UPSERT','Student',20210004,0,'KAFKA','campus',0,'参数不合法：未知关系类型 FRIEND', now() - interval '2 min'),
 ('t12probe','UPSERT','Student',20210005,0,'KAFKA','campus',0,'参数不合法：未知关系类型 FRIEND', now() - interval '2 min'),
 ('t12probe','DELETE','Student',20210006,0,'HTTP','campus',1,NULL, now() - interval '2 min'),
 ('t12probe','BATCH','ALL',NULL,120,'BATCH',NULL,1,NULL, now() - interval '1 min'),
 ('t12probe','UPSERT','Runner',30001,1,'KAFKA','runners',1,NULL, now() - interval '1 min'),
 ('t12probe','UPSERT','Student',20210007,0,'KAFKA','campus',0,'服务内部错误：图同步失败：Neo4j 连接超时', now() - interval '1 min');

-- event_dup_count：分钟桶，制造明显的重复投递尖峰
INSERT INTO event_dup_count (tenant_id, scene_id, event_type, minute_bucket, cnt) VALUES
 ('t12probe','campus','CONSUME', date_trunc('minute', now() - interval '3 min'), 12),
 ('t12probe','campus','CONSUME', date_trunc('minute', now() - interval '2 min'), 7),
 ('t12probe','campus','LIB_GATE', date_trunc('minute', now() - interval '2 min'), 3),
 ('t12probe','runners','ORDER',  date_trunc('minute', now() - interval '1 min'), 25);

-- audit_operation：回放记录，detail 里带 skipped 计数（回放工具只落总数，不落单条原因）
INSERT INTO audit_operation (tenant_id, op, scene_id, window_from, window_to, mode, scanned, affected, operator, detail, created_at) VALUES
 ('t12probe','REPLAY','campus', now() - interval '2 hour', now() - interval '1 hour', 'dry-run', 40, 25, 'ops-a',
  'scanned=40 replayed=0 wouldReplay=25 skipped=12 failed=3', now() - interval '30 min'),
 ('t12probe','REPLAY','campus', now() - interval '2 hour', now() - interval '1 hour', 'apply',   40, 25, 'ops-a',
  'scanned=40 replayed=25 wouldReplay=25 skipped=12 failed=3', now() - interval '25 min'),
 ('t12probe','RESET_FAILED',NULL, NULL, NULL, 'apply', 1, 1, 'ops-b', NULL, now() - interval '20 min');

COMMIT;
