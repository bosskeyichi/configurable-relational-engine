#!/usr/bin/env bash
# ============================================================
# 边缘档核心链路验证：登录 → 画像 → 图查询 → 推荐
#
# 这条链路是任务明确要求的，每一步都打真实 HTTP，不 mock：
#   1. 登录       POST /api/auth/login           → 拿 token
#   2. 画像       GET  /api/user/portrait         → 读画像标签
#   3. 图查询     GET  /api/graph/query           → 读图节点与边
#   4. 推荐       GET  /api/graph/recommend/**    → 读推荐结果
#
# 为什么每一步都要看响应体而不只看 HTTP 200：网关在后端不可达时返回 200 的
# 错误信封（{code:50001}），只看状态码会把"路由到了但下游挂了"判成通过。
#
# 用法：
#   PG_PASSWORD=... bash scripts/edge-verify-chain.sh
#   bash scripts/edge-verify-chain.sh --host 192.168.1.10   # 从局域网视角
#
# 退出码：0 四步全通；1 有步骤失败；2 环境不满足
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

HOST="${1:-127.0.0.1}"; HOST="${HOST#--host=}"; [ "${1:-}" = "--host" ] && HOST="${2:-127.0.0.1}"
BASE="http://$HOST:8080"

DEMO_ACC="${ACC_STUDENT:-20210001}"
DEMO_PWD="${DEMO_PWD:-}"   # 只从环境变量读，见 scripts/api-smoke/env.sh 第 4 节

PASS=0; FAIL=0
ck() { if [ "$2" = "1" ]; then printf '  [PASS] %s\n' "$1"; PASS=$((PASS+1));
       else printf '  [FAIL] %s  %s\n' "$1" "${3:-}"; FAIL=$((FAIL+1)); fi }

jget() { # json key -> value（不依赖 jq，用 sed 取第一个匹配）
  printf '%s' "$1" | grep -o "\"$2\":\"[^\"]*\"" | head -1 | cut -d'"' -f4
}
jnum() { printf '%s' "$1" | grep -o "\"$2\":[-0-9]*" | head -1 | cut -d: -f2; }

echo "== 边缘档核心链路（$BASE）=="
echo ""

# ---------- 0. 网关可达 ----------
echo "-- 0. 网关 --"
gw=$(curl -s -m 5 "$BASE/actuator/health" 2>/dev/null)
gwst=$(jget "$gw" status)
ck "网关 health" "$([ "$gwst" = "UP" ] && echo 1 || echo 0)" "status=${gwst:-无响应}"

# ---------- 1. 登录 ----------
echo ""
echo "-- 1. 登录（POST /api/auth/login）--"
LOGIN=$(curl -s -m 15 -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"account\":\"$DEMO_ACC\",\"password\":\"$DEMO_PWD\"}" 2>/dev/null)
LCODE=$(jnum "$LOGIN" code)
TOKEN=""
if [ "$LCODE" = "0" ]; then
  TOKEN=$(jget "$LOGIN" token)
fi
ck "登录 code=0" "$([ "$LCODE" = "0" ] && echo 1 || echo 0)" "code=${LCODE:-无}。40002 表示账号未初始化，先跑 deploy/db/04-demo-user.sql"
ck "拿到 token" "$([ -n "$TOKEN" ] && echo 1 || echo 0)" "token 为空"

if [ -z "$TOKEN" ]; then
  echo ""
  echo "== 登录失败，后续步骤无法进行 =="
  printf '== 结果：PASS=%d FAIL=%d ==\n' "$PASS" "$FAIL"
  exit 1
fi
AUTH="Authorization: Bearer $TOKEN"

# ---------- 2. 画像 ----------
echo ""
echo "-- 2. 画像（GET /api/user/portrait）--"
# 真实路径取自 UserController 的 @GetMapping("/{studentId}/portrait")，
# 挂在 @RequestMapping("/api/users") 下，即 /api/users/{id}/portrait。
# 不是 /api/user/portrait —— 那条路径在服务里根本不存在，会落到静态资源处理器返回 500。
PORTRAIT=$(curl -s -m 10 -H "$AUTH" "$BASE/api/users/$DEMO_ACC/portrait" 2>/dev/null)
PCODE=$(jnum "$PORTRAIT" code)
ck "画像接口 code=0" "$([ "$PCODE" = "0" ] && echo 1 || echo 0)" "code=${PCODE:-无}。404 表示该学生没有画像记录"
# 画像里应有标签或分值字段，空响应说明接口通了但没数据——这不算"跑通链路"
PNONEMPTY=0
printf '%s' "$PORTRAIT" | grep -qE '"(tags|portraitTags|labels|scores|potentialScore)"' && PNONEMPTY=1
ck "画像响应含实际字段（非空对象）" "$PNONEMPTY" "响应里没有 tags/labels/scores 之类字段，可能只返回了空 data"

# ---------- 2.5 灌演示图（只在图库为空时灌）----------
# 图查询与推荐都依赖图数据。边缘档用独立库 campus_graph_edge，初次启动是空库，
# 不灌图则图查询返回 60004（图数据未就绪）——那不是链路断了，是没数据。
# 这里先探一次推荐接口：60004 说明图空，需要灌；其它情况跳过。
echo ""
echo "-- 2.5 图数据准备 --"
PROBE=$(curl -s -m 10 -H "$AUTH" "$BASE/api/graph/recommend/courses?studentId=$DEMO_ACC&top=1" 2>/dev/null)
PCODE=$(jnum "$PROBE" code)
if [ "$PCODE" = "60004" ]; then
  # 灌图要内部令牌；令牌只从环境变量读，不写进脚本
  if [ -z "${GRAPH_INTERNAL_TOKEN:-}" ]; then
    ck "图数据已就绪" 0 "图库为空且未设 GRAPH_INTERNAL_TOKEN，无法灌图。设该变量后重跑"
    echo ""
    printf '== 结果：PASS=%d FAIL=%d ==\n' "$PASS" "$FAIL"
    exit 1
  fi
  SEED=$(curl -s -m 120 -X POST "$BASE/api/graph/admin/demo?studentCount=200" \
    -H "X-Internal-Token: $GRAPH_INTERNAL_TOKEN" 2>/dev/null)
  SCODE=$(jnum "$SEED" code)
  ck "灌入演示图（200 学生）" "$([ "$SCODE" = "0" ] && echo 1 || echo 0)" "code=${SCODE:-无}"
else
  ck "图数据已就绪（跳过灌图）" 1
fi

# ---------- 3. 图查询 ----------
echo ""
echo "-- 3. 图查询（GET /api/graph/graph）--"
# GraphController @RequestMapping("/api/graph") + @GetMapping("/graph")，即 /api/graph/graph
# 参数名是 centerType / centerId（GraphQueryRequest 的字段），不是 nodeType / nodeId。
# 写成 nodeType 会因 @NotBlank 校验失败返回 40001 —— 实测踩过。
GRAPH=$(curl -s -m 10 -H "$AUTH" "$BASE/api/graph/graph?centerType=Student&centerId=$DEMO_ACC&depth=1" 2>/dev/null)
GCODE=$(jnum "$GRAPH" code)
ck "图查询 code=0" "$([ "$GCODE" = "0" ] && echo 1 || echo 0)" "code=${GCODE:-无}。60004 表示图未就绪，先灌演示图"
GNODES=0
printf '%s' "$GRAPH" | grep -qE '"(nodes|edges)"' && GNODES=1
ck "图响应含 nodes/edges" "$GNODES" "响应里没有 nodes/edges"

# ---------- 4. 推荐 ----------
echo ""
echo "-- 4. 推荐（GET /api/graph/recommend/courses）--"
# 必须带 studentId：RecommendController.courses 的 studentId 是可选参数，
# 缺省时回落到 X-User-Id 请求头。网关注入的头名与本服务的取值口径不一定一致，
# 不带 studentId 时实测返回 40002（目标不存在）——那是"不知道该给谁推荐"，不是链路断。
REC=$(curl -s -m 10 -H "$AUTH" "$BASE/api/graph/recommend/courses?studentId=$DEMO_ACC&top=3" 2>/dev/null)
RCODE=$(jnum "$REC" code)
ck "推荐接口 code=0" "$([ "$RCODE" = "0" ] && echo 1 || echo 0)" "code=${RCODE:-无}"
# 判据是"data 是非空数组"，不是找 "items" 字段。
# RecommendController.courses 返回 R<List<CourseRecommendVO>>，
# data 直接是数组（[{"courseId":...}]），没有 items 包装层。
# 第一版按 items 判，明明返回了 3 条推荐仍报"列表为空"——判据写错比功能坏更难发现，
# 因为它看起来像功能问题。
RNONEMPTY=0
printf '%s' "$REC" | grep -qE '"data":\[[[:space:]]*\{' && RNONEMPTY=1
ck "推荐返回非空列表" "$RNONEMPTY" "data 不是非空数组，推荐链路没有产出"

echo ""
printf '== 结果：PASS=%d FAIL=%d ==\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] && exit 0 || exit 1
