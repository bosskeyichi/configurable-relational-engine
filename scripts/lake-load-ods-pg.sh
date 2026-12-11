#!/usr/bin/env bash
# ============================================================
# 把 data/out 下的 ODS CSV 灌进 PG 的 campus_data 库。
#
# 为什么要这一步：湖仓链路改造前，Spark 从 MySQL 的 campus_data 读源数据；
# 改成 PG 之后，源数据得先在 PG 里。这份脚本负责把已有的 CSV 落进去，
# 让"改造后的链路"有真实数据可跑，而不是空表上跑出零行再声称通过。
#
# CSV 是 data/generator 产出的，无表头，列序与 PG 表定义一致（已逐表核对）。
# 用 COPY 而不是逐条 INSERT：111 万行的 ods_score 用 INSERT 要跑十几分钟。
#
# 用法：
#   PG_PASSWORD=... bash scripts/lake-load-ods-pg.sh            # 全量导入
#   PG_PASSWORD=... bash scripts/lake-load-ods-pg.sh --truncate # 先清空再导（幂等重跑）
#
# 退出码：0 全部导入成功；1 有表失败；2 环境不满足
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

: "${PG_PASSWORD:?需要 PG_PASSWORD（口令只从环境变量读）}"
PSQL="${PSQL:-/c/Program Files/PostgreSQL/18/bin/psql.exe}"
PGHOST="${PG_HOST:-127.0.0.1}"
PGPORT="${PG_PORT:-5432}"
PGUSER="${PG_USER:-postgres}"
PGDB="${PG_DB:-campus_data}"
TRUNCATE=0
[ "${1:-}" = "--truncate" ] && TRUNCATE=1

[ -x "$PSQL" ] || { echo "[FATAL] 找不到 psql: $PSQL" >&2; exit 2; }
export PGPASSWORD="$PG_PASSWORD"

# 表名与 CSV 文件名一一对应（CSV 无表头，列序与建表语句一致）
# dept / major 是维度表，不属 ods_ 前缀，早前遗漏导致两表长期为 0 行；
# 后果是 v_dept_stats / v_score_stats 等需要院系名的视图 JOIN 后返回空集，
# 而 ods_student.dept_id（1-12）与 ods_course.dept_id（1/4/7/10）本身是有值的。
TABLES="dept major ods_student ods_score ods_consume ods_borrow ods_lib_gate ods_course ods_course_selection ods_club ods_club_member ods_honor"

echo "== 导入 ODS CSV → PG $PGDB =="
FAIL=0
for t in $TABLES; do
  f="data/out/$t.csv"
  if [ ! -f "$f" ]; then
    printf '  [SKIP] %-24s 无 CSV\n' "$t"
    continue
  fi
  if [ "$TRUNCATE" -eq 1 ]; then
    "$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDB" -q \
      -c "TRUNCATE $t" >/dev/null 2>&1
  fi
  # Windows 版 psql 是原生 exe，不认 MSYS 的 /d/... 路径：
  # 直接传 $PWD/$f 会报 "No such file or directory"，但文件明明在。
  # 必须先 cygpath -w 转成 D:\\... 才能被 psql 打开。实测踩过。
  abs=$(cygpath -w "$PWD/$f" 2>/dev/null || echo "$PWD/$f")
  # 单事务 COPY：中途失败整表回滚，不留半张表的数据
  if "$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDB" -q \
       -v ON_ERROR_STOP=1 -c "\\copy $t FROM '$abs' WITH (FORMAT csv, DELIMITER ',')" >/tmp/load-$t.log 2>&1; then
    n=$("$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDB" -tAc "select count(*) from $t" 2>/dev/null | tr -d ' \r')
    printf '  [OK]   %-24s %s 行\n' "$t" "$n"
  else
    printf '  [FAIL] %-24s %s\n' "$t" "$(head -1 /tmp/load-$t.log)"
    FAIL=$((FAIL+1))
  fi
done

echo ""
if [ "$FAIL" -gt 0 ]; then
  echo "[FAIL] $FAIL 张表导入失败" >&2
  exit 1
fi
echo "全部导入成功"
