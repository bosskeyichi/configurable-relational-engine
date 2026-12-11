#!/usr/bin/env bash
# T4a 端到端验证（H2 自检模式：无需 MySQL/Redis/Nacos/Kafka）
A=http://127.0.0.1:8081
U=http://127.0.0.1:8082
G=http://127.0.0.1:8080
PASS=0; FAIL=0
chk() { # desc expected_code actual_json
  # 响应体里 data 内部也可能出现 "code" 字段（如 menus），只取最外层第一个
  local code; code=$(printf '%s' "$3" | grep -o '"code":[-0-9]*' | head -1 | sed 's/.*://')
  if [ "$code" = "$2" ]; then echo "  [PASS] $1 (code=$code)"; PASS=$((PASS+1));
  else echo "  [FAIL] $1 (want=$2 got=${code:-none}) $3"; FAIL=$((FAIL+1)); fi
}

echo "=== A. auth-service 契约 ==="
chk "1.1 注册" 0 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"20210001","password":"Campus@2026","name":"张三","roleCode":"STUDENT"}' $A/api/auth/register)"
chk "1.1 重复注册→40001" 40001 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"20210001","password":"Campus@2026","name":"张三","roleCode":"STUDENT"}' $A/api/auth/register)"
chk "1.1 越权注册 ADMIN→30001" 30001 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"admin1234","password":"Campus@2026","name":"管理员","roleCode":"ADMIN"}' $A/api/auth/register)"
chk "1.1 密码弱校验→10001" 10001 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"20210009","password":"abc","name":"李四","roleCode":"STUDENT"}' $A/api/auth/register)"

LOGIN=$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"20210001","password":"Campus@2026"}' $A/api/auth/login)
chk "1.2 登录" 0 "$LOGIN"
T=$(printf '%s' "$LOGIN" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
R=$(printf '%s' "$LOGIN" | sed -n 's/.*"refreshToken":"\([^"]*\)".*/\1/p')
echo "     token=${#T} refresh=${#R}"
chk "1.2 错误密码→20006" 20006 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d '{"account":"20210001","password":"Wrong@2026"}' $A/api/auth/login)"
chk "1.5 权限查询" 0 "$(curl -s -m 8 -H "Authorization: Bearer $T" $A/api/auth/permissions)"
chk "1.3 刷新令牌" 0 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d "{\"refreshToken\":\"$R\"}" $A/api/auth/refresh)"
chk "1.3 refresh 重放→20003" 20003 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -d "{\"refreshToken\":\"$R\"}" $A/api/auth/refresh)"

echo "=== B. 网关（L1 路径级 + 身份注入） ==="
# 健康检查：无 Redis/MySQL 时组件 DOWN 属预期，这里只验证「匿名可达且返回 JSON」
HL=$(curl -s -m 5 -w '|%{http_code}' $G/actuator/health)
case "$HL" in
  *'"status"'*'|200'*|*'"status"'*'|503'*) echo "  [PASS] 健康检查匿名可达（$HL）"; PASS=$((PASS+1));;
  *) echo "  [FAIL] 健康检查不可达 $HL"; FAIL=$((FAIL+1));;
esac
chk "未登录 /api/users/me→20001" 20001 "$(curl -s -m 8 $G/api/users/me)"
chk "学生访问 /api/admin/users→30001" 30001 "$(curl -s -m 8 -H "Authorization: Bearer $T" $G/api/admin/users)"
chk "伪造 Token→20001" 20001 "$(curl -s -m 8 -H "Authorization: Bearer forged.token.value" $G/api/users/me)"
# 业务服务的 401 由 Spring Security HttpStatusEntryPoint 返回空体，这里只判 HTTP 状态码
HTTPC=$(curl -s -m 8 -o /dev/null -w '%{http_code}' $U/api/users/me)
if [ "$HTTPC" = "401" ]; then echo "  [PASS] 直连 user 无身份 → HTTP 401"; PASS=$((PASS+1));
else echo "  [FAIL] 直连 user 无身份，want 401 got $HTTPC"; FAIL=$((FAIL+1)); fi

echo "=== C. user-service（L2 权限点 + L3 数据范围 + 画像契约） ==="
chk "2.1 本人资料" 0 "$(curl -s -m 8 -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: user:profile:read" -H "X-User-Scope: SELF" $U/api/users/me)"
chk "2.3 本人画像" 0 "$(curl -s -m 8 -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: user:portrait:self" -H "X-User-Scope: SELF" $U/api/users/20210001/portrait)"
chk "2.3 学生查他人（20210002，存在但非本人）→30002" 30002 "$(curl -s -m 8 -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: user:portrait:self" -H "X-User-Scope: SELF" $U/api/users/20210002/portrait)"
chk "2.3 辅导员查非本班→30002" 30002 "$(curl -s -m 8 -H "X-User-Id: 9001" -H "X-User-Roles: COUNSELOR" -H "X-User-Perms: user:student:list,user:portrait:read" -H "X-User-Scope: CLASS:301" $U/api/users/20210002/portrait)"
chk "2.3 辅导员查本班→0" 0 "$(curl -s -m 8 -H "X-User-Id: 9001" -H "X-User-Roles: COUNSELOR" -H "X-User-Perms: user:student:list,user:portrait:read" -H "X-User-Scope: CLASS:301" $U/api/users/20210001/portrait)"
chk "2.4 画像标签" 0 "$(curl -s -m 8 -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: user:portrait:self" -H "X-User-Scope: SELF" $U/api/users/20210001/tags)"
chk "2.6 行为埋点" 0 "$(curl -s -m 8 -X POST -H 'Content-Type: application/json' -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: user:behavior:write" -H "X-User-Scope: SELF" -d '{"action":"VIEW_PORTRAIT","targetType":"STUDENT","targetId":"20210001"}' $U/api/users/behavior)"
chk "无权限点访问→30001" 30001 "$(curl -s -m 8 -H "X-User-Id: 20210001" -H "X-User-Roles: STUDENT" -H "X-User-Perms: nothing" -H "X-User-Scope: SELF" $U/api/users/me)"

echo
echo "结果: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" -eq 0 ]