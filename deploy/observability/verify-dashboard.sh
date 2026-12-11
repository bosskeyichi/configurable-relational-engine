#!/usr/bin/env bash
# ============================================================
# 可观测面板查询验证器
#
# 要回答的问题：deploy/observability/grafana-dashboard-graph-audit.json 里
# 每条面板 SQL，在真实 PostgreSQL 上能不能跑、跑出来是不是空的。
#
# 为什么必须验证：dashboard JSON 是纯文本，写错了 Grafana 不会在提交时拦你，
# 要等有人打开面板才发现「No data」或语法错误。而「No data」有两种含义——
# 真没异常，或者查询本身就错了。不验证的话，后者会被当成前者读。
#
# 三个曾经踩过的坑，都在这里防住了：
#   1) 管道会吞掉 psql 的退出码：cmd 2>&1 | tr -d '\r' 的 $? 是 tr 的，不是 psql 的。
#      于是语法错误被当成"有输出=有数据"，12 条查询全绿而实际全是报错。
#      做法：把输出落到临时文件，先取 psql 的退出码，再读文件。
#   2) Windows 版 psql 用 -c 传中文会报「无效的 UTF8 编码字节顺序」：
#      -c 的参数经 MSYS 传给原生 exe 时按 GBK 字节走。做法：SQL 一律写临时文件用 -f 执行。
#   3) Grafana 多值变量 All 时展开成空串，模板里的 IN ($scene) 会变成 IN () 语法错误。
#      做法：模板改成 ('$scene' = '' OR col = ANY(string_to_array('$scene', ',')))。
#
# 退出码：0 全部查询可执行且造数后非空；1 有查询报错或造数后为空；2 环境不可用
# 用法：
#   PG_PASSWORD=... bash deploy/observability/verify-dashboard.sh
#   ... --keep      保留测试数据，便于手工打开面板看效果
#   ... --no-seed   只用库里现有数据（此时允许返回空，只验证可执行性）
# ============================================================
set -u
cd "$(dirname "$0")/../.." || exit 1

DASHBOARD="deploy/observability/grafana-dashboard-graph-audit.json"
SEED="deploy/observability/seed-probe.sql"
CLEANUP="deploy/observability/cleanup-probe.sql"
PROBE_TENANT="t12probe"
PROBE_SCENE="campus,runners"

KEEP=0; DO_SEED=1
for a in "$@"; do
  case "$a" in
    --keep) KEEP=1 ;;
    --no-seed) DO_SEED=0 ;;
    -h|--help) sed -n '2,32p' "$0"; exit 0 ;;
    *) echo "[FATAL] 未知参数: $a" >&2; exit 2 ;;
  esac
done

PSQL="${PSQL:-/c/Program Files/PostgreSQL/18/bin/psql.exe}"
PG_HOST="${PG_HOST:-127.0.0.1}"
PG_PORT="${PG_PORT:-5432}"
PG_USER="${PG_USER:-postgres}"
PG_DB="${PG_DB:-campus_graph}"

# 密码只从环境变量读，脚本里不出现任何默认值或字面量
if [ -z "${PG_PASSWORD:-}" ]; then
  echo "[FATAL] 未设置 PG_PASSWORD。密码只从环境变量读取，脚本不提供默认值。" >&2
  exit 2
fi
export PGPASSWORD="$PG_PASSWORD"

if [ ! -x "$PSQL" ]; then
  echo "[FATAL] 找不到 psql: $PSQL" >&2
  exit 2
fi

# -w：口令不对时直接失败，不进交互等待。少了它，PGPASSWORD 没生效的脚本会挂住而不是报错。
psql_run() { # infile -> stdout, 返回 psql 的真实退出码
  "$PSQL" -h "$PG_HOST" -p "$PG_PORT" -U "$PG_USER" -d "$PG_DB" -w \
    -v ON_ERROR_STOP=1 -tA -f "$1"
}

TMP="${TMPDIR:-/tmp}/verify-dashboard.$$"
mkdir -p "$TMP"
trap 'rm -rf "$TMP"' EXIT

printf 'SELECT 1;\n' > "$TMP/probe.sql"
if ! psql_run "$TMP/probe.sql" > "$TMP/probe.out" 2>"$TMP/probe.err"; then
  echo "[FATAL] 连不上 $PG_HOST:$PG_PORT/$PG_DB" >&2
  sed -n '1,3p' "$TMP/probe.err" >&2
  exit 2
fi
if [ "$(tr -d '\r' < "$TMP/probe.out" | tr -d '[:space:]')" != "1" ]; then
  echo "[FATAL] 连通性探测返回异常结果" >&2
  exit 2
fi

if [ "$DO_SEED" -eq 1 ]; then
  echo "== 造测试数据（tenant_id=$PROBE_TENANT）=="
  if ! "$PSQL" -h "$PG_HOST" -p "$PG_PORT" -U "$PG_USER" -d "$PG_DB" -w \
       -v ON_ERROR_STOP=1 -q -f "$SEED" >"$TMP/seed.out" 2>&1; then
    echo "[FATAL] 造数失败：" >&2
    sed -n '1,5p' "$TMP/seed.out" >&2
    exit 2
  fi
  echo "   完成"
fi

# 宏展开与 SQL 抽取都在独立 mjs 里做：node -e 的脚本要穿过 bash 单引号，
# 正则里的反斜杠与 $ 会被吃一层（第一版就是这样把 12 条查询全展开成语法错误的）。
EXPAND="deploy/observability/expand-queries.mjs"
N=$(node "$EXPAND" list "$DASHBOARD" "$TMP/queries.json") || { echo "[FATAL] 解析 dashboard 失败" >&2; exit 2; }
if [ "${N:-0}" -lt 1 ]; then
  echo "[FATAL] dashboard 里没有抽到任何 SQL" >&2
  exit 2
fi

FROM_TS="2026-12-04T00:00:00Z"
TO_TS="2026-12-07T00:00:00Z"

echo ""
echo "== 逐条验证（时间窗 $FROM_TS ~ $TO_TS，租户 $PROBE_TENANT，场景 $PROBE_SCENE）=="
PASS=0; FAIL=0; i=0
while [ "$i" -lt "$N" ]; do
  # 宏替换：$__timeFrom()/$__timeTo() 展开为带引号的时间字面量；$tenant/$scene 展开为变量取值。
  # 场景变量在模板里不写引号——多值展开的引号形态不稳定，这里只给裸值，模板用 string_to_array 拆。
  node "$EXPAND" one "$DASHBOARD" "$i" "$FROM_TS" "$TO_TS" "$PROBE_TENANT" "$PROBE_SCENE" "$TMP/q.sql" "$TMP/q.meta" || {
    echo "  [FAIL] 第 $i 条展开失败"; FAIL=$((FAIL+1)); i=$((i+1)); continue
  }

  ID=$(cut -f1 "$TMP/q.meta")
  TITLE=$(cut -f2 "$TMP/q.meta")

  # 先取 psql 的退出码，再读文件。管道会把 $? 变成 tr 的。
  t0=$(date +%s%N)
  if psql_run "$TMP/q.sql" > "$TMP/q.out" 2> "$TMP/q.err"; then
    RC=0
  else
    RC=$?
  fi
  t1=$(date +%s%N)
  MS=$(( (t1 - t0) / 1000000 ))
  ROWS=$(tr -d '\r' < "$TMP/q.out" | grep -c . || true)

  if [ "$RC" -ne 0 ]; then
    echo "  [FAIL] P$ID $TITLE —— SQL 执行失败（rc=$RC）"
    sed -n '1,4p' "$TMP/q.err" | sed 's/^/         /'
    FAIL=$((FAIL+1))
  elif [ "$ROWS" -eq 0 ]; then
    if [ "$DO_SEED" -eq 1 ]; then
      echo "  [FAIL] P$ID $TITLE —— 造数后仍返回 0 行（${MS}ms）"
      FAIL=$((FAIL+1))
    else
      echo "  [PASS] P$ID $TITLE —— 0 行（--no-seed，只验证可执行性，${MS}ms）"
      PASS=$((PASS+1))
    fi
  else
    echo "  [PASS] P$ID $TITLE —— ${ROWS} 行（${MS}ms）"
    PASS=$((PASS+1))
  fi
  i=$((i + 1))
done

echo ""
echo "== 结果：PASS=$PASS FAIL=$FAIL =="

if [ "$DO_SEED" -eq 1 ] && [ "$KEEP" -eq 0 ]; then
  echo "== 清理测试数据 =="
  if "$PSQL" -h "$PG_HOST" -p "$PG_PORT" -U "$PG_USER" -d "$PG_DB" -w -q -f "$CLEANUP" >/dev/null 2>&1; then
    echo "   已清理（tenant_id=$PROBE_TENANT）"
  else
    echo "   [WARN] 清理失败，请手工执行 $CLEANUP"
  fi
elif [ "$KEEP" -eq 1 ]; then
  echo "== --keep：保留测试数据（tenant_id=$PROBE_TENANT）。清理请执行 psql -f $CLEANUP =="
fi

[ "$FAIL" -eq 0 ] && exit 0 || exit 1
