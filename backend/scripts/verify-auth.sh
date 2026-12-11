#!/usr/bin/env bash
B=http://127.0.0.1:8081
echo "== 注册 =="
curl -s -m 8 -w ' [%{http_code}]\n' -X POST -H 'Content-Type: application/json' \
  -d '{"account":"20210001","password":"Campus@2026","name":"张三","roleCode":"STUDENT"}' $B/api/auth/register
echo "== 重复注册（应 40001） =="
curl -s -m 8 -w ' [%{http_code}]\n' -X POST -H 'Content-Type: application/json' \
  -d '{"account":"20210001","password":"Campus@2026","name":"张三","roleCode":"STUDENT"}' $B/api/auth/register
echo "== 注册高权限（应 30001） =="
curl -s -m 8 -w ' [%{http_code}]\n' -X POST -H 'Content-Type: application/json' \
  -d '{"account":"admin1234","password":"Campus@2026","name":"管理员","roleCode":"ADMIN"}' $B/api/auth/register
echo "== 登录 =="
LOGIN=$(curl -s -m 8 -X POST -H 'Content-Type: application/json' \
  -d '{"account":"20210001","password":"Campus@2026"}' $B/api/auth/login)
echo "$LOGIN" | head -c 700
echo
TOKEN=$(echo "$LOGIN" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "token_len=${#TOKEN}"
echo "== 权限查询 =="
curl -s -m 8 -w ' [%{http_code}]\n' -H "Authorization: Bearer $TOKEN" $B/api/auth/permissions
echo "== 登出 =="
curl -s -m 8 -w ' [%{http_code}]\n' -X POST -H "Authorization: Bearer $TOKEN" $B/api/auth/logout
echo "== 参数校验（应 10001） =="
curl -s -m 8 -w ' [%{http_code}]\n' -X POST -H 'Content-Type: application/json' -d '{"account":"x","password":"y"}' $B/api/auth/login
