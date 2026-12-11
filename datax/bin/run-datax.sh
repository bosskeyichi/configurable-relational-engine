#!/usr/bin/env bash
# =====================================================================
# DataX 回写：Hudi DWS → MySQL campus_user.student_portrait（T+1，每日 04:00）
# 用法：MYSQL_PASSWORD=xxx bash datax/bin/run-datax.sh
# 说明：密码从环境变量注入，写进 DataX 的 job.json 之前先做变量替换，禁止落盘明文。
# =====================================================================
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
: "${MYSQL_PASSWORD:?请通过环境变量 MYSQL_PASSWORD 传入（禁止硬编码）}"
: "${DATAX_HOME:=/opt/datax}"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sed -e "s|\${DATAX_MYSQL_USER}|\${MYSQL_USER:-root}|g" \
    -e "s|\${DATAX_MYSQL_PASSWORD}|$MYSQL_PASSWORD|g" \
    "$ROOT/datax/job/hudi2mysql_portrait.json" > "$TMP/job.json"

echo "==> DataX 启动（Hudi DWS → MySQL student_portrait）"
"$PYTHON_BIN" "$DATAX_HOME/bin/datax.py" "$TMP/job.json" 2>&1 | tail -30
echo "==> 回写完成；画像表写入策略 replace（幂等，可整表重刷）"
