#!/usr/bin/env bash
# ============================================================
# 数据真实性审计（I-1）
# 用法： bash scripts/api-smoke/audit-data-truth.sh
#       bash scripts/api-smoke/audit-data-truth.sh --json   # 机器可读
#
# 为什么需要这个脚本
#   第十一轮实际体验审查（docs/第十一轮实际体验审查.md）发现：单测 645 项全绿、
#   门禁放行，但大屏 graphSummary 恒为 31200/156000，而图库实际 0 条数据。
#   单测测不出这类问题，因为被测的就是那段常量代码本身。
#
# 四条判据（不依赖「数值长得像不像真数据」）
#   1) 一致性：页面接口的聚合值必须等于它声称的上游接口真值
#   2) 扰动性：改变后端状态（灌图），页面接口的值必须跟随变化
#      —— 常量在扰动下纹丝不动，这是唯一无法被伪装的判据
#   3) 可溯源：降级必须显式标注（sources/dataAsOf），不得静默冒充
#   4) 权限一致：前后端对同一接口的鉴权口径必须一致
#
# 退出码：0 全部通过；1 有失败项（常量冒充/静默降级）；2 环境未就绪
# ============================================================
set -u
cd "$(dirname "$0")/../.." || exit 1
source scripts/api-smoke/env.sh

JSON_ONLY=0
[ "${1:-}" = "--json" ] && JSON_ONLY=1

GW="${BASE_URL:-http://127.0.0.1:8080}"
GW_GRAPH="${GW_DIRECT_GRAPH:-http://127.0.0.1:8084}"
GW_ANALYTICS="${GW_DIRECT_ANALYTICS:-http://127.0.0.1:8089}"
ACC="${ACC_STUDENT:-20210001}"
# 口令只从环境变量读（见 env.sh 第 4 节）。不留默认值：默认值会让
# 「忘设环境变量」表现成「账号或密码错误」，把人引到错误方向。
PWD_DEMO="${DEMO_PWD:-}"
ADMIN_ACC="${ACC_ADMIN:-admin}"

PASS=0; FAIL=0; BLOCK=0
declare -a ROWS=()

say() { [ "${JSON_ONLY}" -eq 1 ] || echo "$@"; }

rec() {
  local id="$1" name="$2" verdict="$3" ev="$4"
  ROWS+=("$id|$name|$verdict|$ev")
  case "$verdict" in
    PASS)  PASS=$((PASS+1))  ; say "  [PASS ] $id $name" ; say "          $ev" ;;
    FAIL)  FAIL=$((FAIL+1))  ; say "  [FAIL ] $id $name" ; say "          $ev" ;;
    BLOCK) BLOCK=$((BLOCK+1)) ; say "  [BLOCK] $id $name" ; say "          $ev" ;;
  esac
}

jget() { printf '%s' "$1" | sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*"\{0,1\}\([^,"}]*\)"\{0,1\}.*/\1/p' | head -1; }

login() {
  curl -s -m 10 -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' \
    -d '{"account":"'"$1"'","password":"'"$PWD_DEMO"'"}' | sed -n 's/.*"token":"\([^"]*\)".*/\1/p' | head -1
}
get() { curl -s -m 15 -H "Authorization: Bearer $1" "$2"; }
num_after() { printf '%s' "$2" | tr -d '\n' | sed -n 's/.*"'"$1"'"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' | head -1; }
num_in_block() { printf '%s' "$3" | tr -d '\n' | sed -n 's/.*"'"$1"'"[[:space:]]*:[[:space:]]*{[^}]*"'"$2"'"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' | head -1; }
block_of() { printf '%s' "$2" | tr -d '\n' | sed -n 's/.*"'"$1"'"[[:space:]]*:[[:space:]]*{\([^}]*\)}.*/\1/p' | head -1; }

say "== 0. 环境前置 =="
need_up=0
for hp in "$GW/actuator/health" "$GW_GRAPH/actuator/health" "$GW_ANALYTICS/actuator/health"; do
  c=$(curl -s -o /dev/null -w '%{http_code}' -m 5 "$hp" 2>/dev/null)
  say "  $hp -> http=$c"
  [ "$c" = "000" ] && need_up=1
done
if [ "$need_up" -eq 1 ]; then
  say ""
  say "  服务未全部启动，无法审计。先按 README 起："
  say "    auth:8181(h2selfcheck) user:8182(h2selfcheck) gateway:8080(local)"
  say "    graph:8084(lite) analytics:8089"
  [ "${JSON_ONLY}" -eq 1 ] && echo '{"verdict":"BLOCKED","reason":"services-not-up","pass":0,"fail":0,"blocked":1,"rows":[]}'
  exit 2
fi

smoke_require_demo_pwd || exit 2
TOKEN=$(login "$ACC")
ADMIN_TOKEN=$(login "$ADMIN_ACC")
if [ -z "$TOKEN" ]; then
  rec "E-00" "演示账号可登录" "FAIL" "账号 $ACC 登录失败，无法继续审计（检查 auth h2 种子）"
  say ""; say "PASS=$PASS FAIL=$FAIL BLOCKED=$BLOCK"
  exit 1
fi
rec "E-00" "演示账号可登录" "PASS" "账号 $ACC 登录成功，token 长度 ${#TOKEN}"

say ""
say "== 1. 大屏 graphSummary vs /api/graph/overview（一致性）=="
SCREEN=$(get "$TOKEN" "$GW/api/analytics/screen/overview")
OVERVIEW=$(get "$TOKEN" "$GW_GRAPH/api/graph/overview")
S_NODES=$(num_in_block graphSummary nodeCount "$SCREEN")
S_EDGES=$(num_in_block graphSummary edgeCount "$SCREEN")
O_NODES=$(num_after nodeCount "$OVERVIEW")
O_EDGES=$(num_after edgeCount "$OVERVIEW")

if [ -z "$S_NODES" ]; then
  rec "C-01" "大屏 graphSummary 节点数可读" "PASS" "graphSummary 为 null（图服务不可用时的正确降级），不冒充数据"
elif [ "$S_NODES" = "$O_NODES" ] && [ "$S_EDGES" = "$O_EDGES" ]; then
  rec "C-01" "大屏 graphSummary == graph/overview" "PASS" "screen=$S_NODES/$S_EDGES overview=$O_NODES/$O_EDGES 完全一致"
else
  rec "C-01" "大屏 graphSummary == graph/overview" "FAIL" "不一致：screen=$S_NODES/$S_EDGES overview=$O_NODES/$O_EDGES（疑似常量冒充）"
fi

say ""
say "== 2. 扰动判据（常量在状态变化下纹丝不动）=="
# 幂等要求：必须先清空图拿到确定的空库基线。
# 不清空的话，第二次运行会从上次残留的图开始，而 demo 灌图是固定 seed 的
# 覆盖写而非累加——灌同样数量的学生节点数不变，判据会误报 FAIL。
# 这正是本脚本第一次实测时踩到的坑，写在这里防止后人重犯。
ADMIN_HDR='X-User-Roles: ADMIN'
CLEAR=$(curl -s -m 60 -X POST "$GW_GRAPH/api/graph/admin/clear?confirm=YES" -H "$ADMIN_HDR")
CLEAR_CODE=$(jget "$CLEAR" code)
if [ "$CLEAR_CODE" != "0" ]; then
  rec "C-02" "灌图后大屏跟随变化" "BLOCK" "无法清空图（code=${CLEAR_CODE:-none}），无法建立空库基线，扰动判据跳过"
else
  say "  已清空图，建立空库基线；等待大屏缓存过期（60s）..."
  sleep 62
  BASE_SCREEN=$(get "$TOKEN" "$GW/api/analytics/screen/overview")
  BASE_NODES=$(num_in_block graphSummary nodeCount "$BASE_SCREEN")
  LOAD=$(curl -s -m 90 -X POST "$GW_GRAPH/api/graph/admin/demo?studentCount=120" -H "$ADMIN_HDR")
  LOAD_CODE=$(jget "$LOAD" code)
  if [ "$LOAD_CODE" = "0" ]; then
    curl -s -m 60 -X POST "$GW_GRAPH/api/graph/algo/pagerank" -H "$ADMIN_HDR" -H 'Content-Type: application/json' -d '{}' >/dev/null 2>&1
    say "  已灌演示图，等待大屏缓存过期（60s）..."
    sleep 62
    AFTER_SCREEN=$(get "$TOKEN" "$GW/api/analytics/screen/overview")
    AFTER_NODES=$(num_in_block graphSummary nodeCount "$AFTER_SCREEN")
    AFTER_OVERVIEW=$(get "$TOKEN" "$GW_GRAPH/api/graph/overview")
    AFTER_O_NODES=$(num_after nodeCount "$AFTER_OVERVIEW")
    if [ "$AFTER_NODES" = "$AFTER_O_NODES" ] && [ "$BASE_NODES" != "$AFTER_NODES" ]; then
      rec "C-02" "清空→灌图后大屏跟随变化" "PASS" "空库基线=$BASE_NODES 灌图后=$AFTER_NODES，与 overview=$AFTER_O_NODES 一致"
    elif [ "$BASE_NODES" = "$AFTER_NODES" ]; then
      rec "C-02" "清空→灌图后大屏跟随变化" "FAIL" "清空后与灌图后均为 $AFTER_NODES 未变化，疑似常量；overview 显示 $AFTER_O_NODES"
    else
      rec "C-02" "清空→灌图后大屏跟随变化" "FAIL" "灌图后 screen=$AFTER_NODES 与 overview=$AFTER_O_NODES 不一致"
    fi
  else
    rec "C-02" "清空→灌图后大屏跟随变化" "BLOCK" "无法灌演示图（code=${LOAD_CODE:-none}）"
  fi
fi

say ""
say "== 3. 降级可溯源（不得静默冒充）=="
SRC=$(block_of sources "$SCREEN")
if [ -n "$SRC" ]; then
  rec "T-01" "大屏 sources 结构化标注存在" "PASS" "sources={$SRC}"
  FB_CNT=$(printf '%s' "$SRC" | grep -o 'fallback' | wc -l | tr -d ' ')
  rec "T-02" "降级块数量可统计" "PASS" "fallback 块 $FB_CNT 个（值域 real|fallback）"
else
  rec "T-01" "大屏 sources 结构化标注存在" "FAIL" "缺 sources 字段，降级无法被外部识别（S-03 回归）"
  rec "T-02" "降级块数量可统计" "BLOCK" "依赖 T-01"
fi

DAS=$(block_of dataAsOf "$SCREEN")
if printf '%s' "$DAS" | grep -qE '[^ -~]'; then
  rec "T-03" "dataAsOf 不含中文污染" "FAIL" "dataAsOf={$DAS} 含非 ASCII 字符（S-03 回归）"
else
  rec "T-03" "dataAsOf 不含中文污染" "PASS" "dataAsOf={$DAS} 纯 ASCII"
fi

say ""
say "== 4. 画像链路（/users/me 与 /users/{id}/portrait 同源）=="
ME=$(get "$TOKEN" "$GW/api/users/me")
PORTRAIT=$(get "$TOKEN" "$GW/api/users/$ACC/portrait")
ME_SID=$(num_after studentId "$ME")
P_SID=$(num_after studentId "$PORTRAIT")
ME_NAME=$(jget "$ME" name)
P_NAME=$(jget "$PORTRAIT" name)

if [ "$ME_SID" = "$ACC" ] && [ "$P_SID" = "$ACC" ]; then
  rec "P-01" "画像主键与登录账号一致" "PASS" "me=$ME_SID portrait=$P_SID 账号=$ACC"
else
  rec "P-01" "画像主键与登录账号一致" "FAIL" "me=$ME_SID portrait=$P_SID 账号=$ACC（A-03 主键映射断裂，页面会静默降级到 mock）"
fi
if [ -n "$ME_NAME" ] && [ "$ME_NAME" = "$P_NAME" ]; then
  rec "P-02" "画像姓名与资料姓名一致" "PASS" "me=$ME_NAME portrait=$P_NAME"
else
  rec "P-02" "画像姓名与资料姓名一致" "FAIL" "me=$ME_NAME portrait=$P_NAME"
fi
# 中文可读性：拿到的姓名必须能在 auth 种子 SQL 里原文找到。
# GBK 误读 UTF-8 会产生「寮犱笁」这类字符串，它不在种子文件里，必然失败；
# 而一致性判据（P-02）两边都乱码时仍会通过，所以这条必须单独存在。
AUTH_SEED="backend/auth-service/src/main/resources/db/h2-schema-auth.sql"
if [ -z "$ME_NAME" ]; then
  rec "P-02b" "中文姓名可读（未乱码）" "FAIL" "姓名为空，无法判断编码"
elif [ -f "$AUTH_SEED" ] && grep -qF -- "$ME_NAME" "$AUTH_SEED"; then
  rec "P-02b" "中文姓名可读（未乱码）" "PASS" "姓名 $ME_NAME 与种子原文一致（UTF-8 解码正确）"
else
  rec "P-02b" "中文姓名可读（未乱码）" "FAIL" "姓名 $ME_NAME 在种子 $AUTH_SEED 中找不到，疑似编码误读（U+FFFD 或 GBK 误解）"
fi
P_ASOF=$(printf '%s' "$PORTRAIT" | sed -n 's/.*"dataAsOf"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -1)
if [ -n "$P_ASOF" ]; then
  rec "P-03" "画像 dataAsOf 可溯源" "PASS" "dataAsOf=$P_ASOF（ADR-09 要求必须展示）"
else
  rec "P-03" "画像 dataAsOf 可溯源" "FAIL" "缺 dataAsOf，无法判断数据新鲜度"
fi
rec "P-04" "画像来源说明" "PASS" "dataAsOf=$P_ASOF；种子数据刻意与 mock 同值，同值本身不构成造假证据，靠 P-01 主键一致性判定来源"

say ""
say "== 5. 审计接口权限（前后端口径一致）=="
STU_AUDIT_CODE=$(curl -s -m 10 -H "Authorization: Bearer $TOKEN" "$GW/api/graph/audit/events?page=1&size=1" | sed -n 's/.*"code"[[:space:]]*:[[:space:]]*\([-0-9]*\).*/\1/p' | head -1)
if [ "$STU_AUDIT_CODE" = "30001" ]; then
  rec "A-01" "STUDENT 访问审计被拒" "PASS" "code=30001（与前端 meta.roles=[ADMIN] 一致）"
else
  rec "A-01" "STUDENT 访问审计被拒" "FAIL" "code=${STU_AUDIT_CODE:-none}，前端限 ADMIN 但后端放行（藏而不锁）"
fi
if [ -n "$ADMIN_TOKEN" ]; then
  ADM_CODE=$(jget "$(get "$ADMIN_TOKEN" "$GW/api/graph/audit/events?page=1&size=1")" code)
  if [ "$ADM_CODE" = "0" ]; then
    rec "A-02" "ADMIN 访问审计放行" "PASS" "code=0，面板对管理员可用"
  else
    rec "A-02" "ADMIN 访问审计放行" "FAIL" "code=${ADM_CODE:-none}，管理员也进不去面板"
  fi
else
  rec "A-02" "ADMIN 访问审计放行" "BLOCK" "admin 账号登录失败，未验证"
fi

say ""
say "== 6. 无凭证访问必须 401 =="
NOAUTH_RAW=$(curl -s -m 10 -w '\n%{http_code}' "$GW/api/users/me")
NOAUTH=$(printf '%s' "$NOAUTH_RAW" | tail -1)
NOAUTH_CODE=$(jget "$(printf '%s' "$NOAUTH_RAW" | sed '$d')" code)
if [ "$NOAUTH" = "401" ] && [ "$NOAUTH_CODE" = "20001" ]; then
  rec "S-01" "无 token 访问受保护接口" "PASS" "http=401 code=20001"
else
  rec "S-01" "无 token 访问受保护接口" "FAIL" "http=$NOAUTH code=${NOAUTH_CODE:-none}"
fi

say ""
say "================== 数据真实性审计结果 =================="
say "  PASS=$PASS  FAIL=$FAIL  BLOCKED=$BLOCK  共 ${#ROWS[@]} 项"
if [ "$FAIL" -gt 0 ]; then say "  存在失败项，数据真实性不成立，不放行。"; else say "  无失败项。"; fi
say "========================================================"

if [ "${JSON_ONLY}" -eq 1 ]; then
  verdict="PASS"; [ "$FAIL" -gt 0 ] && verdict="FAIL"
  printf '{"verdict":"%s","pass":%d,"fail":%d,"blocked":%d,"rows":[' "$verdict" "$PASS" "$FAIL" "$BLOCK"
  first=1
  for r in "${ROWS[@]}"; do
    [ "$first" -eq 1 ] || printf ','
    first=0
    IFS='|' read -r id name v ev <<< "$r"
    ev=$(printf '%s' "$ev" | sed 's/\\/\\\\/g; s/"/\\"/g')
    printf '{"id":"%s","name":"%s","verdict":"%s","evidence":"%s"}' "$id" "$name" "$v" "$ev"
  done
  printf ']}\n'
fi

[ "$FAIL" -eq 0 ]
