#!/usr/bin/env bash
# ============================================================
# 边缘档一键启动（4G 内存机器的完整链路形态）
#
# 起四个服务 + 一个最小 Redis，不依赖 Nacos / Kafka / Neo4j / Neo4j / MinIO。
# 数据库用真实 PostgreSQL 的最小连接池（不用 SQLite 的理由见
# docs/第十六轮边缘档报告.md §3：DDL 用了 IDENTITY/JSONB/ON CONFLICT/pgvector 算子，
# 换库要重写 7 份 schema 与全部 DAO，收益远小于风险）。
#
# 用法：
#   PG_PASSWORD=... JWT_SECRET=... bash scripts/edge-up.sh
#   bash scripts/edge-up.sh --stop      # 停掉本脚本起的所有进程
#   bash scripts/edge-up.sh --status    # 只看状态
#
# 退出码：0 全部 healthy；1 有服务未就绪；2 环境不满足
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

JAVA_HOME="${JAVA_HOME:-$JAVA_HOME}"
JAVA="$JAVA_HOME/bin/java.exe"
PIDFILE=".local/edge-pids"

SERVICES="
graph|backend/graph-service/target/graph-service.jar|8084
auth|backend/auth-service/target/auth-service-1.0.0.jar|8081
user|backend/user-service/target/user-service-1.0.0.jar|8082
gw|backend/api-gateway/target/api-gateway-1.0.0.jar|8080
"

stop_all() {
  echo "== 停止边缘档进程 =="
  for line in $SERVICES; do
    jar=$(printf '%s' "$line" | cut -d'|' -f2)
    wmic process where "name='java.exe' and CommandLine like '%$jar%'" delete >/dev/null 2>&1 || true
  done
  rm -f "$PIDFILE"
  echo "  已停止"
}

status_all() {
  echo "== 边缘档状态 =="
  local ok=0 all=0
  for line in $SERVICES; do
    name=$(printf '%s' "$line" | cut -d'|' -f1)
    port=$(printf '%s' "$line" | cut -d'|' -f3)
    all=$((all+1))
    st=$(curl -s -m 2 "http://127.0.0.1:$port/actuator/health" 2>/dev/null | grep -o '"status":"[A-Z]*"' | head -1 | cut -d'"' -f4)
    [ "$st" = "UP" ] && ok=$((ok+1))
    printf '  %-6s :%-5s %s\n' "$name" "$port" "${st:-无响应}"
  done
  echo "  $ok/$all healthy"
  [ "$ok" -eq "$all" ]
}

case "${1:-}" in
  --stop) stop_all; exit 0 ;;
  --status) status_all; exit $? ;;
esac

# ---------- 前置 ----------
echo "== 前置检查 =="
[ -x "$JAVA" ] || { echo "[FATAL] 找不到 java: $JAVA" >&2; exit 2; }
: "${PG_PASSWORD:?需要 PG_PASSWORD（口令只从环境变量读）}"
: "${JWT_SECRET:?需要 JWT_SECRET（≥32 字节，网关与 auth 必须一致）}"
[ "${#JWT_SECRET}" -ge 32 ] || { echo "[FATAL] JWT_SECRET 长度 ${#JWT_SECRET} < 32" >&2; exit 2; }
echo "  java: $JAVA"
echo "  JWT_SECRET 长度: ${#JWT_SECRET}"

for line in $SERVICES; do
  jar=$(printf '%s' "$line" | cut -d'|' -f2)
  [ -f "$jar" ] || { echo "[FATAL] 缺 $jar，先执行 backend 构建" >&2; exit 2; }
done

# PG 可达性：edge 档用真实 PG，连不上会每个服务各报一次 Hikari 初始化失败，日志很难读
PGHOST="${PG_HOST:-127.0.0.1}"; PGPORT="${PG_PORT:-5432}"
if command -v powershell >/dev/null 2>&1; then
  reachable=$(powershell -NoProfile -Command "(Test-NetConnection -ComputerName $PGHOST -Port $PGPORT -WarningAction SilentlyContinue).TcpTestSucceeded" 2>/dev/null | tr -d '\r')
  [ "$reachable" = "True" ] || { echo "[FATAL] PG $PGHOST:$PGPORT 不可达" >&2; exit 2; }
  echo "  PG: $PGHOST:$PGPORT 可达"
fi

# Redis：可选。缺了服务仍能起（health 探针已关），但令牌黑名单与设备会话降级
REDIS_HOST="${REDIS_HOST:-127.0.0.1}"; REDIS_PORT="${REDIS_PORT:-6379}"
if command -v powershell >/dev/null 2>&1; then
  r=$(powershell -NoProfile -Command "(Test-NetConnection -ComputerName $REDIS_HOST -Port $REDIS_PORT -WarningAction SilentlyContinue).TcpTestSucceeded" 2>/dev/null | tr -d '\r')
  if [ "$r" = "True" ]; then echo "  Redis: $REDIS_HOST:$REDIS_PORT 可达"
  else echo "  [WARN] Redis $REDIS_HOST:$REDIS_PORT 不可达：令牌黑名单与设备会话列表会降级"; fi
fi

# ---------- 建 edge 专用库 ----------
# 边缘档用独立库（campus_*_edge）而不是独立 schema：PG 里 schema 不存在时，
# spring.sql.init 的建表会报「创建中没有选择模式」直接启动失败，schema 得先手工建，
# 等于给一键启动加了一道手工前置。独立库连进去默认就是 public，建表零准备。
# 库不存在时在这里建，已存在则跳过。
echo ""
echo "== 准备 edge 专用库 =="
PSQL_BIN="${PSQL_BIN:-/c/Program Files/PostgreSQL/18/bin/psql.exe}"
if [ -x "$PSQL_BIN" ]; then
  export PGPASSWORD="$PG_PASSWORD"
  for db in "${EDGE_DB_AUTH:-campus_auth_edge}" "${EDGE_DB_USER:-campus_user_edge}" "${EDGE_DB_GRAPH:-campus_graph_edge}"; do
    exists=$("$PSQL_BIN" -h "$PGHOST" -p "$PGPORT" -U "${PG_USER:-postgres}" -d postgres \
      -tAc "select 1 from pg_database where datname='$db'" 2>/dev/null | tr -d ' \r')
    if [ "$exists" = "1" ]; then
      echo "  已存在: $db"
    else
      "$PSQL_BIN" -h "$PGHOST" -p "$PGPORT" -U "${PG_USER:-postgres}" -d postgres \
        -c "CREATE DATABASE $db" >/dev/null 2>&1 && echo "  已创建: $db" \
        || echo "  [WARN] 创建 $db 失败，服务可能起不来"
    fi
  done
else
  echo "  [WARN] 找不到 psql（$PSQL_BIN），跳过建库。若库不存在，服务启动时会报建表失败"
fi

# ---------- 启动 ----------
# JVM 参数：小堆 + 串行 GC + 只编译到 C1（TieredStopAtLevel=1）。
# 边缘设备 CPU 弱，C2 编译线程与代码缓存是纯开销；C1 足够跑演示链路。
JOPT="${EDGE_JAVA_OPTS:--Xms32m -Xmx192m -XX:MaxMetaspaceSize=96m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8}"

echo ""
echo "== 启动（JVM: $JOPT）=="
mkdir -p .local
: > "$PIDFILE"
for line in $SERVICES; do
  name=$(printf '%s' "$line" | cut -d'|' -f1)
  jar=$(printf '%s' "$line" | cut -d'|' -f2)
  port=$(printf '%s' "$line" | cut -d'|' -f3)
  # 内部令牌的配置键是 graph.sync.internal-token，不是 graph.internal-token。
  # GraphProperties.Sync 是嵌套类，字段 internalToken 落在 Sync 下。
  # 实测踩过三次：先试 --graph.internal-token=（键错，静默忽略），
  # 再试环境变量 GRAPH_INTERNAL_TOKEN（Spring 只能把 GRAPH_INTERNAL_TOKEN 绑到
  # graph.internal-token，同样落不到 sync 下），灌图接口一直 30003。
  # 正确写法是命令行 --graph.sync.internal-token= 或环境变量 GRAPH_SYNC_INTERNAL_TOKEN。
  # 用命令行参数传，不用环境变量前缀。
  # 实测踩过：在 MSYS bash 里写 `VAR=xxx "$JAVA" ... &`，进程命令行里看不到该变量，
  # 服务端取到的仍是空串。命令行参数是所见即所得，不依赖 shell 的变量传递语义。
  if [ "$name" = "graph" ] && [ -n "${GRAPH_INTERNAL_TOKEN:-}" ]; then
    "$JAVA" $JOPT -jar "$jar" --spring.profiles.active=edge \
      --graph.sync.internal-token="$GRAPH_INTERNAL_TOKEN" > ".local/edge-$name.log" 2>&1 &
  else
    "$JAVA" $JOPT -jar "$jar" --spring.profiles.active=edge > ".local/edge-$name.log" 2>&1 &
  fi
  echo "  $name :$port → .local/edge-$name.log"
done

echo ""
echo "== 等 healthy（最多 180s）=="
for i in $(seq 1 180); do
  if status_all >/dev/null 2>&1; then echo "  全部 UP，用时 ${i}s"; break; fi
  sleep 1
  if [ "$i" -eq 180 ]; then echo "  [FAIL] 超时"; status_all; exit 1; fi
done

echo ""
status_all || exit 1
echo ""
echo "== 内存 =="
# 内存统计已移除，需要时用 docker stats 观察
