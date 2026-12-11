-- =====================================================================
-- Hudi 外表 DDL（Spark SQL；仅在 sink=hudi 时执行，local/MySQL 档不需要）
-- 依据：docs/数据库设计.md §11 Hudi 湖仓表结构（10 张表）
-- 路径：s3a://campus-lake/warehouse/<layer>/<table>/
-- 参数：COW / recordkey / precombine / partition=dt / metadata / cleaner 保留 3 版本
-- =====================================================================

CREATE TABLE IF NOT EXISTS ods_consume (
  id BIGINT, student_id BIGINT, amount DECIMAL(10,2), merchant STRING, merchant_type STRING,
  consume_at TIMESTAMP, created_at TIMESTAMP, ts TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='id', preCombineField='ts',
  hoodie.table.name='ods_consume',
  hoodie.datasource.write.partitionpath.field='dt',
  hoodie.metadata.enable='true', hoodie.compact.inline='true',
  hoodie.cleaner.policy='KEEP_LATEST_FILE_VERSIONS', hoodie.cleaner.fileversions.retained='3')
LOCATION 's3a://campus-lake/warehouse/ods/ods_consume';

CREATE TABLE IF NOT EXISTS ods_borrow (
  id BIGINT, student_id BIGINT, book_id BIGINT, book_name STRING, category STRING,
  borrow_at TIMESTAMP, return_at TIMESTAMP, created_at TIMESTAMP, ts TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='id', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt', hoodie.metadata.enable='true')
LOCATION 's3a://campus-lake/warehouse/ods/ods_borrow';

CREATE TABLE IF NOT EXISTS ods_lib_gate (
  id BIGINT, student_id BIGINT, gate_at TIMESTAMP, ts TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='id', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/ods/ods_lib_gate';

CREATE TABLE IF NOT EXISTS ods_score (
  id BIGINT, student_id BIGINT, course_id BIGINT, course_name STRING, teacher_id BIGINT,
  term STRING, score DECIMAL(5,2), credit DECIMAL(3,1), is_fail TINYINT,
  created_at TIMESTAMP, ts TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='id', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/ods/ods_score';

CREATE TABLE IF NOT EXISTS dwd_student_daily_consume (
  student_id BIGINT, dt STRING, consume_cnt INT, consume_amt DECIMAL(12,2), ts TIMESTAMP
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='student_id,dt', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/dwd/dwd_student_daily_consume';

CREATE TABLE IF NOT EXISTS dwd_course_score_fact (
  student_id BIGINT, course_id BIGINT, term STRING, score DECIMAL(5,2), credit DECIMAL(3,1),
  is_fail TINYINT, teacher_id BIGINT, ts TIMESTAMP
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='student_id,course_id,term', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='term')
LOCATION 's3a://campus-lake/warehouse/dwd/dwd_course_score_fact';

CREATE TABLE IF NOT EXISTS dws_student_portrait (
  student_id BIGINT, interest_tags STRING, activity_level STRING, potential_score DECIMAL(5,2),
  score_component DECIMAL(5,2), borrow_component DECIMAL(5,2), course_breadth_component DECIMAL(5,2),
  club_component DECIMAL(5,2), honor_component DECIMAL(5,2), fail_course_count INT, gpa DECIMAL(4,2),
  consume_avg_30d DECIMAL(10,2), borrow_count_90d INT, lib_gate_count_30d INT, login_count_30d INT,
  activity_raw DECIMAL(5,4), data_as_of TIMESTAMP, algo_version STRING, updated_at TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='student_id', preCombineField='updated_at',
  hoodie.datasource.write.partitionpath.field='dt', hoodie.metadata.enable='true')
LOCATION 's3a://campus-lake/warehouse/dws/dws_student_portrait';

CREATE TABLE IF NOT EXISTS dws_course_popularity (
  course_id BIGINT, course_name STRING, select_cnt INT, avg_score DECIMAL(5,2), ts TIMESTAMP, dt STRING
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='course_id', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/dws/dws_course_popularity';

CREATE TABLE IF NOT EXISTS ads_screen_daily (
  dt STRING, metric_key STRING, metric_value DECIMAL(16,2), ts TIMESTAMP
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='dt,metric_key', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/ads/ads_screen_daily';

CREATE TABLE IF NOT EXISTS ads_warning_candidate (
  student_id BIGINT, dt STRING, rule_code STRING, amount_sum DECIMAL(10,2), days INT, ts TIMESTAMP
) USING hudi
TBLPROPERTIES (type='cow', primaryKey='student_id,dt', preCombineField='ts',
  hoodie.datasource.write.partitionpath.field='dt')
LOCATION 's3a://campus-lake/warehouse/ads/ads_warning_candidate';
