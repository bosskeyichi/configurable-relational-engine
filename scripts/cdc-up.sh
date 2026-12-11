#!/usr/bin/env bash
# ============================================================
# PG CDC 链路前置自检 + 作业提交准备。
#
# 为什么需要它：Flink CDC 换到 PostgreSQL 后，作业起不来有四种完全不同的原因——
# wal_level 不是 logical、publication 没建、复制账号没权限、slot 名字重复。
# 这四种在 Flink 侧报的错都很含糊（连接超时 / 权限拒绝 / 槽被占用），
# 而且前两种必须在 PG 侧改，改完还要重启 PG。脚本把四件事逐条查清楚，
# 让人在提交作业之前就知道缺什么。
#
# 用法：
#   PG_PASSWORD=... CDC_PASSWORD=... bash scripts/cdc-up.sh          # 自检
#   PG_PASSWORD=... CDC_PASSWORD=... bash scripts/cdc-up.sh --render # 自检 + 渲染出可提交的 SQL
#
# 退出码：0 全部就绪；1 有前置条件不满足；2 环境不满足（缺 psql / 缺口令）
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

: "${PG_PASSWORD:?需要 PG_PASSWORD（口令只从环境变量读）}"
PSQL="${PSQL:-/c/Program Files/PostgreSQL/18/bin/psql.exe}"
PGHOST="${PG_HOST:-127.0.0.1}"
PGPORT="${PG_PORT:-5432}"
PGUSER="${PG_USER:-postgres}"
DB=campus_data
SQL_SRC="flink/sql/cdc-to-hudi.sql"
SQL_OUT="${SQL_OUT:-.local/cdc-to-hudi.rendered.sql}"

[ -x "$PSQL" ] || { echo "[FATAL] 找不到 psql: $PSQL" >&2; exit 2; }
export PGPASSWORD="$PG_PASSWORD"

PASS=0; FAIL=0
ck() { if [ "$2" = "1" ]; then printf '  [PASS] %s\n' "$1"; PASS=$((PASS+1));
       else printf '  [FAIL] %s  %s\n' "$1" "${3:-}"; FAIL=$((FAIL+1)); fi }

echo "== PG CDC 前置自检 =="

# 1. wal_level 必须是 logical
WL=$("$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d postgres -tAc "show wal_level" 2>/dev/null | tr -d ' \r')
ck "wal_level = logical" "$([ "$WL" = "logical" ] && echo 1 || echo 0)" \
  "当前=$WL。改 postgresql.conf 的 wal_level 后必须重启 PG（reload 不生效）"

# 2. publication 存在且覆盖四张表
PUBS=$("$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$DB" -tAc "select pubname from pg_publication where pubname='campus_cdc'" 2>/dev/null | tr -d ' \r')
ck "publication campus_cdc 存在" "$([ -n "$PUBS" ] && echo 1 || echo 0)" \
  "建法：CREATE PUBLICATION campus_cdc FOR TABLE ods_consume, ods_borrow, ods_lib_gate, ods_score"

if [ -n "$PUBS" ]; then
  TABLES=$("$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$DB" -tAc \
    "select string_agg(tablename, ',' order by tablename) from pg_publication_tables where pubname='campus_cdc'" 2>/dev/null | tr -d ' \r')
  ck "publication 覆盖四张 CDC 表" "$([ "$TABLES" = "ods_borrow,ods_consume,ods_lib_gate,ods_score" ] && echo 1 || echo 0)" "实际=$TABLES"
fi

# 3. 逻辑复制槽能力（建一个再删）
SLOT_OK=0
if "$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$DB" -tAc \
     "select pg_create_logical_replication_slot('cdc_probe','pgoutput')" >/dev/null 2>&1; then
  SLOT_OK=1
  "$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$DB" -tAc \
    "select pg_drop_replication_slot('cdc_probe')" >/dev/null 2>&1
fi
ck "能创建逻辑复制槽（pgoutput）" "$SLOT_OK" \
  "建槽失败通常是 max_replication_slots 用尽或账号缺 REPLICATION 权限"

# 4. 复制账号存在且有 REPLICATION 权限
if [ -n "${CDC_USER:-}" ]; then
  CANREPL=$("$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d postgres -tAc \
    "select rolreplication from pg_roles where rolname='$CDC_USER'" 2>/dev/null | tr -d ' \r')
  ck "复制账号 $CDC_USER 有 REPLICATION 权限" "$([ "$CANREPL" = "t" ] && echo 1 || echo 0)" \
    "授权：ALTER ROLE $CDC_USER WITH REPLICATION LOGIN PASSWORD '<从环境变量注入>'"
else
  echo "  [SKIP] 复制账号权限  未设 CDC_USER"
fi

# 5. SQL 里的口令占位符能被替换
if grep -q '__CDC_PASSWORD__' "$SQL_SRC" 2>/dev/null; then
  if [ -n "${CDC_PASSWORD:-}" ]; then
    mkdir -p "$(dirname "$SQL_OUT")"
    # 用 sed 替换占位符；口令里若有 / 或 & 会破坏 sed，所以先转义
    ESC=$(printf '%s' "$CDC_PASSWORD" | sed -e 's/[\/&]/\\&/g')
    sed "s/__CDC_PASSWORD__/$ESC/g" "$SQL_SRC" > "$SQL_OUT"
    ck "口令占位符已渲染到 $SQL_OUT" 1
    echo "        提交方式：flink run ... -f $SQL_OUT"
  else
    ck "口令占位符已渲染" 0 "SQL 里还有 __CDC_PASSWORD__，需要设 CDC_PASSWORD 环境变量"
  fi
else
  ck "SQL 无口令占位符（可能已手工填过）" 1
fi

echo ""
printf '== 结果：PASS=%d FAIL=%d ==\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] && exit 0 || exit 1
