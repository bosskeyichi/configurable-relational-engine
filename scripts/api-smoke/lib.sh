#!/usr/bin/env bash
# ============================================================
# 断言库（零依赖，仅需 bash + curl + sed/grep）
# 设计原则（对齐 api-testing 技能）：
#   1) 断言三件套 = HTTP 状态码 + 业务 code + 响应体关键字段
#   2) 禁止「只断言 200」的弱断言
#   3) 每条失败必须打印请求/响应原文，作为 Bug 报告的原始证据
# ============================================================
set -u

PASS=0; FAIL=0; SKIP=0
declare -a FAILED_CASES=()

# JSON 里取业务码：{"code":0,...} -> 0
json_code() { printf '%s' "$1" | grep -o '"code"[[:space:]]*:[[:space:]]*-\?[0-9]*' | head -1 | grep -o '[-0-9]*$'; }
# JSON 里取字符串字段：json_str body token
json_str()  { printf '%s' "$1" | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" | head -1; }
# JSON 里取数字字段
json_num()  { printf '%s' "$1" | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\([-0-9.]*\).*/\1/p" | head -1; }

# 断言：HTTP 状态 + 业务 code
# 用法： assert_http_code "GET" "/api/users/me" "$TOKEN" 401 20001 "未登录访问受保护接口"
assert_http_code() {
  local m="$1" p="$2" t="${3:-}" want="$4" wantCode="$5" desc="${6:-$m $p}"
  local hdr=(-H "Content-Type: application/json")
  [ -n "$t" ] && hdr+=(-H "Authorization: Bearer $t")
  local raw http body code
  raw=$(curl -s -m "$CURL_TIMEOUT" -X "$m" "${hdr[@]}" "${BASE_URL}${p}" -w '\n%{http_code}')
  http=$(printf '%s' "$raw" | tail -1)
  body=$(printf '%s' "$raw" | sed '$d')
  code=$(json_code "$body")
  if [ "$http" = "$want" ] && [ "$code" = "$wantCode" ]; then
    echo "  [PASS] $desc  (http=$http code=$code)"
    PASS=$((PASS+1)); return 0
  else
    echo "  [FAIL] $desc  期望 http=$want code=$wantCode；实际 http=$http code=${code:-none}"
    echo "         evidence: $(printf '%s' "$body" | head -c 400)"
    FAIL=$((FAIL+1)); FAILED_CASES+=("$desc"); return 1
  fi
}

# 断言：POST JSON + 业务 code
# 用法： assert_post_code "/api/auth/login" '{"account":"x","password":"y"}' 0 "登录成功"
assert_post_code() {
  local p="$1" data="$2" wantCode="$3" desc="${4:-POST $p}"
  local raw http body code
  raw=$(curl -s -m "$CURL_TIMEOUT" -X POST -H 'Content-Type: application/json' -d "$data" "${BASE_URL}${p}" -w '\n%{http_code}')
  http=$(printf '%s' "$raw" | tail -1)
  body=$(printf '%s' "$raw" | sed '$d')
  code=$(json_code "$body")
  if [ "$code" = "$wantCode" ]; then
    echo "  [PASS] $desc  (http=$http code=$code)"
    PASS=$((PASS+1)); LAST_BODY="$body"; return 0
  else
    echo "  [FAIL] $desc  期望 code=$wantCode；实际 http=$http code=${code:-none}"
    echo "         evidence: $(printf '%s' "$body" | head -c 400)"
    FAIL=$((FAIL+1)); FAILED_CASES+=("$desc"); LAST_BODY=""; return 1
  fi
}

# 断言：非空
assert_nonempty() {
  local val="$1" desc="$2"
  if [ -n "$val" ]; then echo "  [PASS] $desc"; PASS=$((PASS+1)); return 0
  else echo "  [FAIL] $desc  (值为空)"; FAIL=$((FAIL+1)); FAILED_CASES+=("$desc"); return 1; fi
}

# 断言：两个值相等
assert_eq() {
  local a="$1" b="$2" desc="$3"
  if [ "$a" = "$b" ]; then echo "  [PASS] $desc  ($a)"; PASS=$((PASS+1)); return 0
  else echo "  [FAIL] $desc  期望=$b 实际=$a"; FAIL=$((FAIL+1)); FAILED_CASES+=("$desc"); return 1; fi
}

# 记录阻塞项（环境未就绪，不计入失败）
record_blocked() {
  local desc="$1" reason="$2"
  echo "  [BLOCK] $desc  —— $reason"
  SKIP=$((SKIP+1))
}

print_summary() {
  local title="${1:-测试}"
  echo
  echo "================== $title 结果 =================="
  echo "  PASS=$PASS  FAIL=$FAIL  BLOCKED=$SKIP"
  if [ "${#FAILED_CASES[@]}" -gt 0 ]; then
    echo "  失败用例："
    local c; for c in "${FAILED_CASES[@]}"; do echo "    - $c"; done
  fi
  echo "=================================================="
  [ "$FAIL" -eq 0 ]
}
