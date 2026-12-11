#!/usr/bin/env bash
# T5 全系统集成联调 · 主流程验证脚本
# 用法：bash deploy/scripts/integration-check.sh [GATEWAY] [ACCOUNT] [PASSWORD]
# 前提：auth/user/graph/realtime/ai 已启动，gateway 以 local profile 指向各服务
G="${1:-http://127.0.0.1:8080}"
ACC="${2:-20210001}"
PWD_="${3:-Campus@2026}"
PASS=0; FAIL=0

chk() {
  local name="$1" want="$2" body="$3"
  local code; code=$(printf '%s' "$body" | grep -o '"code":[-0-9]*' | head -1 | sed 's/.*://')
  if [ "$code" = "$want" ]; then echo "  [PASS] $name (code=$code)"; PASS=$((PASS+1));
  else echo "  [FAIL] $name want=$want got=${code:-none} :: $(printf '%s' "$body" | head -c 200)"; FAIL=$((FAIL+1)); fi
  LAST="$body"
}

echo "=== 0. 前置：服务健康 ==="
for p in 8080 8181 8182 8084 8085 8086; do
  c=$(curl -s -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:$p/actuator/health)
  echo "  port $p -> $c"
done

echo "=== 1. 网关匿名放行 + 鉴权拦截 ==="
chk "未登录访问 /api/users/me → 20001" 20001 "$(curl -s -m 8 $G/api/users/me)"

echo "=== 2. 登录 ==="
chk "注册演示账号" 0 "$(curl -s -m 10 -X POST -H 'Content-Type: application/json' -d "{\"account\":\"$ACC\",\"password\":\"$PWD_\",\"name\":\"张三\",\"roleCode\":\"STUDENT\"}" $G/api/auth/register)"
LOGIN=$(curl -s -m 10 -X POST -H 'Content-Type: application/json' -d "{\"account\":\"$ACC\",\"password\":\"$PWD_\"}" $G/api/auth/login)
chk "登录" 0 "$LOGIN"
T=$(printf '%s' "$LOGIN" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "    token_len=${#T}"
[ -n "$T" ] && { echo "  [PASS] token 非空"; PASS=$((PASS+1)); } || { echo "  [FAIL] token 为空"; FAIL=$((FAIL+1)); }

echo "=== 3. 画像链路（身份缺陷修复验证点）==="
ME=$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/users/me)
chk "GET /api/users/me" 0 "$ME"
case "$ME" in *'"studentId":20210001'*) echo "  [PASS] me.studentId=20210001（非自增 id）"; PASS=$((PASS+1));;
  *) echo "  [FAIL] me.studentId 不等于 20210001"; FAIL=$((FAIL+1));; esac
chk "GET 画像" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/users/$ACC/portrait)"
chk "GET 画像标签" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/users/$ACC/tags)"
chk "学生查他人画像 → 30002" 30002 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/users/20210002/portrait)"

echo "=== 4. 行为埋点（Kafka 异步）==="
chk "POST 行为埋点" 0 "$(curl -s -m 10 -X POST -H 'Content-Type: application/json' -H "Authorization: Bearer $T" -d '{"action":"VIEW_PORTRAIT","targetType":"STUDENT","targetId":"20210001"}' $G/api/users/behavior)"

echo "=== 5. 图推荐（graph-service）==="
chk "GET 图谱数据" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" "$G/api/graph/graph?centerType=STUDENT&centerId=20210001&depth=1&limit=50")"
chk "GET 课程推荐" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" "$G/api/graph/recommend/courses?limit=5")"
chk "GET 课程影响力榜" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/graph/rank/courses)"

echo "=== 6. 实时预警（realtime-service）==="
chk "GET 预警列表" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" "$G/api/realtime/warnings?page=1&size=5")"
chk "GET 实时指标" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/realtime/metrics)"
chk "GET 图书馆入馆" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/realtime/lib-gate)"

echo "=== 7. AI 问答（ai-service）==="
chk "GET 模型状态" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/ai/status)"
chk "POST NL2SQL" 0 "$(curl -s -m 40 -X POST -H 'Content-Type: application/json' -H "Authorization: Bearer $T" -d '{"question":"各学院学生人数"}' $G/api/ai/nl2sql)"

echo "=== 8. 权限点与数据范围 ==="
chk "GET 本人权限" 0 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/auth/permissions)"
chk "学生访问 /api/admin/users → 30001" 30001 "$(curl -s -m 10 -H "Authorization: Bearer $T" $G/api/admin/users)"

echo "=== 9. 缺失服务（预期不可达，记录不算失败）==="
for ep in /api/analytics/screen/overview /api/data/overview /api/notify/unread-count /api/files/quota; do
  c=$(curl -s -m 5 -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $T" "$G$ep")
  echo "  [MISS] $ep -> HTTP $c（对应服务未交付）"
done

echo
echo "结果: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" -eq 0 ]
