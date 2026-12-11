#!/usr/bin/env bash
# =====================================================================
# 画像作业补跑（Q-E3 失败恢复）
# 用法：bash spark/bin/reprocess.sh --date 2026-11-20 [--sink mysql|local|hudi]
# 行为：1) 读 lake_job 找最近失败记录 2) 重跑作业 3) 回写 lake_job 状态
# =====================================================================
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
DATE_ARG=""; SINK="local"
while [ $# -gt 0 ]; do
  case "$1" in
    --date) DATE_ARG="$2"; shift ;;
    --sink) SINK="$2"; shift ;;
  esac
  shift
done
: "${DATE_ARG:?用法: reprocess.sh --date yyyy-MM-dd}"
PY="${PYTHON_BIN:-python3}"
echo "==> 补跑历史："
"$PY" - "$DATE_ARG" <<'PYEOF'
import sys, os, pymysql
d = sys.argv[1]
c = pymysql.connect(host=os.getenv("MYSQL_HOST","127.0.0.1"), port=int(os.getenv("MYSQL_PORT","3306")),
                    user=os.getenv("MYSQL_USER","root"), password=os.environ["MYSQL_PASSWORD"],
                    database="campus_data", charset="utf8mb4")
cur = c.cursor()
cur.execute("select job_name,status,retry_count,error from lake_job where biz_date=%s order by id", (d,))
for r in cur.fetchall():
    print(f"   {r[0]} {r[1]} retry={r[2]} err={(r[3] or '')[:60]}")
c.close()
PYEOF
echo "==> 重跑 PortraitBatchJob biz_date=$DATE_ARG"
cd "$ROOT/spark/jobs"
PYTHONIOENCODING=utf-8 "$PY" portrait_batch.py --sink "$SINK" --biz-date "$DATE_ARG"
echo "==> 补跑完成；请用 GET /api/data/jobs?status=SUCCESS 复核"
