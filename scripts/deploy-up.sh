#!/usr/bin/env bash
# ============================================================
# 一键启动全量栈（deploy/docker-compose.full.yml）
#
# 为什么需要这个脚本而不是让人直接敲 docker compose：
#   全量栈有 17 个服务，启动前必须确认三件"不检查就会在几分钟后才失败"的事——
#   1) .env.full 在不在、必填项有没有漏（compose 会在解析阶段报错，但报错信息夹在一堆输出里）；
#   2) 宿主端口有没有被占（80/8080-8089），占了的话容器起不来但 compose 仍显示 created；
#   3) 局域网 IP 能不能自动识别（决定 WebSocket 来源默认值填什么，填错就是"页面能开、通知连不上"）。
#   这三件都是"早发现 10 秒"和"晚发现 10 分钟"的差别。
#
# 用法：
#   bash scripts/deploy-up.sh                 # 启动，等全部 healthy
#   bash scripts/deploy-up.sh --no-wait       # 启动后立即返回（不等健康）
#   bash scripts/deploy-up.sh --build         # 强制重建镜像
#   bash scripts/deploy-up.sh --env FILE      # 指定环境变量文件（默认 deploy/.env.full）
#
# 退出码：0 全部服务 healthy；1 启动失败或有服务不健康；2 前置条件不满足
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

COMPOSE_FILE="deploy/docker-compose.full.yml"
ENV_FILE="deploy/.env.full"
WAIT=1; DO_BUILD=""
for a in "$@"; do
  case "$a" in
    --no-wait) WAIT=0 ;;
    --build) DO_BUILD="--build" ;;
    --env) shift; ENV_FILE="${1:-}" ;;
    --env=*) ENV_FILE="${a#*=}" ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "[FATAL] 未知参数: $a" >&2; exit 2 ;;
  esac
done

say() { printf '%s\n' "$*"; }
die() { printf '[FATAL] %s\n' "$*" >&2; exit 2; }

# ---------- 1. 前置检查 ----------
say "== 前置检查 =="

command -v docker >/dev/null 2>&1 || die "找不到 docker"
docker compose version >/dev/null 2>&1 || die "docker compose 不可用（需要 v2 插件）"
say "  docker: $(docker compose version --short 2>/dev/null || echo unknown)"

[ -f "$COMPOSE_FILE" ] || die "找不到 $COMPOSE_FILE"
[ -f "$ENV_FILE" ] || die "找不到 $ENV_FILE。先执行：cp deploy/.env.full.example $ENV_FILE 并填写口令"

# 必填项检查：这些变量在 compose 里都带 :?，缺了会在解析阶段失败。
# 在这里先查一遍，是为了把"缺哪个"直接说出来，而不是让人从 compose 的报错里找。
MISSING=""
for k in PG_USER PG_PASSWORD REDIS_PASSWORD JWT_SECRET NEO4J_PASSWORD MINIO_ROOT_PASSWORD NOTIFY_WS_ALLOWED_ORIGINS GRAPH_INTERNAL_TOKEN; do
  v=$(grep -E "^[[:space:]]*${k}=" "$ENV_FILE" | tail -1 | cut -d= -f2-)
  case "${v:-}" in
    ""|change-me*|change-me-to-a-random-32-bytes-or-longer-secret)
      MISSING="$MISSING $k" ;;
  esac
done
[ -n "$MISSING" ] && die "以下变量未填或仍是占位值：$MISSING"
say "  env: $ENV_FILE 必填项齐全"

# JWT 长度：契约要求 ≥32 字节，短了服务启动时会抛，但那时已经等了 40 秒
JWT=$(grep -E '^[[:space:]]*JWT_SECRET=' "$ENV_FILE" | tail -1 | cut -d= -f2-)
if [ "${#JWT}" -lt 32 ]; then
  die "JWT_SECRET 长度 ${#JWT} 字节，契约要求 ≥32。生成：openssl rand -base64 48"
fi
say "  JWT_SECRET 长度 ${#JWT} 字节（≥32）"

# 档案同步用 node 生成请求体。没装 node 时脚本会静默跳过档案同步，
# 表现是大屏学生数与图节点数不一致——与其那样，不如提前说清楚。
command -v node >/dev/null 2>&1 || say "  [WARN] 找不到 node：首次部署的档案同步会跳过（大屏学生数可能显示旧值）"

# 端口占用：只在宿主端口被别的进程占住时报错。
# 不检查容器名冲突——docker 自己会报，且 compose 会重建同名容器。
OCCUPIED=""
for p in 80 8080 8081 8082 8083 8084 8085 8086 8087 8088 8089 5432 6379 7474 7687 9000 9001 9092 8848; do
  if command -v ss >/dev/null 2>&1; then
    ss -ltn 2>/dev/null | grep -q ":${p} " && OCCUPIED="$OCCUPIED $p"
  elif command -v netstat >/dev/null 2>&1; then
    netstat -ltn 2>/dev/null | grep -q ":${p} " && OCCUPIED="$OCCUPIED $p"
  fi
done
if [ -n "$OCCUPIED" ]; then
  say "  [WARN] 以下宿主端口已被占用：$OCCUPIED"
  say "         若占用者是本栈上次启动的容器，可忽略；否则改 .env.full 里的端口映射"
fi

# 局域网 IP：只做提示，不阻断。填 WS 来源时要用它。
LAN_IP=""
if command -v ip >/dev/null 2>&1; then
  LAN_IP=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i=="src") print $(i+1); exit}')
fi
[ -z "$LAN_IP" ] && command -v ipconfig >/dev/null 2>&1 && \
  LAN_IP=$(ipconfig 2>/dev/null | grep -A2 -i "IPv4" | grep -oE '[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+' | head -1)
if [ -n "$LAN_IP" ]; then
  say "  局域网 IP: $LAN_IP"
  say "  若其它设备访问不了，检查 $ENV_FILE 的 NOTIFY_WS_ALLOWED_ORIGINS 是否包含 http://$LAN_IP"
fi

# 把 .env.full 读进当前 shell。
#
# 为什么必须显式 source：compose 自己会读 --env-file 来渲染模板，但脚本后半段
# 要直接用 GRAPH_INTERNAL_TOKEN / DEMO_PWD_ADMIN 发 HTTP 请求。之前缺这一步，
# 那两个变量在脚本里恒为空，于是「灌演示数据」和「同步学生档案」两段永远走
# [SKIP] 分支——表现是服务全绿、大屏全空，且日志里只有一行轻描淡写的 SKIP。
#
# set -a 让读取到的变量自动 export，子进程（curl/node）也能看到。
set -a
# shellcheck disable=SC1090
. "$ENV_FILE" 2>/dev/null || die "读取 $ENV_FILE 失败"
set +a

# ---------- 2. 启动 ----------
say ""
say "== 启动（$COMPOSE_FILE）=="
docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" up -d $DO_BUILD
RC=$?
if [ "$RC" -ne 0 ]; then
  say ""
  say "[FAIL] compose up 返回 $RC。看详细日志：docker compose -f $COMPOSE_FILE --env-file $ENV_FILE logs --tail=50"
  exit 1
fi

# ---------- 2.5 数据库幂等初始化 ----------
#
# 为什么在 compose up 之后再跑一遍 SQL：
# docker-entrypoint-initdb.d 只在数据卷「首次初始化」时执行一次。卷一旦存在，
# 之后改了 schema 脚本、或者首次执行中途被某个语句的错误打断，都不会重跑。
# 实测踩过：01-init-postgres.sql 里裸写 CREATE DATABASE 遇到已存在的库就中断，
# 只建出 campus_auth，其余 9 个库全缺，所有下游启动即 database does not exist。
#
# 这里逐脚本重放一遍。所有脚本都写成幂等的（CREATE TABLE/VIEW IF NOT EXISTS、
# 建库用 DO 块判存在、数据用 ON CONFLICT DO UPDATE），重复执行只更新不翻倍。
#
# 失败不阻断：数据库脚本出问题会让后续数据步骤报错，但服务本身可能仍可用，
# 把真实的失败信息留在日志里比直接退出更有用。
say ""
say "== 数据库幂等初始化 =="
DB_DIR="deploy/db"
DB_CONTAINER="campus-postgres"
if ! docker ps --format '{{.Names}}' | grep -qx "$DB_CONTAINER"; then
  say "  [WARN] $DB_CONTAINER 未运行，跳过数据库初始化"
else
  # 把 SQL 目录整体拷进容器，避免为每个文件做一次 docker cp
  docker cp "$DB_DIR" "$DB_CONTAINER":/tmp/db >/dev/null 2>&1
  # 每个脚本要连哪个库：01 是「建库」，必须连 postgres；
  # 02-05 与 11 是共享表与演示数据，落在 campus_auth；
  # 06 是 user-service 自己那个库的表（它连 campus_user，不能建在 campus_auth）。
  # 写成 "文件名:库名"，nullglob 无所谓，文件不存在时下面的 -f 会跳过。
  for spec in 01-init-postgres.sql:postgres \
              02-schema-postgres.sql:campus_auth \
              03-views-postgres.sql:campus_auth \
              04-demo-user.sql:campus_auth \
              05-demo-student.sql:campus_auth \
              06-init-user-db.sql:campus_user \
              11-views-campus-data.sql:campus_auth; do
    f="${spec%%:*}"
    TARGET_DB="${spec##*:}"
    [ -f "$DB_DIR/$f" ] || continue
    OUT=$(docker exec "$DB_CONTAINER" psql -U "${PG_USER:-postgres}" -d "$TARGET_DB" \
            -v ON_ERROR_STOP=0 -f "/tmp/db/$f" 2>&1)
    if printf '%s' "$OUT" | grep -qiE '^psql:.*(ERROR|FATAL)'; then
      ERRS=$(printf '%s' "$OUT" | grep -icE '^psql:.*(ERROR|FATAL)')
      say "  $f 有 $ERRS 条语句报错（其余已执行，详见下方）"
      printf '%s\n' "$OUT" | grep -iE '^psql:.*(ERROR|FATAL)' | head -3 | sed 's/^/      /'
    else
      say "  $f 已完成"
    fi
  done

  # data-service 的 ods_* 表在 02 里定义，但那份脚本在 campus_auth 上执行，
  # 而 data-service 连的是 campus_data。PG 不支持跨库建表，这里用 pg_dump
  # 把结构复制过去。表清单与 DataController/湖仓作业实际读写的表一致。
  # 幂等：COPY 前先判存在，已有就跳过。
  DATA_TBLS="ods_student ods_course ods_club ods_consume ods_borrow ods_score \
             ods_lib_gate ods_club_member ods_dorm ods_dorm_assign ods_honor \
             ods_course_selection lake_job data_quality_report"
  EXIST=$(docker exec "$DB_CONTAINER" psql -U "${PG_USER:-postgres}" -d campus_data -tAc \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'" 2>/dev/null | tr -d '[:space:]')
  if [ "${EXIST:-0}" -lt 10 ]; then
    ARGS=""
    for t in $DATA_TBLS; do ARGS="$ARGS -t $t"; done
    # shellcheck disable=SC2086
    docker exec "$DB_CONTAINER" sh -c "pg_dump -U ${PG_USER:-postgres} -d campus_auth --schema-only $ARGS > /tmp/data_ddl.sql" >/dev/null 2>&1
    docker exec "$DB_CONTAINER" psql -U "${PG_USER:-postgres}" -d campus_data -f /tmp/data_ddl.sql >/dev/null 2>&1
    N=$(docker exec "$DB_CONTAINER" psql -U "${PG_USER:-postgres}" -d campus_data -tAc \
      "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'" 2>/dev/null | tr -d '[:space:]')
    say "  campus_data 已建表（${N:-0} 张）"
  else
    say "  campus_data 已有 $EXIST 张表，跳过"
  fi
fi

# ---------- 2.6 演示账号口令对齐 ----------
#
# 04-demo-user.sql 里的 password 是写死的 BCrypt 摘要，对应一个脚本外的明文口令。
# DEPLOY 时 .env.full 里配的是 DEMO_PWD_ADMIN，两者对不上就登录失败（code 20006），
# 而报错只说「账号或密码错误」，看不出是哈希不匹配。
#
# 这里用 DEMO_PWD_ADMIN 现场重算摘要并覆盖四个演示账号，让库里的口令与环境变量一致。
# 哈希在容器内用 python3+bcrypt 生成；容器没装 bcrypt 就退回 pgcrypto 的 crypt()。
# 失败不阻断，口令不一致时登录会失败但服务本身可用。
if [ -n "${DEMO_PWD_ADMIN:-}" ] && docker ps --format '{{.Names}}' | grep -qx campus-postgres; then
  say ""
  say "== 演示账号口令对齐 =="
  # 口令走 stdin 而不是命令行参数：docker exec 的 argv 在宿主机 ps 里可见，
  # 塞进参数等于把明文口令打印到进程列表，换 stdin 后只看到 python3。
  HASH=$(printf '%s' "$DEMO_PWD_ADMIN" | docker exec -i campus-postgres python3 -c "
import bcrypt, sys
pw = sys.stdin.buffer.read().strip()
sys.stdout.write(bcrypt.hashpw(pw, bcrypt.gensalt(rounds=10)).decode())
" 2>/dev/null || true)
  if [ -z "$HASH" ]; then
    # 退路：pgcrypto 的 crypt() 也是 bcrypt，Spring 的 BCryptPasswordEncoder 能识别 $2a$
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "CREATE EXTENSION IF NOT EXISTS pgcrypto" >/dev/null 2>&1
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -tAc \
      "SELECT crypt('$DEMO_PWD_ADMIN', gen_salt('bf', 10))" 2>/dev/null > /tmp/_hash.txt || true
    HASH=$(tr -d '[:space:]' < /tmp/_hash.txt 2>/dev/null || true)
    rm -f /tmp/_hash.txt
  fi
  if [ -n "$HASH" ]; then
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "UPDATE sys_user SET password = '$HASH' WHERE account = 'admin'" \
      >/dev/null 2>&1
    # 其余账号直接复制 admin 的摘要。逐账号拼 '$HASH' 时 shell 会展开 $，
    # 摘要里的 $2b$10$... 会被吃掉，写进库的哈希残缺、登录仍报 20006。
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "UPDATE sys_user SET password = (SELECT password FROM sys_user WHERE account = 'admin') \
        WHERE account IN ('20210001','10001','20001','1001','1002','7001','7002')" \
      >/dev/null 2>&1
    say "  已按 DEMO_PWD_ADMIN 更新演示账号口令"
  else
    say "  [WARN] 生成口令摘要失败（容器缺少 bcrypt 与 pgcrypto），登录可能失败"
  fi
fi

# ---------- 3. 等健康 ----------
if [ "$WAIT" -eq 0 ]; then
  say ""
  say "== 已启动（--no-wait，不等健康）=="
  say "  查看状态：bash scripts/deploy-health.sh"
  exit 0
fi

say ""
say "== 等待全部服务 healthy（最多 300 秒）=="
DEADLINE=$(( $(date +%s) + 300 ))
while [ "$(date +%s)" -lt "$DEADLINE" ]; do
  UNHEALTHY=$(docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" ps --format '{{.Name}} {{.Health}}' 2>/dev/null \
    | grep -v ' healthy$' | grep -v '^$' | wc -l)
  if [ "$UNHEALTHY" -eq 0 ]; then
    say "  全部 healthy"
    break
  fi
  sleep 5
done

# ---------- 4. 首次部署补数据 ----------
#
# 为什么必须做：容器起来、健康检查全绿，图里却是 0 个节点。
# 大屏会显示「图数据未就绪」「热门课程排行：当前场景暂无该指标」，
# 用户第一反应是功能没做，实际是演示数据没灌。这一步把它补齐。
#
# 幂等：重复执行只是把同一批数据再写一次（按业务主键 upsert），不会翻倍。
# 失败不阻断部署：数据是锦上添花，服务本身可用更重要；失败时给出可复制的补救命令。
say ""
say "== 灌演示数据与算法（首次部署）=="

SEED_FLAG="${SKIP_SEED:-0}"
if [ "$SEED_FLAG" = "1" ]; then
  say "  已用 SKIP_SEED=1 跳过"
else
  GRAPH_BASE="${GRAPH_BASE:-http://127.0.0.1:8084}"
  TOKEN="${GRAPH_INTERNAL_TOKEN:-}"
  if [ -z "$TOKEN" ]; then
    say "  [SKIP] 未设置 GRAPH_INTERNAL_TOKEN，跳过灌数据"
    say "         手工补：curl -X POST '$GRAPH_BASE/api/graph/admin/demo?studentCount=120' -H 'X-Internal-Token: <令牌>'"
  else
    # 等 graph 就绪：它依赖 postgres/neo4j/kafka 三个 healthy，往往最后起来
    READY=0
    for _ in $(seq 1 30); do
      if curl -fsS -m 3 -H "X-Internal-Token: $TOKEN" "$GRAPH_BASE/api/graph/overview" >/dev/null 2>&1; then
        READY=1; break
      fi
      sleep 2
    done
    if [ "$READY" -ne 1 ]; then
      say "  [WARN] graph-service 10 分钟内未就绪，跳过灌数据"
    else
      # 三个业务域各灌一份，规模按演示需要定：校园 1000、企业 500、医院 300。
      #
      # 为什么逐场景切换后再灌：灌数据接口只接受「当前生效场景」或「已叠加进当前场景的包」，
      # 不切场景直接灌会被拒（40001）。而切换会按 graphLabel 清掉旧场景节点，
      # 所以三个场景的数据互不叠加——这一点由 purge 逻辑保证，实测校园 992 / 企业 500 / 医院 300。
      #
      # 校园是 16 类实体（含叠加的接单与跑腿能力包），1000/16 向下取整得 62，实际 992 个；
      # 差 8 个是取整损耗，不是漏灌。企业与医院各 5 类，除得尽。
      for spec in campus:1000 enterprise:500 hospital:300; do
        SID="${spec%%:*}"
        TOTAL="${spec##*:}"
        SW=$(curl -sS -m 30 -X POST -H "X-Internal-Token: $TOKEN" \
          "$GRAPH_BASE/api/graph/scene/switch?sceneId=$SID&operator=deploy&reason=first-deploy" 2>/dev/null)
        if ! printf '%s' "$SW" | grep -q '"code":0'; then
          say "  [WARN] 切到 $SID 失败，跳过该场景：$(printf '%s' "$SW" | head -c 100)"
          continue
        fi
        SEED=$(curl -sS -m 180 -X POST -H "X-Internal-Token: $TOKEN" \
          "$GRAPH_BASE/api/graph/admin/demo?scene=$SID&total=$TOTAL" 2>/dev/null)
        if printf '%s' "$SEED" | grep -q '"code":0'; then
          PER=$(printf '%s' "$SEED" | grep -o '"perType":[0-9]*' | head -1 | cut -d: -f2)
          TYPES=$(printf '%s' "$SEED" | grep -o '"entityTypes":[0-9]*' | head -1 | cut -d: -f2)
          say "  $SID 已灌入（目标 $TOTAL，每类 ${PER:-?} × ${TYPES:-?} 类）"
        else
          say "  [WARN] $SID 灌数据失败：$(printf '%s' "$SEED" | head -c 120)"
        fi
      done
      # 灌完停在校园：它是默认场景，部署完打开页面看到的应该是它。
      curl -sS -m 30 -X POST -H "X-Internal-Token: $TOKEN" \
        "$GRAPH_BASE/api/graph/scene/switch?sceneId=campus&operator=deploy&reason=back-to-default" >/dev/null 2>&1
      # 档案表同步：大屏的「学生总数」取档案表（权威口径），而灌图只写图不写档案。
      # 不同步的话大屏显示 2、图里 120，两个数都是真的却看起来像算错了。
      # 学生 ID 与 graph-service 的生成规则一致（20210000 + 序号）。
      # 档案接口要 JWT，且需要 user:student:list 权限——学生账号没有这个权限，
      # 用学生口令登录会拿到 30001 角色无权访问。这里用管理员账号。
      # 口令只从环境变量读，本文件不留默认值：留默认值等于把口令写进仓库。
      BASE="${BASE_URL:-http://127.0.0.1:8080}"
      AUTH_HDR=""
      ARCHIVE_PW="${DEMO_PWD_ADMIN:-${DEMO_PWD:-}}"
      if [ -n "$ARCHIVE_PW" ]; then
        TK=$(curl -sS -m 15 -X POST -H 'Content-Type: application/json' \
          -d "{\"account\":\"${ACC_ADMIN:-admin}\",\"password\":\"$ARCHIVE_PW\"}" \
          "$BASE/api/auth/login" 2>/dev/null \
          | grep -o '"token":"[^"]*"' | head -1 | cut -d'"' -f4)
        [ -n "$TK" ] && AUTH_HDR="Authorization: Bearer $TK"
      fi

      # 档案数量与校园灌图的实体规模对齐：校园每类 62 个、共 16 类，其中 Student 62 个。
      # 但大屏的「学生总数」取档案表，用户期望看到的是一批像样的学生数，
      # 所以这里按学生节点的实际数量（perType × 1）生成，不是 1000——
      # 图里 Student 就是 62 个，档案写成 1000 会让两个数又对不上。
      #
      # 学生 ID 与 graph-service 的生成规则一致（20210000 + 序号，四舍五入到 0001 起）。
      STUDENT_N=62
      ARCHIVE_BODY=$(node -e "
        const n = $STUDENT_N
        const a = []
        for (let s = 1; s <= n; s++) {
          a.push({ studentId: 20210000 + s, name: '学生' + s,
                   deptName: '院系' + (s % 5 + 1), className: '班级' + (2000 + s % 20),
                   grade: 2021, deptId: s % 5 + 1, classId: 2000 + s % 20 })
        }
        process.stdout.write(JSON.stringify(a))
      " 2>/dev/null)
      if [ -z "$AUTH_HDR" ]; then
        say "  [SKIP] 未设置 DEMO_PWD_ADMIN / DEMO_PWD，无法登录，跳过档案同步"
        say "         不同步时大屏「学生总数」显示档案旧值，与图里的数量不一致"
        say "         手工补：curl -X POST '$BASE/api/users/students/archive' -H 'Authorization: Bearer <admin令牌>' -d @students.json"
      elif [ -n "$ARCHIVE_BODY" ]; then
        AR=$(curl -sS -m 120 -X POST -H "$AUTH_HDR" -H 'Content-Type: application/json' \
          -d "$ARCHIVE_BODY" "$BASE/api/users/students/archive" 2>/dev/null)
        if printf '%s' "$AR" | grep -q '"code":0'; then
          say "  学生档案已同步"
        else
          say "  [WARN] 档案同步失败：$(printf '%s' "$AR" | head -c 100)"
          say "         大屏「学生总数」会显示档案里的旧值而不是图里的数量"
        fi
      else
        say "  [WARN] 没生成档案请求体（node 不可用？），跳过档案同步"
      fi

      # 算法结果不跑的话「热门课程排行」「社群分布」两个板块永远是空的，
      # 而它们看起来像功能缺失，实际只是没算。
      for algo in pagerank lpa wcc; do
        R=$(curl -sS -m 120 -X POST -H "X-Internal-Token: $TOKEN" "$GRAPH_BASE/api/graph/algo/$algo" 2>/dev/null)
        if printf '%s' "$R" | grep -q '"code":0'; then
          say "  算法 $algo 已执行"
        else
          say "  [WARN] 算法 $algo 失败：$(printf '%s' "$R" | head -c 80)"
        fi
      done
    fi
  fi
fi

# ---------- 6. 演示数据自动灌入 ----------
#
# 所有「启动服务就自动有数据」的诉求都在这一步落地：
# 三场景图（共存不清）、算法、学生画像、实时指标、预警、入馆、
# AI 演示视图、账号口令对齐——demo-reset.sh 一个脚本全包。
# 幂等可重复执行；SKIP_DEMO_DATA=1 可跳过。
DEMO_FLAG="${SKIP_DEMO_DATA:-0}"
if [ "$DEMO_FLAG" = "1" ]; then
  say ""
  say "== 已用 SKIP_DEMO_DATA=1 跳过演示数据 =="
else
  say ""
  say "== 灌入演示数据（三场景共存）=="
  bash scripts/demo-reset.sh --env-file "$ENV_FILE" || \
    say "  [WARN] 演示数据灌入有失败项，详见上方输出；服务本身不受影响"
fi

say ""
say "== 健康检查 =="
bash scripts/deploy-health.sh --env-file "$ENV_FILE"
exit $?
