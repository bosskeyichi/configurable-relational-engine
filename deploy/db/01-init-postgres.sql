-- PostgreSQL 18 初始化脚本（§103 任务1：MySQL → PostgreSQL + pgvector）
-- 用法：psql -h $PG_HOST -p $PG_PORT -U $PG_USER -d postgres -f deploy/db/01-schema-postgres.sql
-- 凭证只从环境变量/PG 自身认证读取，本文件不含任何密码。
-- 说明：本脚本用 ON CONFLICT 表达幂等 upsert（PostgreSQL 原生），
--       MySQL 的 ON DUPLICATE KEY UPDATE 语法已全部移除。

CREATE EXTENSION IF NOT EXISTS vector;

-- 建库必须写成幂等块：PostgreSQL 的 CREATE DATABASE 不支持 IF NOT EXISTS，
-- 裸写的话只要有一个库已存在就报错，而 docker-entrypoint 执行 init 脚本时
-- 遇到错误会中断后续语句。实测踩过：只建出 campus_auth，其余 9 个库全缺，
-- 所有下游服务启动即报 database "campus_graph" does not exist 并无限重启。
DO $$
DECLARE
  db text;
BEGIN
  FOREACH db IN ARRAY ARRAY[
    'campus_auth','campus_user','campus_graph','campus_ai','campus_realtime',
    'campus_notify','campus_file','campus_analytics','campus_data','campus_readonly'
  ] LOOP
    IF NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = db) THEN
      EXECUTE format('CREATE DATABASE %I', db);
    END IF;
  END LOOP;
END
$$;
