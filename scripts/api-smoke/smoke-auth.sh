#!/usr/bin/env bash
# ============================================================
# 冒烟 A：网关 + 认证 + 越权（对应测试方案 §6.1 / §6.2 / 锚点 A1-A5、A10）
# 用法： bash scripts/api-smoke/smoke-auth.sh
# 覆盖用例： TC-GW-002  TC-AUTH-005/006/007/015/016  TC-USER-006
# ============================================================
cd "$(dirname "$0")/../.." || exit 1
source scripts/api-smoke/env.sh
source scripts/api-smoke/lib.sh
smoke_env_report

echo
echo "== 0. 服务可达性 =="
if ! curl -s -m 5 "${BASE_URL}/actuator/health" | grep -q UP; then
  record_blocked "网关健康检查" "${BASE_URL} 不可达（t9 集成未完成或端口未起）"
  print_summary "冒烟 A"
  exit 2
fi
echo "  [PASS] 网关 UP"; PASS=$((PASS+1))

echo
echo "== 1. TC-GW-002 未登录访问受保护接口 → 401/20001 =="
assert_http_code GET /api/users/me "" 401 20001 "未登录访问 /api/users/me"

echo
echo "== 2. TC-AUTH-005 登录成功（五件套完整）=="
LOGIN_BODY=$(curl -s -m "$CURL_TIMEOUT" -X POST -H 'Content-Type: application/json' \
  -d "{\"account\":\"${ACC_STUDENT}\",\"password\":\"${DEMO_PWD}\"}" "${BASE_URL}/api/auth/login")
TOKEN=$(json_str "$LOGIN_BODY" token)
REFRESH=$(json_str "$LOGIN_BODY" refreshToken)
EXPIRES=$(json_num "$LOGIN_BODY" expiresIn)
CODE=$(json_code "$LOGIN_BODY")
if [ "$CODE" != "0" ]; then
  record_blocked "登录成功用例" "演示账号 ${ACC_STUDENT} 登录失败：$(printf '%s' "$LOGIN_BODY" | head -c 200)"
else
  assert_nonempty "$TOKEN"   "登录返回 token"
  assert_nonempty "$REFRESH" "登录返回 refreshToken"
  assert_nonempty "$EXPIRES" "登录返回 expiresIn"
  printf '%s' "$LOGIN_BODY" | grep -q '"roles"'  && { echo "  [PASS] 返回 user.roles"; PASS=$((PASS+1)); } || { echo "  [FAIL] 缺 user.roles"; FAIL=$((FAIL+1)); }
  printf '%s' "$LOGIN_BODY" | grep -q '"scope"'  && { echo "  [PASS] 返回 user.scope"; PASS=$((PASS+1)); } || { echo "  [FAIL] 缺 user.scope"; FAIL=$((FAIL+1)); }
fi

echo
echo "== 3. TC-AUTH-006 错误密码 → 20006（防枚举）=="
assert_post_code "/api/auth/login" "{\"account\":\"${ACC_STUDENT}\",\"password\":\"WrongPwd@2026\"}" 20006 "错误密码登录"

echo
echo "== 4. TC-USER-006 学生查他人画像 → 30002（R1 核心）=="
assert_http_code GET "/api/users/20999999/portrait" "$TOKEN" 403 30002 "越权查他人画像"

echo
echo "== 5. TC-AUTH-019 学生访问管理员接口 → 30001 =="
assert_http_code GET /api/admin/users "$TOKEN" 403 30001 "学生访问 /api/admin/users"

echo
echo "== 6. TC-AUTH-015/016 登出后旧 token 失效（R4）=="
assert_http_code POST /api/auth/logout "$TOKEN" 200 0 "登出"
assert_http_code GET /api/users/me "$TOKEN" 401 20003 "登出后旧 token 访问"

echo
echo "== 7. TC-AUTH-013 旧 refreshToken 重用 → 20003 =="
if [ -n "${REFRESH:-}" ]; then
  assert_post_code "/api/auth/refresh" "{\"refreshToken\":\"${REFRESH}\"}" 0 "首次刷新"
  assert_post_code "/api/auth/refresh" "{\"refreshToken\":\"${REFRESH}\"}" 20003 "旧 refreshToken 重放"
else
  record_blocked "刷新令牌重放用例" "未取得 refreshToken"
fi

echo
echo "== 8. TC-AUTH-007 连续失败 5 次锁定 → 20004（ADR-15）=="
echo "  [INFO] 该用例会真实锁定账号 15 分钟，默认跳过；需要时用 --with-lock 参数启用"
if [ "${1:-}" = "--with-lock" ]; then
  for i in 1 2 3 4; do
    curl -s -m "$CURL_TIMEOUT" -X POST -H 'Content-Type: application/json' \
      -d "{\"account\":\"${ACC_STUDENT}\",\"password\":\"WrongPwd@2026\"}" "${BASE_URL}/api/auth/login" > /dev/null
  done
  assert_post_code "/api/auth/login" "{\"account\":\"${ACC_STUDENT}\",\"password\":\"WrongPwd@2026\"}" 20004 "第 5 次失败应锁定"
else
  record_blocked "账号锁定阈值用例" "需 --with-lock 显式启用（会锁账号 15 分钟）"
fi

echo
print_summary "冒烟 A（网关+认证+越权）"
