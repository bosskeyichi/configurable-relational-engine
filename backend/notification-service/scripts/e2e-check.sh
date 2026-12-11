#!/usr/bin/env bash
set -uo pipefail
B=http://localhost:18087
TOK=test-internal-token
PASS=0; FAIL=0
ck(){ if [ "$2" = "$3" ]; then echo "  [PASS] $1"; PASS=$((PASS+1)); else echo "  [FAIL] $1 期望=$2 实际=$3"; FAIL=$((FAIL+1)); fi; }

for i in $(seq 1 40); do
  c=$(curl -s -o /dev/null -w '%{http_code}' "$B/api/notify/unread-count" -H "X-User-Id: 1" 2>/dev/null || echo 000)
  [ "$c" = "200" ] && { echo "ready"; break; }
  sleep 2
done

echo "== 1 未读初始 =="
curl -s "$B/api/notify/unread-count" -H "X-User-Id: 20210001"; echo

echo "== 2 发送预警（模板） =="
curl -s -X POST "$B/api/notify/send" -H "X-Internal-Token: $TOK" -H 'Content-Type: application/json' \
 -d '{"templateCode":"WARNING_NOTIFY","receiverIds":[20210001],"channels":["INBOX","WS"],"vars":{"studentName":"张三","days":3}}'; echo

echo "== 3 未读（应 total=1 WARNING=1） =="
curl -s "$B/api/notify/unread-count" -H "X-User-Id: 20210001"; echo

echo "== 4 消息列表 =="
curl -s "$B/api/notify/messages" -H "X-User-Id: 20210001"; echo

MSGID=$(curl -s "$B/api/notify/messages" -H "X-User-Id: 20210001" | sed -n 's/.*"msgId":"\([^"]*\)".*/\1/p')

echo "== 5 标记已读 msgId=$MSGID =="
curl -s -X PUT "$B/api/notify/messages/$MSGID/read" -H "X-User-Id: 20210001"; echo

echo "== 6 未读应归零 =="
ck "已读后 total=0" "0" "$(curl -s "$B/api/notify/unread-count" -H "X-User-Id: 20210001" | sed -n 's/.*"total":\([0-9]*\).*/\1/p')"

echo "== 7 无令牌发送应 30002 =="
ck "无令牌->30002" "30002" "$(curl -s -X POST "$B/api/notify/send" -H 'Content-Type: application/json' -d '{"templateCode":"WELCOME","receiverIds":[1]}' | sed -n 's/.*"code":\([-0-9]*\).*/\1/p')"

echo "== 8 缺 X-User-Id 应 30001 =="
ck "缺用户头->30001" "30001" "$(curl -s "$B/api/notify/unread-count" | sed -n 's/.*"code":\([-0-9]*\).*/\1/p')"

echo "== 9 未知模板应 60011 =="
ck "未知模板->60011" "60011" "$(curl -s -X POST "$B/api/notify/send" -H "X-Internal-Token: $TOK" -H 'Content-Type: application/json' -d '{"templateCode":"NOPE","receiverIds":[1]}' | sed -n 's/.*"code":\([-0-9]*\).*/\1/p')"

echo "== 10 模板列表 =="
curl -s "$B/api/admin/notify/templates" | head -c 400; echo

echo "== 11 WS 握手无 token 应 401 =="
ck "WS 无token->401" "401" "$(curl -s -o /dev/null -w '%{http_code}' -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' "$B/ws/notify")"

echo "== 结果 PASS=$PASS FAIL=$FAIL =="
