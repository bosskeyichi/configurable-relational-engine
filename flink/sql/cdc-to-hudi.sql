-- =====================================================================
-- Flink CDC 入湖作业（T4b）
-- 链路：PostgreSQL 逻辑复制(campus_data.ods_consume/ods_borrow/ods_lib_gate/ods_score)
--       → Flink CDC Source → Kafka（campus.cdc.*）
--       → Hudi（s3a://campus-lake/ods/<table>，COW + precombine=ts）
--
-- 源库从 MySQL 换成 PostgreSQL 的原因
--   后端 data-service / user-service 与 Spark 批处理都读 PG 的 campus_data，
--   MySQL 那份同名库是历史遗留。CDC 源还留在 MySQL，等于最新的增量只进 MySQL，
--   而全量分析与在线读取走 PG——增量与全量走两个库，数据必然分叉。
--   换成 PG 后，CDC 增量、Spark 全量、后端读取三条路落在同一个库上。
--
-- PG 侧前置条件（缺一个作业就起不来，scripts/cdc-up.sh 会逐条自检）
--   1. postgresql.conf 里 wal_level = logical，改完必须重启 PG（reload 不生效）
--   2. 建 publication：CREATE PUBLICATION campus_cdc FOR TABLE <四张 ods 表>
--   3. 复制账号要有 REPLICATION 与 LOGIN 权限
--   4. 每张表一个 slot（slot.name 必须唯一，否则第二个作业会抢同一个槽）
--
-- 口令不写进本文件：password 处是 __CDC_PASSWORD__ 占位符，
-- 由 scripts/cdc-up.sh 在提交前从环境变量替换。仓库里不出现真实口令。
-- SLA：P95 ≤ 60s（ADR-05），checkpoint 60s + EXACTLY_ONCE
--
-- 运行方式（见 flink/bin/run-cdc.sh）：
--   flink run -c org.apache.flink.table.client.SqlClient ... -f cdc-to-hudi.sql
--   或：sql-client.sh -f /opt/flink/sql/cdc-to-hudi.sql
--
-- 依赖 jar（lib/）：
--   flink-sql-connector-postgres-cdc-3.1.1.jar（替换原来的 mysql-cdc 连接器）
--   flink-sql-connector-kafka-3.0.2-1.17.jar
--   hudi-flink1.17-bundle-0.15.0.jar
--   flink-connector-hive / hadoop-aws + aws-java-sdk-bundle（S3 或本地 fs）
-- =====================================================================

SET 'execution.checkpointing.interval' = '60s';
SET 'execution.checkpointing.mode' = 'EXACTLY_ONCE';
SET 'execution.checkpointing.timeout' = '10min';
SET 'execution.checkpointing.min-pause' = '10s';
SET 'state.backend' = 'rocksdb';
SET 'state.backend.incremental' = 'true';
SET 'execution.checkpointing.externalized-checkpoint-retention' = 'RETAIN_ON_CANCELLATION';
SET 'restart-strategy' = 'fixed-delay';
SET 'restart-strategy.fixed-delay.attempts' = '10';
SET 'restart-strategy.fixed-delay.delay' = '10s';
SET 'table.local-time-zone' = 'Asia/Shanghai';
SET 'parallelism.default' = '2';

-- ---------------------------------------------------------------- 1. 消费流水 → Kafka
CREATE TABLE src_consume (
  id            BIGINT,
  student_id    BIGINT,
  amount        DECIMAL(10,2),
  merchant      STRING,
  merchant_type STRING,
  consume_at    TIMESTAMP(3),
  created_at    TIMESTAMP(3),
  ts            TIMESTAMP(3) METADATA FROM 'op_ts' VIRTUAL,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'postgres-cdc',
  'hostname' = 'postgres',
  'port' = '5432',
  'username' = 'campus_cdc',
  'password' = '__CDC_PASSWORD__',
  'database-name' = 'campus_data',
  'schema-name' = 'public',
  'table-name' = 'public.ods_consume',
  'slot.name' = 'campus_cdc_consume',
  'decoding.plugin.name' = 'pgoutput',
  'scan.startup.mode' = 'initial',
  'scan.incremental.snapshot.enabled' = 'true',
  'server-time-zone' = 'Asia/Shanghai'
);

CREATE TABLE kafka_consume (
  id            BIGINT,
  student_id    BIGINT,
  amount        DECIMAL(10,2),
  merchant      STRING,
  merchant_type STRING,
  consume_at    TIMESTAMP(3),
  created_at    TIMESTAMP(3),
  ts            TIMESTAMP(3)
) WITH (
  'connector' = 'kafka',
  'topic' = 'campus.cdc.consume',
  'properties.bootstrap.servers' = 'kafka:9092',
  'properties.group.id' = 'flink-cdc-consume',
  'format' = 'json',
  'json.timestamp-format.standard' = 'SQL',
  'sink.partitioner' = 'fixed',
  'sink.delivery-guarantee' = 'exactly-once',
  'sink.transactional-id-prefix' = 'cdc-consume'
);

INSERT INTO kafka_consume
SELECT id, student_id, amount, merchant, merchant_type, consume_at, created_at, ts FROM src_consume;

-- ---------------------------------------------------------------- 2. 借阅 → Kafka
CREATE TABLE src_borrow (
  id          BIGINT,
  student_id  BIGINT,
  book_id     BIGINT,
  book_name   STRING,
  category    STRING,
  borrow_at   TIMESTAMP(3),
  return_at   TIMESTAMP(3),
  created_at  TIMESTAMP(3),
  ts          TIMESTAMP(3) METADATA FROM 'op_ts' VIRTUAL,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'postgres-cdc',
  'hostname' = 'postgres',
  'port' = '5432',
  'username' = 'campus_cdc',
  'password' = '__CDC_PASSWORD__',
  'database-name' = 'campus_data',
  'schema-name' = 'public',
  'table-name' = 'public.ods_borrow',
  'slot.name' = 'campus_cdc_borrow',
  'decoding.plugin.name' = 'pgoutput',
  'scan.startup.mode' = 'initial',
  'scan.incremental.snapshot.enabled' = 'true',
  'server-time-zone' = 'Asia/Shanghai'
);

CREATE TABLE kafka_borrow (
  id BIGINT, student_id BIGINT, book_id BIGINT, book_name STRING, category STRING,
  borrow_at TIMESTAMP(3), return_at TIMESTAMP(3), created_at TIMESTAMP(3), ts TIMESTAMP(3)
) WITH (
  'connector' = 'kafka', 'topic' = 'campus.cdc.borrow',
  'properties.bootstrap.servers' = 'kafka:9092',
  'properties.group.id' = 'flink-cdc-borrow',
  'format' = 'json', 'json.timestamp-format.standard' = 'SQL',
  'sink.partitioner' = 'fixed'
);

INSERT INTO kafka_borrow
SELECT id, student_id, book_id, book_name, category, borrow_at, return_at, created_at, ts FROM src_borrow;

-- ---------------------------------------------------------------- 3. 入馆门禁 → Kafka（预警低消费/入馆关联）
CREATE TABLE src_lib_gate (
  id         BIGINT,
  student_id BIGINT,
  gate_at    TIMESTAMP(3),
  ts         TIMESTAMP(3) METADATA FROM 'op_ts' VIRTUAL,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'postgres-cdc',
  'hostname' = 'postgres',
  'port' = '5432',
  'username' = 'campus_cdc',
  'password' = '__CDC_PASSWORD__',
  'database-name' = 'campus_data',
  'schema-name' = 'public',
  'table-name' = 'public.ods_lib_gate',
  'slot.name' = 'campus_cdc_lib_gate',
  'decoding.plugin.name' = 'pgoutput',
  'scan.startup.mode' = 'initial',
  'scan.incremental.snapshot.enabled' = 'true',
  'server-time-zone' = 'Asia/Shanghai'
);

CREATE TABLE kafka_lib_gate (
  id BIGINT, student_id BIGINT, gate_at TIMESTAMP(3), ts TIMESTAMP(3)
) WITH (
  'connector' = 'kafka', 'topic' = 'campus.cdc.lib_gate',
  'properties.bootstrap.servers' = 'kafka:9092',
  'properties.group.id' = 'flink-cdc-gate',
  'format' = 'json', 'json.timestamp-format.standard' = 'SQL',
  'sink.partitioner' = 'fixed'
);

INSERT INTO kafka_lib_gate SELECT id, student_id, gate_at, ts FROM src_lib_gate;

-- ---------------------------------------------------------------- 4. 成绩 → Kafka（画像 T+1 来源）
CREATE TABLE src_score (
  id          BIGINT,
  student_id  BIGINT,
  course_id   BIGINT,
  course_name STRING,
  teacher_id  BIGINT,
  term        STRING,
  score       DECIMAL(5,2),
  credit      DECIMAL(3,1),
  is_fail     TINYINT,
  created_at  TIMESTAMP(3),
  ts          TIMESTAMP(3) METADATA FROM 'op_ts' VIRTUAL,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'postgres-cdc',
  'hostname' = 'postgres',
  'port' = '5432',
  'username' = 'campus_cdc',
  'password' = '__CDC_PASSWORD__',
  'database-name' = 'campus_data',
  'schema-name' = 'public',
  'table-name' = 'public.ods_score',
  'slot.name' = 'campus_cdc_score',
  'decoding.plugin.name' = 'pgoutput',
  'scan.startup.mode' = 'initial',
  'scan.incremental.snapshot.enabled' = 'true',
  'server-time-zone' = 'Asia/Shanghai'
);

CREATE TABLE kafka_score (
  id BIGINT, student_id BIGINT, course_id BIGINT, course_name STRING, teacher_id BIGINT,
  term STRING, score DECIMAL(5,2), credit DECIMAL(3,1), is_fail TINYINT,
  created_at TIMESTAMP(3), ts TIMESTAMP(3)
) WITH (
  'connector' = 'kafka', 'topic' = 'campus.cdc.score',
  'properties.bootstrap.servers' = 'kafka:9092',
  'properties.group.id' = 'flink-cdc-score',
  'format' = 'json', 'json.timestamp-format.standard' = 'SQL',
  'sink.partitioner' = 'fixed'
);

INSERT INTO kafka_score
SELECT id, student_id, course_id, course_name, teacher_id, term, score, credit, is_fail, created_at, ts
FROM src_score;

-- =====================================================================
-- 5. Kafka → Hudi（ODS 层，COW，recordkey=id，precombine=ts，partition=dt）
--    dt 由 ts 派生，保证同一行多次变更按 ts 取最新（幂等去重）
-- =====================================================================
CREATE TABLE hudi_consume (
  id BIGINT, student_id BIGINT, amount DECIMAL(10,2), merchant STRING,
  merchant_type STRING, consume_at TIMESTAMP(3), created_at TIMESTAMP(3),
  ts TIMESTAMP(3), dt STRING,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'hudi',
  'path' = 's3a://campus-lake/warehouse/ods/ods_consume',
  'table.type' = 'COPY_ON_WRITE',
  'hoodie.datasource.write.recordkey.field' = 'id',
  'hoodie.datasource.write.precombine.field' = 'ts',
  'partition.path.field' = 'dt',
  'write.precombine' = 'true',
  'write.operation' = 'upsert',
  'write.tasks' = '2',
  'compaction.tasks' = '1',
  'compaction.async.enabled' = 'false',
  'hoodie.cleaner.policy' = 'KEEP_LATEST_FILE_VERSIONS',
  'hoodie.cleaner.fileversions.retained' = '3',
  'hoodie.metadata.enable' = 'true',
  'index.type' = 'FLINK_STATE',
  'sink.shuffle-by-partition.enable' = 'true'
);

INSERT INTO hudi_consume
SELECT id, student_id, amount, merchant, merchant_type, consume_at, created_at, ts,
       DATE_FORMAT(ts, 'yyyy-MM-dd') AS dt
FROM kafka_consume;

CREATE TABLE hudi_borrow (
  id BIGINT, student_id BIGINT, book_id BIGINT, book_name STRING, category STRING,
  borrow_at TIMESTAMP(3), return_at TIMESTAMP(3), created_at TIMESTAMP(3),
  ts TIMESTAMP(3), dt STRING,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'hudi',
  'path' = 's3a://campus-lake/warehouse/ods/ods_borrow',
  'table.type' = 'COPY_ON_WRITE',
  'hoodie.datasource.write.recordkey.field' = 'id',
  'hoodie.datasource.write.precombine.field' = 'ts',
  'partition.path.field' = 'dt',
  'write.precombine' = 'true',
  'write.operation' = 'upsert',
  'index.type' = 'FLINK_STATE'
);

INSERT INTO hudi_borrow
SELECT id, student_id, book_id, book_name, category, borrow_at, return_at, created_at, ts,
       DATE_FORMAT(ts, 'yyyy-MM-dd') AS dt
FROM kafka_borrow;

CREATE TABLE hudi_lib_gate (
  id BIGINT, student_id BIGINT, gate_at TIMESTAMP(3), ts TIMESTAMP(3), dt STRING,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'hudi',
  'path' = 's3a://campus-lake/warehouse/ods/ods_lib_gate',
  'table.type' = 'COPY_ON_WRITE',
  'hoodie.datasource.write.recordkey.field' = 'id',
  'hoodie.datasource.write.precombine.field' = 'ts',
  'partition.path.field' = 'dt',
  'write.precombine' = 'true',
  'write.operation' = 'upsert'
);

INSERT INTO hudi_lib_gate
SELECT id, student_id, gate_at, ts, DATE_FORMAT(ts, 'yyyy-MM-dd') AS dt FROM kafka_lib_gate;

CREATE TABLE hudi_score (
  id BIGINT, student_id BIGINT, course_id BIGINT, course_name STRING, teacher_id BIGINT,
  term STRING, score DECIMAL(5,2), credit DECIMAL(3,1), is_fail TINYINT,
  created_at TIMESTAMP(3), ts TIMESTAMP(3), dt STRING,
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector' = 'hudi',
  'path' = 's3a://campus-lake/warehouse/ods/ods_score',
  'table.type' = 'COPY_ON_WRITE',
  'hoodie.datasource.write.recordkey.field' = 'id',
  'hoodie.datasource.write.precombine.field' = 'ts',
  'partition.path.field' = 'dt',
  'write.precombine' = 'true',
  'write.operation' = 'upsert'
);

INSERT INTO hudi_score
SELECT id, student_id, course_id, course_name, teacher_id, term, score, credit, is_fail,
       created_at, ts, DATE_FORMAT(ts, 'yyyy-MM-dd') AS dt
FROM kafka_score;
