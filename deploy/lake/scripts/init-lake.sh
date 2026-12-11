#!/usr/bin/env bash
# =====================================================================
# 湖仓数据底座一键初始化（T4b）
# 顺序：建库建表 → 生成模拟数据 → 装载 MySQL → 建 MinIO bucket → 校验
# 用法：bash deploy/lake/scripts/init-lake.sh [--lite|--full] [--scale lite|full] [--skip-generate]
# 依赖：python3 + pymysql（pip install -i https://pypi.tuna.tsinghua.edu.cn/simple pymysql）
# =====================================================================
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
MODE="lite"; SCALE="lite"; SKIP_GEN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --lite) MODE=lite ;;
    --full) MODE=full ;;
    --scale) SCALE="$2"; shift ;;
    --skip-generate) SKIP_GEN=1 ;;
  esac
  shift
done
PY="${PYTHON_BIN:-python3}"
: "${MYSQL_HOST:=127.0.0.1}"; : "${MYSQL_PORT:=3306}"
: "${MYSQL_USER:=root}"; : "${MYSQL_PASSWORD:?请在环境变量中提供 MYSQL_PASSWORD（不要写进脚本）}"

echo "==> [1/5] 建库建表（幂等）"
"$PY" - "$HERE/../db/10-campus_data.sql" <<'PYEOF'
import sys, pymysql, os
sql = open(sys.argv[1], encoding="utf-8").read()
c = pymysql.connect(host=os.environ["MYSQL_HOST"], port=int(os.environ["MYSQL_PORT"]),
                    user=os.environ["MYSQL_USER"], password=os.environ["MYSQL_PASSWORD"],
                    charset="utf8mb4", autocommit=True)
cur, stmt = c.cursor(), ""
for line in sql.splitlines(True):
    s = line.strip()
    if not s or s.startswith("--"):
        continue
    stmt += line
    if s.endswith(";"):
        cur.execute(stmt); stmt = ""
cur.execute("select table_schema,count(*) from information_schema.tables "
            "where table_schema in ('campus_data','campus_user') group by 1")
print("   建表结果:", cur.fetchall())
c.close()
PYEOF

if [ "$SKIP_GEN" -eq 0 ]; then
  echo "==> [2/5] 生成模拟数据（seed=20260101，ADR-02）"
  ( cd "$ROOT/data/generator" && "$PY" generate.py --scale "$SCALE" --out "$ROOT/data/out_$SCALE" )
  echo "==> [3/5] 装载 MySQL"
  ( cd "$ROOT/data/generator" && MYSQL_PASSWORD="$MYSQL_PASSWORD" "$PY" loader.py --out "$ROOT/data/out_$SCALE" \
      --host "$MYSQL_HOST" --port "$MYSQL_PORT" --user "$MYSQL_USER" --password "$MYSQL_PASSWORD" )
else
  echo "==> [2-3/5] 跳过数据生成与装载"
fi

echo "==> [4/5] MinIO bucket（campus-lake）"
if command -v mc >/dev/null 2>&1; then
  mc alias set campus "${MINIO_ENDPOINT:-http://127.0.0.1:9000}" "${MINIO_ROOT_USER:-campus}" "${MINIO_ROOT_PASSWORD:?}" >/dev/null
  mc mb -p campus/campus-lake || true
  mc ls campus
else
  echo "   [skip] 未安装 mc；lite 档可直接用 MinIO 控制台 :9001 建 bucket"
fi

echo "==> [5/5] 数据校验"
"$PY" - <<'PYEOF'
import pymysql, os
c = pymysql.connect(host=os.environ["MYSQL_HOST"], port=int(os.environ["MYSQL_PORT"]),
                    user=os.environ["MYSQL_USER"], password=os.environ["MYSQL_PASSWORD"], charset="utf8mb4")
cur = c.cursor()
for t in ["ods_student","ods_score","ods_consume","ods_borrow","ods_lib_gate","ods_course_selection"]:
    cur.execute(f"select count(*) from campus_data.{t}")
    print(f"   campus_data.{t:24s} {cur.fetchone()[0]:>10,}")
c.close()
PYEOF
echo "==> 初始化完成（模式=$MODE，数据档=$SCALE）"
