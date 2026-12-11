#!/usr/bin/env bash
set -uo pipefail
BASE=http://localhost:18084
# 令牌只从环境变量取，不在脚本里写字面量（与 application.yml 不留默认值同一理由）
TOK="${GRAPH_INTERNAL_TOKEN:?GRAPH_INTERNAL_TOKEN 未设置}"
PASS=0; FAIL=0
ck(){ if [ "$2" = "$3" ]; then echo "  [PASS] $1"; PASS=$((PASS+1)); else echo "  [FAIL] $1 期望=$2 实际=$3"; FAIL=$((FAIL+1)); fi; }

echo "=== 0. 等待服务就绪 ==="
for i in $(seq 1 40); do
  code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/graph/overview" 2>/dev/null || echo 000)
  if [ "$code" = "200" ]; then echo "  ready"; break; fi
  sleep 2
done

echo "=== 1. 一键灌入演示图（800 学生，固定种子）==="
curl -s -X POST "$BASE/api/graph/admin/demo?studentCount=800" -H "X-Internal-Token: $TOK"; echo

echo "=== 2. 图规模 ==="
curl -s "$BASE/api/graph/overview"; echo

echo "=== 3. PageRank ==="
curl -s -X POST "$BASE/api/graph/algo/pagerank"; echo

echo "=== 4. 标签传播 ==="
curl -s -X POST "$BASE/api/graph/algo/lpa"; echo

echo "=== 5. 连通图 ==="
curl -s -X POST "$BASE/api/graph/algo/wcc"; echo

echo "=== 6. 课程影响力榜 ==="
curl -s "$BASE/api/graph/rank/courses?top=3"; echo

echo "=== 7. 社群分布 ==="
curl -s "$BASE/api/graph/communities"; echo

echo "=== 8. 学生图标签 ==="
curl -s "$BASE/api/graph/student/20210001/tags"; echo

echo "=== 9. 图推荐·课程 ==="
curl -s "$BASE/api/graph/recommend/courses?studentId=20210001&top=5"; echo

echo "=== 10. 图推荐·社团 ==="
curl -s "$BASE/api/graph/recommend/clubs?studentId=20210001&top=3"; echo

echo "=== 11. 图查询 2 跳性能（ADR-01 ≤1s）==="
T0=$(date +%s%3N)
curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=20210001&depth=2&limit=500" > /tmp/g.json
T1=$(date +%s%3N)
echo "  HTTP 实测 $((T1-T0))ms"
grep -o '"stats":{[^}]*}' /tmp/g.json
echo "  g6 节点数: $(grep -o '"style"' /tmp/g.json | wc -l)"

echo "=== 12. depth>2 必须 10001 ==="
ck "depth=3 -> 10001" "10001" "$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=20210001&depth=3" | grep -o '\"code\":[-0-9]*' | head -1 | cut -d: -f2)"

echo "=== 13. limit>500 收敛 ==="
ck "limit->500" "500" "$(curl -s "$BASE/api/graph/graph?centerType=STUDENT&centerId=20210001&depth=1&limit=9999" | grep -o '\"limit\":[0-9]*' | head -1 | cut -d: -f2)"

echo "=== 14. 无令牌 sync 必须 30003 ==="
ck "无令牌->30003" "30003" "$(curl -s -X POST "$BASE/api/graph/sync" -H 'Content-Type: application/json' -d '{"op":"UPSERT","nodeType":"Student","nodeId":"1"}' | grep -o '\"code\":[-0-9]*' | head -1 | cut -d: -f2)"

echo "=== 15. 有令牌 sync 写入 ==="
curl -s -X POST "$BASE/api/graph/sync" -H "X-Internal-Token: $TOK" -H 'Content-Type: application/json' \
  -d '{"op":"UPSERT","nodeType":"Student","nodeId":"20299999","props":{"name":"新同学"},"edges":[{"type":"TAKES","to":"C:1001"}]}'; echo

echo "=== 16. 事件幂等（同 eventId 两次）==="
B2='{"op":"UPSERT","nodeType":"Student","nodeId":"20299998","props":{"name":"幂等"},"eventId":"evt-1"}'
curl -s -X POST "$BASE/api/graph/sync" -H "X-Internal-Token: $TOK" -H 'Content-Type: application/json' -d "$B2"; echo
curl -s -X POST "$BASE/api/graph/sync" -H "X-Internal-Token: $TOK" -H 'Content-Type: application/json' -d "$B2"; echo

echo "=== 结果 PASS=$PASS FAIL=$FAIL ==="
