#!/usr/bin/env bash
# =====================================================================
# CDC 入湖端到端实测（T4b）
# 一条命令完成：起监听 → 注入增量 → 出延迟报告
# 用法：MYSQL_PASSWORD=*** bash data/pipeline/cdc-e2e.sh [--seconds 40] [--sink parquet]
# =====================================================================
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SECS=40; SINK=parquet
while [ $# -gt 0 ]; do
  case "$1" in
    --seconds) SECS="$2"; shift ;;
    --sink) SINK="$2"; shift ;;
  esac
  shift
done
PY="${PYTHON_BIN:-python}"
OUT="$ROOT/data/out/cdc"
mkdir -p "$OUT"

echo "==> [1/3] 启动 binlog 监听（${SECS}s，sink=$SINK）"
( cd "$HERE" && PYTHONIOENCODING=utf-8 "$PY" cdc_ingest.py --sink "$SINK" \
    --seconds "$((SECS + 10))" --report "$OUT/report.json" > "$OUT/cdc_run.log" 2>&1 ) &
CDC_PID=$!
sleep 6

echo "==> [2/3] 注入增量（${SECS}s，无害 UPDATE）"
( cd "$HERE" && PYTHONIOENCODING=utf-8 "$PY" inject_increment.py --seconds "$SECS" --interval 1.0 ) \
  | tail -5

wait $CDC_PID || true

echo "==> [3/3] 延迟报告"
if [ -f "$OUT/report.json" ]; then
  cat "$OUT/report.json"
else
  echo "   [warn] 未生成 report.json，见 $OUT/cdc_run.log"
  tail -20 "$OUT/cdc_run.log"
fi
