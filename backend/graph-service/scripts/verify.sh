#!/usr/bin/env bash
# graph-service 验收自检脚本
#   1) 服务健康          2) 图查询性能（ADR-01：2 跳 ≤1s）
#   3) depth>2 必须拒绝   4) limit>500 必须收敛
#   5) G6 数据结构完整    6) 单写者：无令牌 sync 必须拒绝（30003）
# 用法：backend/graph-service/scripts/verify.sh [base-url] [student-id]
set -uo pipefail

BASE="${1:-http://localhost:8084}"
SID="${2:-20210001}"
PASS=0
FAIL=0

check() { # name expected actual
  if [ "$2" = "$3" ]; then
    echo "  [PASS] $1"; PASS=$((PASS+1))
  else
    echo "  [FAIL] $1  期望=$2 实际=$3"; FAIL=$((FAIL+1))
  fi
}

echo "== graph-service 验收自检 $BASE =="

echo "[1] 健康检查"
check "actuator/health = 200" "200" "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/actuator/health")"

echo "[2] 图规模概览"
curl -s "$BASE/api/graph/overview" | head -c 400; echo

echo "[3] 图查询 2 跳性能（ADR-01 红线 ≤1000ms）"
T0=$(date +%s%3N)
RESP=$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=$SID&depth=2&limit=500")
T1=$(date +%s%3N)
COST=$((T1-T0))
echo "  实测 ${COST}ms（含 HTTP 与序列化）"
if [ "$COST" -le 1000 ]; then
  echo "  [PASS] 2 跳查询 ≤1s"; PASS=$((PASS+1))
else
  echo "  [WARN] 超过 1s，请结合服务端 stats.costMs 复核（Neo4j 冷启动首查会慢）"
  echo "$RESP" | grep -o '"costMs":[0-9]*' || true
  FAIL=$((FAIL+1))
fi

echo "[4] depth>2 必须返回 10001"
check "depth=3 -> 10001" "10001" \
  "$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=$SID&depth=3" | grep -o '"code":[-0-9]*' | head -1 | cut -d: -f2)"

echo "[5] limit>500 必须收敛到 500"
check "limit 收敛" "500" \
  "$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=$SID&depth=1&limit=9999" | grep -o '"limit":[0-9]*' | head -1 | cut -d: -f2)"

echo "[6] G6 数据结构"
check "返回 g6 段" "1" \
  "$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=$SID&depth=1&limit=50" | grep -c '"g6"')"

echo "[7] 单写者：无令牌 sync 必须被拒绝"
check "无令牌 -> 30003" "30003" \
  "$(curl -s -X POST "$BASE/api/graph/sync" -H 'Content-Type: application/json' \
     -d '{"op":"UPSERT","nodeType":"Student","nodeId":"1"}' | grep -o '"code":[-0-9]*' | head -1 | cut -d: -f2)"

echo "[8] 算法结果可读"
curl -s "$BASE/api/graph/rank/courses?top=3" | head -c 300; echo
curl -s "$BASE/api/graph/communities" | head -c 300; echo

echo "[9] 图推荐"
curl -s "$BASE/api/graph/recommend/courses?studentId=$SID&top=5" | head -c 300; echo

echo "== 结果：PASS=$PASS FAIL=$FAIL =="
[ "$FAIL" -eq 0 ] || exit 1
