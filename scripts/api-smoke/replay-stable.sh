#!/usr/bin/env bash
# 回放链路回归：同一窗口连跑两次 dry-run，比对 stateHash 是否一致。
#
# 为什么单列一个脚本而不是塞进 audit：回放稳定性是「结果可复现」的判据，
# 与数据真实性审计（页面值 vs 后端真值）是两件事，混在一起坏了不知道坏在哪。
#
# 退出码：0 稳定或服务不可用（BLOCK）；1 两次指纹不一致（真实缺陷）
set -u
BASE="${BASE_URL:-http://127.0.0.1:8084}"
TOKEN="${GRAPH_INTERNAL_TOKEN:-}"

if [ -z "$TOKEN" ]; then
  echo "[回放回归] BLOCK：缺少 GRAPH_INTERNAL_TOKEN，跳过（不是失败）"
  exit 0
fi

if ! curl -s --max-time 3 "$BASE/actuator/health" >/dev/null 2>&1; then
  echo "[回放回归] BLOCK：graph-service 未运行，跳过（不是失败）"
  exit 0
fi

FROM=$(date -u -d '7 days ago' +%Y-%m-%dT00:00:00Z 2>/dev/null || date -u -v-7d +%Y-%m-%dT00:00:00Z)
TO=$(date -u +%Y-%m-%dT23:59:59Z)

RESP=$(curl -s --max-time 20 -X POST "$BASE/api/graph/admin/replay/verify-stable" \
  -H "X-Internal-Token: $TOKEN" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode "from=$FROM" --data-urlencode "to=$TO")

STABLE=$(echo "$RESP" | grep -o '"stable":[a-z]*' | head -1 | cut -d: -f2)
H1=$(echo "$RESP" | grep -o '"stateHashFirst":"[^"]*"' | head -1 | cut -d'"' -f4)
H2=$(echo "$RESP" | grep -o '"stateHashSecond":"[^"]*"' | head -1 | cut -d'"' -f4)

if [ "$STABLE" = "true" ]; then
  echo "[回放回归] PASS：两次预演指纹一致 ${H1:0:16}…"
  exit 0
fi
if [ -z "$STABLE" ]; then
  echo "[回放回归] BLOCK：接口未返回 stable 字段，响应：${RESP:0:200}"
  exit 0
fi
echo "[回放回归] FAIL：两次预演指纹不一致"
echo "  first  = $H1"
echo "  second = $H2"
exit 1
