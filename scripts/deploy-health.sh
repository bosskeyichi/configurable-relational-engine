#!/usr/bin/env bash
# ============================================================
# 一键健康检查（全量栈）
#
# 检查三层，分开判定：
#   1) 身份：80 端口上跑的到底是不是我们这套栈。判据是 /healthz 返回 "ok"
#      —— 这是 frontend/nginx.conf 里自定义的端点，别的 Web 服务器不会有。
#   2) 容器：每个服务是否 running + healthy。判的是"进程活着且自检通过"。
#   3) 链路：从宿主经 80 走真实请求——首页、网关反代、登录、WS 鉴权、下游路由。
#      判的是"从局域网设备的角度能不能用"。
#
# 为什么必须先做身份校验：80 端口是公共端口，Windows 上 IIS/系统进程常占着它并返回 200。
# 只看"首页 200"会把别人的默认页判成我们的前端，得出"部署成功"的假结论。
# 实测踩过：本机 80 被系统进程占用，返回 200 的 IIS 默认页，健康检查却报了 PASS。
#
# 用法：
#   bash scripts/deploy-health.sh                          # 默认 http://127.0.0.1
#   bash scripts/deploy-health.sh --host your-vm-host   # 从局域网视角检查
#   bash scripts/deploy-health.sh --env-file FILE          # 指定环境变量文件
#   bash scripts/deploy-health.sh --skip-containers        # 只查链路（没有 docker 时）
#   bash scripts/deploy-health.sh --allow-unidentified     # 身份校验失败也继续查其它项
#
# 退出码：0 全通过；1 有检查项失败；2 环境不可用（docker/curl 缺失）
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

COMPOSE_FILE="deploy/docker-compose.full.yml"
ENV_FILE="deploy/.env.full"
HOST="127.0.0.1"
SKIP_CONTAINERS=0
ALLOW_UNIDENTIFIED=0

while [ $# -gt 0 ]; do
  case "$1" in
    --host) HOST="$2"; shift 2 ;;
    --host=*) HOST="${1#*=}"; shift ;;
    --env-file) ENV_FILE="$2"; shift 2 ;;
    --env-file=*) ENV_FILE="${1#*=}"; shift ;;
    --skip-containers) SKIP_CONTAINERS=1; shift ;;
    --allow-unidentified) ALLOW_UNIDENTIFIED=1; shift ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) echo "[FATAL] 未知参数: $1" >&2; exit 2 ;;
  esac
done

PASS=0; FAIL=0; SKIP=0
ck() { # name ok detail
  if [ "$2" = "1" ]; then
    printf '  [PASS] %s\n' "$1"
    PASS=$((PASS+1))
  else
    printf '  [FAIL] %s  %s\n' "$1" "${3:-}"
    FAIL=$((FAIL+1))
  fi
}
sk() { printf '  [SKIP] %s  %s\n' "$1" "${2:-}"; SKIP=$((SKIP+1)); }

command -v curl >/dev/null 2>&1 || { echo "[FATAL] 找不到 curl" >&2; exit 2; }
code() { curl -s -o /dev/null -w '%{http_code}' -m "${2:-8}" "$1" 2>/dev/null || echo 000; }
body() { curl -s -m "${2:-8}" "$1" 2>/dev/null || true; }

BASE="http://$HOST"

# ---------- 1. 身份校验（最先做：后面所有链路判据都依赖它）----------
echo "== 身份校验（$BASE）=="
HEALTHZ=$(body "$BASE/healthz" 5 | tr -d '\r' | tr -d '\n')
if [ "$HEALTHZ" = "ok" ]; then
  ck "该地址上是本栈前端（/healthz 返回 ok）" 1
  IDENTIFIED=1
else
  HOMEPAGE=$(body "$BASE/" 5 | head -c 4000)
  # 我们的前端是 Vue3 SPA，入口带 <div id="app">；IIS/nginx 默认页没有
  if printf '%s' "$HOMEPAGE" | grep -q 'id="app"'; then
    ck "该地址上是本栈前端（首页含 Vue 挂载点）" 1
    IDENTIFIED=1
  else
    # 只取标题行做证据：把整个 IIS 错误页打进输出会淹没真正要看的信息
    TITLE=$(printf '%s' "$HOMEPAGE" | grep -oE '<title>[^<]*</title>' | head -1 | sed 's/<[^>]*>//g')
    ck "该地址上是本栈前端" 0 \
      "该端口被其它服务占用（页面标题：${TITLE:-无}）。/healthz 未返回 ok"
    IDENTIFIED=0
  fi
fi

if [ "$IDENTIFIED" -eq 0 ] && [ "$ALLOW_UNIDENTIFIED" -eq 0 ]; then
  echo ""
  echo "== 已停止：该地址上不是本栈前端，后续链路检查没有意义 =="
  echo "确认占用者：netstat -ano | grep ':80 ' （Windows）或 ss -ltnp | grep ':80 '"
  echo "若本栈用其它端口，用 --host 指定，如 --host 127.0.0.1:8088"
  echo "若坚持继续查：加 --allow-unidentified"
  printf '\n== 结果：PASS=%d FAIL=%d SKIP=%d ==\n' "$PASS" "$FAIL" "$SKIP"
  exit 1
fi

# ---------- 2. 容器层 ----------
echo ""
echo "== 容器健康 =="
if [ "$SKIP_CONTAINERS" -eq 1 ]; then
  sk "容器健康" "--skip-containers"
elif ! command -v docker >/dev/null 2>&1 || ! docker compose version >/dev/null 2>&1; then
  sk "容器健康" "docker 不可用"
elif [ ! -f "$COMPOSE_FILE" ]; then
  sk "容器健康" "找不到 $COMPOSE_FILE"
else
  ENV_ARG=""
  # 把 env 文件读进当前 shell。
  # compose 自己会读 --env-file 渲染模板，但本脚本后半段要用 DEMO_PWD_ADMIN
  # 发登录请求、用 GRAPH_INTERNAL_TOKEN 查内部接口。不 source 的话这两个变量
  # 恒为空，登录段直接 [BLOCK]，后面所有需要 token 的检查全部 SKIP——
  # 看起来是「跳过了」，实际是「没验」。
  [ -f "$ENV_FILE" ] && ENV_ARG="--env-file $ENV_FILE"
  if [ -f "$ENV_FILE" ]; then
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE" 2>/dev/null || true
    set +a
    # 变量名不同：env 文件里存的是 DEMO_PWD_ADMIN，脚本读的是 DEMO_PWD
    [ -z "${DEMO_PWD:-}" ] && [ -n "${DEMO_PWD_ADMIN:-}" ] && DEMO_PWD="$DEMO_PWD_ADMIN"
  fi
  # shellcheck disable=SC2086
  STATUS=$(docker compose -f "$COMPOSE_FILE" $ENV_ARG ps --format '{{.Name}}|{{.State}}|{{.Health}}' 2>/dev/null)
  if [ -z "$STATUS" ]; then
    ck "容器健康" 0 "一个容器都没起来"
  else
    BAD=""
    TOTAL=0
    while IFS='|' read -r name state health; do
      [ -z "$name" ] && continue
      TOTAL=$((TOTAL+1))
      if [ "$state" != "running" ]; then
        BAD="$BAD $name(state=$state)"
      elif [ -n "$health" ] && [ "$health" != "healthy" ]; then
        BAD="$BAD $name(health=$health)"
      fi
    done <<< "$STATUS"
    ck "容器健康（$TOTAL 个）" "$([ -z "$BAD" ] && echo 1 || echo 0)" "$BAD"
  fi
fi

# ---------- 3. 链路层 ----------
echo ""
echo "== 链路 =="

idx=$(code "$BASE/")
ck "前端首页（$BASE/）" "$([ "$idx" = "200" ] && echo 1 || echo 0)" "http=$idx"

gw=$(code "$BASE/api/actuator/health")
ck "网关经 nginx 反代（/api/actuator/health）" "$([ "$gw" = "200" ] && echo 1 || echo 0)" \
  "http=$gw。404 表示 nginx 的 /api 反代没到网关；502/503 表示网关起了但下游不可用"

# 登录：用演示账号。口令只从环境变量读（见 scripts/api-smoke/env.sh 第 4 节），
# 本脚本不留默认值——留默认值等于把口令写进仓库。
DEMO_PWD="${DEMO_PWD:-}"
if [ -z "$DEMO_PWD" ]; then
  echo "  [BLOCK] 缺少 DEMO_PWD：演示口令只从环境变量注入，登录段跳过。" >&2
fi
DEMO_ACC="${ACC_STUDENT:-20210001}"
# 学生账号的口令：优先用专用变量 DEMO_PWD_STUDENT，没配就退回 DEMO_PWD。
# 拆两个变量的原因：admin 与学生是不同角色，演示时可能给不同口令；
# 而 deploy-up.sh 与 demo-reset.sh 会把全部演示账号统一成 DEMO_PWD_ADMIN，
# 所以默认退回 DEMO_PWD 才能在刚重置完的环境里直接登录成功。
DEMO_PWD="${DEMO_PWD_STUDENT:-${DEMO_PWD:-}}"

LOGIN=$(curl -s -m 15 -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"account\":\"$DEMO_ACC\",\"password\":\"$DEMO_PWD\"}" 2>/dev/null)
LOGIN_CODE=$(printf '%s' "$LOGIN" | grep -o '"code":[0-9-]*' | head -1 | cut -d: -f2)
ck "登录接口（/api/auth/login）" "$([ "$LOGIN_CODE" = "0" ] && echo 1 || echo 0)" \
  "code=${LOGIN_CODE:-无响应}。code=40002 等业务码说明链路通但账号未初始化，先执行 deploy/db/04-demo-user.sql"

# 场景配置是否真的被 graph-service 读到。
#
# 为什么单列一项：容器能起、health 200、接口能通，全都不能证明配置文件进了容器。
# graph-service 找不到 config/engine 时只打一行 warn 就退化成「内置 campus 枚举」，
# 进程照跑、健康检查照绿，但企业/医院切不过去、/scene/list 空壳、两个行业页全空。
# 那种状态下所有上游检查都是 PASS，问题要到用户点页面才暴露。
#
# 必须在登录之后查：这两个接口要 JWT，登录前调只会拿到 401，
# 那样这一项永远 FAIL，反倒把真问题淹掉。
TOKEN=$(printf '%s' "$LOGIN" | grep -o '"token":"[^"]*"' | head -1 | cut -d'"' -f4)
if [ -z "$TOKEN" ]; then
  sk "场景配置已加载" "登录没拿到 token，无法验证"
else
  AUTH="Authorization: Bearer $TOKEN"
  SCENE_JSON=$(curl -s -m 8 -H "$AUTH" "$BASE/api/graph/scene/current" 2>/dev/null || true)
  SCENE_ID=$(printf '%s' "$SCENE_JSON" | grep -o '"sceneId":"[^"]*"' | head -1 | cut -d'"' -f4)
  if [ -n "$SCENE_ID" ]; then
    ck "场景配置已加载（sceneId=$SCENE_ID）" 1
  else
    ck "场景配置已加载" 0 \
      "没返回 sceneId。多为 graph-service 找不到 config/engine：确认 compose 里 graph-service 挂了 ../config:/app/config:ro，并看容器日志有无「未找到场景配置目录」"
  fi

  # 图里到底有没有数据。
  #
  # 为什么单列：nodeCount=0 时所有服务都健康、所有接口都返回 code:0，
  # 但大屏写「图数据未就绪」、热门课程排行空、社群分布空。
  # 那种状态从容器层完全看不出来，只有问图本身才知道。
  OV=$(curl -s -m 8 -H "$AUTH" "$BASE/api/graph/overview" 2>/dev/null || true)
  NODES=$(printf '%s' "$OV" | grep -o '"nodeCount":[0-9]*' | head -1 | cut -d: -f2)
  if [ -z "$NODES" ]; then
    sk "图数据非空" "overview 没返回 nodeCount"
  elif [ "$NODES" -gt 0 ]; then
    ck "图数据非空（$NODES 个节点）" 1
  else
    ck "图数据非空" 0 \
      "图里 0 个节点：大屏会显示「图数据未就绪」、热门课程排行与社群分布全空。补数据：curl -X POST '$BASE/api/graph/admin/demo?studentCount=120' -H 'X-Internal-Token: <令牌>'"
  fi

  # 网关到各后端的业务可用性探针。
  #
  # 为什么单列一项：容器的 health 只说明「进程活着、/actuator/health 返回 UP」，
  # 完全不能说明「经网关打到后端能通」。实测踩过：17 个容器全部 healthy、
  # 首页 200，但网关对所有 /api/** 一律返回 503——两条独立原因各中一次：
  #   1) 路由写成 lb://服务名，靠注册中心取实例；本栈不启用注册中心，拿不到实例；
  #   2) 网关 Redis 缺 password，黑名单校验失败、策略=reject，每个 token 都判失效。
  # 这两种状态下容器层全绿，用户一登录就报错。所以这里真的经网关发请求。
  #
  # 判据取「HTTP 状态码不是 5xx」而不是「业务码=0」：
  # 有些接口在数据未就绪时返回 60004 之类的业务码，那说明链路是通的，
  # 用业务码判定会把「没灌数据」误报成「网关挂了」，掩盖真问题。
  probe_via_gateway() {
    local path="$1"; local label="$2"
    local code
    code=$(curl -s -o /dev/null -w '%{http_code}' -m 10 -H "$AUTH" "$BASE$path" 2>/dev/null)
    case "$code" in
      5*|000)
        ck "$label（经网关 $path）" 0 \
          "HTTP $code。503=网关拿不到后端实例（查路由是不是 lb://、profile 是否切到 docker 档）；500=后端内部错误，看 docker logs campus-<服务>" ;;
      *)
        ck "$label（经网关 $path，HTTP $code）" 1 ;;
    esac
  }
  probe_via_gateway "/api/graph/scene/current" "网关→graph 通路"
  probe_via_gateway "/api/users/me"           "网关→user 通路"

  SCENE_LIST=$(curl -s -m 8 -H "$AUTH" "$BASE/api/graph/scene/list" 2>/dev/null || true)
  for sid in campus enterprise hospital; do
    if printf '%s' "$SCENE_LIST" | grep -q "$sid"; then
      ck "场景 $sid 已注册" 1
    else
      ck "场景 $sid 已注册" 0 "scene/list 里没有 $sid，确认 config/engine/scenes/$sid.json 随挂载进了容器"
    fi
  done
fi

# WS 握手：不带 token 时服务端应拒绝（401/403），而不是 404 或 500。
# 判据是"端点存在且做了鉴权"，不是"连接成功"——没 token 却 101 反而是缺陷。
ws=$(code "$BASE/ws/notify" 6)
case "$ws" in
  401|403) ck "WS 端点存在且要求鉴权（/ws/notify）" 1 ;;
  404)     ck "WS 端点存在且要求鉴权（/ws/notify）" 0 "http=404，nginx 到 notification-service 的路由不通" ;;
  101)     ck "WS 端点存在且要求鉴权（/ws/notify）" 0 "http=101，未带 token 却握手成功，鉴权缺失" ;;
  000)     ck "WS 端点存在且要求鉴权（/ws/notify）" 0 "连接失败" ;;
  *)       ck "WS 端点存在且要求鉴权（/ws/notify）" 0 "http=$ws（期望 401/403）" ;;
esac

# 下游路由：经网关探各服务。
#
# 探针路径必须落在网关真实声明的 Path 断言里，不能凭服务名想当然：
#   - user-service 的断言是 /api/users/**，不是 /api/user/**；
#   - file-service 是 /api/files/**，不是 /api/file/**；
# 用错前缀会拿到 404，而那恰好是「路由不存在」的判据，于是把「配好了」
# 误报成「没配」。
#
# 也不能探 /actuator/health：这些服务把 actuator 放在根路径，网关只转 /api/**，
# 且业务接口都要求 JWT，未带 token 时 401 是正常结果。
#
# 所以判据改成「不是 5xx 也不是 404」：
#   404 = 网关没有这条路由（真缺陷）
#   5xx = 网关路由到了但下游不可用（真缺陷）
#   200/401/403 = 链路通，鉴权按预期拒绝了匿名请求（正常）
# 用之前拿到的 TOKEN 带鉴权再探一次，能进一步区分「只是缺 token」还是「真 401」。
# 探针路径必须是各服务真实存在的业务端点。
# 早期版本探的是 /api/<svc>/actuator/health，但 actuator 在各服务里挂在
# 根路径（不带 /api/<svc> 前缀），网关转发过去后后端找不到，回 500——
# 于是「链路通了」被误判成「服务挂了」。这里改用各服务确实注册了的路径。
for spec in users:/api/users/me data:/api/data/jobs \
            graph:/api/graph/scene/current realtime:/api/realtime/metrics \
            ai:/api/ai/status analytics:/api/analytics/screen/overview \
            files:/api/files/quota; do
  svc="${spec%%:*}"
  path="${spec##*:}"
  if [ -n "${TOKEN:-}" ]; then
    c=$(curl -s -o /dev/null -w '%{http_code}' -m 8 -H "Authorization: Bearer $TOKEN" "$BASE$path" 2>/dev/null)
  else
    c=$(code "$BASE$path" 5)
  fi
  case "$c" in
    200|204)    ck "下游 $svc 可达（$path）" 1 ;;
    401|403)    ck "下游 $svc 可达（$path，HTTP $c 鉴权拒绝）" 1 ;;
    404)        ck "下游 $svc 可达" 0 "http=404，网关没有匹配 $path 的路由（查 application-docker.yml 的 Path 断言）" ;;
    502|503|504) ck "下游 $svc 可达" 0 "http=$c，网关路由到了但服务不可用" ;;
    000)        ck "下游 $svc 可达" 0 "连接失败" ;;
    *)          ck "下游 $svc 可达" 0 "http=$c（期望 200/204/401/403）" ;;
  esac
done

echo ""
printf '== 结果：PASS=%d FAIL=%d SKIP=%d ==\n' "$PASS" "$FAIL" "$SKIP"
if [ "$FAIL" -gt 0 ]; then
  echo "排查入口："
  echo "  docker compose -f $COMPOSE_FILE --env-file $ENV_FILE ps"
  echo "  docker compose -f $COMPOSE_FILE --env-file $ENV_FILE logs --tail=80 <服务名>"
  exit 1
fi
exit 0
