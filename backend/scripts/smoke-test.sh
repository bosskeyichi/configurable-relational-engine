#!/usr/bin/env bash
# T4a 后端骨架冒烟脚本
# 用法: bash backend/scripts/smoke-test.sh [BASE_URL] [ACCOUNT] [PASSWORD]
set -u
BASE="${1:-http://127.0.0.1:8080}"
ACC="${2:-20210001}"
PWD_="${3:-Campus@2026}"
PASS=0; FAIL=0

hit() { # method path token expect_code
  local m="$1" p="$2" t="${3:-}" want="$4"
  local hdr=(-H "Content-Type: application/json")
  [ -n "$t" ] && hdr+=(-H "Authorization: Bearer $t")
  local body code
  body=$(curl -s -m 10 -X "$m" "${hdr[@]}" "${BASE}${p}" -w '\n%{http_code}')
  local http=${body##*$'\n'}; body=${body%$'\n'*}
  local code
  code=$(printf '%s' "$body" | sed -n 's/.*"code":\([-0-9]*\).*/\1/p')
  if [ "$code" = "$want" ]; then
    echo "  [PASS] $m $p -> code=$code http=$http"
    PASS=$((PASS+1))
  else
    echo "  [FAIL] $m $p -> code=${code:-none} http=$http want=$want body=$body"
    FAIL=$((FAIL+1))
  fi
  LAST_BODY="$body"
}

echo "== 1. 网关健康检查（匿名白名单）"
curl -s -m 5 "${BASE}/actuator/health" | grep -q UP && { echo "  [PASS] health UP"; PASS=$((PASS+1)); } || { echo "  [FAIL] health"; FAIL=$((FAIL+1)); }

echo "== 2. 未登录访问受保护接口 → 20001"
hit GET /api/users/me "" 20001

echo "== 3. 登录（正确密码）→ 0"
LOGIN=$(curl -s -m 10 -H 'Content-Type: application/json' -d "{\"account\":\"${ACC}\",\"password\":\"${PWD_}\"}" "${BASE}/api/auth/login")
TOKEN=$(printf '%s' "$LOGIN" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
if [ -n "$TOKEN" ]; then echo "  [PASS] 登录成功，token 长度 ${#TOKEN}"; PASS=$((PASS+1)); else echo "  [FAIL] 登录失败: $LOGIN"; FAIL=$((FAIL+1)); fi

echo "== 4. 错误密码 → 20006（防枚举）"
hit POST /api/auth/login "" 20006

echo "== 5. 本人资料 → 0"
hit GET /api/users/me "$TOKEN" 0

echo "== 6. 本人画像 → 0（学生查自己）"
hit GET "/api/users/${ACC}/portrait" "$TOKEN" 0

echo "== 7. 越权查询他人画像 → 30002"
hit GET "/api/users/20999999/portrait" "$TOKEN" 30002

echo "== 8. 学生访问管理员接口 → 30001"
hit GET /api/admin/users "$TOKEN" 30001

echo "== 9. 登出 → 0"
hit POST /api/auth/logout "$TOKEN" 0

echo "== 10. 登出后旧 token 访问 → 20003（黑名单）"
hit GET /api/users/me "$TOKEN" 20003

echo
echo "结果: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" -eq 0 ]
