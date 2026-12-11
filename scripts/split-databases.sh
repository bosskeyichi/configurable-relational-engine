#!/usr/bin/env bash
# 三场景分库迁移（B3）
#
# 三类库按场景拆开：campus_data_* / campus_graph_* / campus_realtime_*
# 基础设施库（auth/notify/file/analytics/ai）不动——登录必须先查账号，
# 账号库分场景会死锁；消息靠 scene_id 列隔离，WS 连接本身是全局长连接。
#
# 幂等：目标表已存在则跳过该表迁移。
set -uo pipefail

SCENES=(campus enterprise hospital)

say(){ echo "[$(date +%H:%M:%S)] $*"; }

# ---------- 1. 建库 ----------
for sc in "${SCENES[@]}"; do
  for base in data graph realtime; do
    db="campus_${base}_${sc}"
    exists=$(docker exec campus-postgres psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname='$db'" | tr -d "[:space:]")
    if [ "$exists" != "1" ]; then
      docker exec campus-postgres psql -U postgres -c "CREATE DATABASE $db" >/dev/null 2>&1
      say "建库 $db"
    fi
  done
done

# ---------- 2. campus_data 按表分组迁移 ----------
CAMPUS_TABLES="ods_student ods_course ods_score ods_club ods_club_member ods_dorm ods_dorm_assign ods_consume ods_borrow ods_lib_gate ods_course_selection ods_honor data_quality_report lake_job demo_dept demo_course demo_club demo_consume_daily demo_borrow_cat demo_score_stat demo_warning_stat"
ENT_TABLES="ent_department ent_employee ent_project"
HOS_TABLES="hos_clinic_dept hos_doctor hos_patient hos_visit hos_prescription"

migrate_tables(){
  local db="$1" tables="$2" t n
  for t in $tables; do
    n=$(docker exec campus-postgres psql -U postgres -d "$db" -tAc \
      "SELECT count(*) FROM information_schema.tables WHERE table_name='$t' AND table_schema='public'" | tr -d "[:space:]")
    if [ "$n" = "0" ]; then
      docker exec campus-postgres pg_dump -U postgres -d campus_data -t "$t" --no-owner --no-acl \
        | docker exec -i campus-postgres psql -U postgres -d "$db" >/dev/null 2>&1
    fi
  done
  say "基表迁移完成 $db"
}

migrate_tables campus_data_campus "$CAMPUS_TABLES"
migrate_tables campus_data_enterprise "$ENT_TABLES"
migrate_tables campus_data_hospital "$HOS_TABLES"

# ---------- 3. campus_data 视图按引用表分组重建 ----------
copy_view(){
  local db="$1" v="$2" sql
  sql=$(docker exec campus-postgres psql -U postgres -d campus_data -tAc \
    "SELECT pg_get_viewdef('$v'::regclass, true)" 2>/dev/null)
  [ -z "$sql" ] && return 0
  printf "CREATE OR REPLACE VIEW %s AS %s;" "$v" "$sql" \
    | docker exec -i campus-postgres psql -U postgres -d "$db" >/dev/null 2>&1
}

for v in v_student_portrait v_course_popularity v_club_stats v_dept_stats v_consume_daily v_borrow_category v_score_stats v_club_member_detail v_warning_stats; do
  copy_view campus_data_campus "$v"
done
for v in v_employee_profile v_dept_employee_stats v_project_stats; do
  copy_view campus_data_enterprise "$v"
done
for v in v_patient_profile v_dept_patient_stats v_doctor_profile; do
  copy_view campus_data_hospital "$v"
done
say "视图重建完成"

# ---------- 4. campus_graph 按 scene_id 拆行 ----------
GRAPH_TABLES="algo_result community_label graph_sync_log event_log event_dup_count audit_operation"
for sc in "${SCENES[@]}"; do
  db="campus_graph_$sc"
  for t in $GRAPH_TABLES; do
    n=$(docker exec campus-postgres psql -U postgres -d "$db" -tAc \
      "SELECT count(*) FROM information_schema.tables WHERE table_name='$t' AND table_schema='public'" | tr -d "[:space:]")
    [ "$n" != "0" ] && continue
    docker exec campus-postgres pg_dump -U postgres -d campus_graph -t "$t" --schema-only --no-owner --no-acl \
      | docker exec -i campus-postgres psql -U postgres -d "$db" >/dev/null 2>&1
    docker exec campus-postgres psql -U postgres -d campus_graph -c \
      "\copy (SELECT * FROM $t WHERE scene_id='$sc') TO '/tmp/mig_${t}.csv' CSV" >/dev/null 2>&1
    docker exec campus-postgres psql -U postgres -d "$db" -c \
      "\copy $t FROM '/tmp/mig_${t}.csv' CSV" >/dev/null 2>&1
  done
  say "图库迁移完成 $db"
done

# ---------- 5. campus_realtime 拆三库 ----------
# 表本身没有 scene_id（预警规则/入馆/指标都是校园口径）。加列后原数据归 campus，
# 企业/医院建空表：服务端路由过去能查到结构，接入时直接写即可。
for sc in "${SCENES[@]}"; do
  db="campus_realtime_$sc"
  for t in warning_rule warning_event warning_follow_up_mirror lib_gate_metrics realtime_metric; do
    n=$(docker exec campus-postgres psql -U postgres -d "$db" -tAc \
      "SELECT count(*) FROM information_schema.tables WHERE table_name='$t' AND table_schema='public'" | tr -d "[:space:]")
    [ "$n" != "0" ] && continue
    docker exec campus-postgres pg_dump -U postgres -d campus_realtime -t "$t" --schema-only --no-owner --no-acl \
      | docker exec -i campus-postgres psql -U postgres -d "$db" >/dev/null 2>&1
    docker exec campus-postgres psql -U postgres -d "$db" -c \
      "ALTER TABLE $t ADD COLUMN IF NOT EXISTS scene_id VARCHAR(32) NOT NULL DEFAULT 'campus'" >/dev/null 2>&1
    if [ "$sc" = "campus" ]; then
      docker exec campus-postgres psql -U postgres -d campus_realtime -c \
        "\copy (SELECT *, 'campus' FROM $t) TO '/tmp/rt_${t}.csv' CSV" >/dev/null 2>&1
      docker exec campus-postgres psql -U postgres -d "$db" -c \
        "\copy $t FROM '/tmp/rt_${t}.csv' CSV" >/dev/null 2>&1
    fi
  done
  say "实时库迁移完成 $db"
done

# ---------- 5.5 修复自增序列 ----------
# COPY 会把 id 值搬过来，但序列不跟着推进。下一个 INSERT 从 1 开始，
# 撞上已存在的行 —— 症状是分库后第一次跑算法报
#   DuplicateKeyException: Key (id)=(745) already exists
# 这段对每个库所有带 nextval 的列 setval，幂等。
say "=== 修复自增序列 ==="
for sc in "${SCENES[@]}"; do
  for base in data graph realtime; do
    db="campus_${base}_${sc}"
    docker exec campus-postgres psql -U postgres -d "$db" -q <<'SEQSQL' >/dev/null 2>&1
DO $$
DECLARE r RECORD; seq_name TEXT; max_id BIGINT;
BEGIN
  FOR r IN
    SELECT t.table_name, c.column_name
    FROM information_schema.tables t
    JOIN information_schema.columns c
      ON c.table_schema = t.table_schema AND c.table_name = t.table_name
    WHERE t.table_schema = 'public' AND t.table_type = 'BASE TABLE'
      -- IDENTITY 列的 column_default 为 NULL，只判 nextval 会漏掉它们。
      -- algo_result 正是 IDENTITY，漏掉的后果是「跑了修复但算法照样撞主键」。
      AND (c.column_default LIKE 'nextval%' OR c.is_identity = 'YES')
  LOOP
    seq_name := pg_get_serial_sequence(r.table_name, r.column_name);
    IF seq_name IS NOT NULL THEN
      EXECUTE format('SELECT COALESCE(max(%I), 0) FROM %I', r.column_name, r.table_name) INTO max_id;
      IF max_id > 0 THEN PERFORM setval(seq_name, max_id); END IF;
    END IF;
  END LOOP;
END $$;
SEQSQL
  done
  say "序列已修复 $sc"
done

# ---------- 6. 验证 ----------
say "=== 行数核对 ==="
for sc in "${SCENES[@]}"; do
  printf "data_%-11s " "$sc"
  docker exec campus-postgres psql -U postgres -d "campus_data_$sc" -tAc \
    "SELECT string_agg(relname||'='||n_live_tup, ' ' ORDER BY relname) FROM pg_stat_user_tables" 2>/dev/null
done
for sc in "${SCENES[@]}"; do
  printf "graph_%-10s " "$sc"
  docker exec campus-postgres psql -U postgres -d "campus_graph_$sc" -tAc \
    "SELECT 'algo='||(SELECT count(*) FROM algo_result)||' community='||(SELECT count(*) FROM community_label)" 2>/dev/null
done
say "迁移脚本结束"
