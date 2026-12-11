#!/usr/bin/env bash
# 用途：对真实 PG 执行 portrait_tag.tag_name DROP NOT NULL，并读回 information_schema 取证。
#
# 为什么需要：建表脚本改对 ≠ 现有库真的改了。真实库的表是早建好的，改 .sql 不会让已存在的列变可空。
# H2 上的 SchemaNullabilityTest 只证明「H2 接受这个定义」，不证明「PG 里那一列真的可空了」。
#
# 依赖环境：
#   - PostgreSQL 可达（默认 127.0.0.1:5432），库 campus_user
#   - psql 在 /c/Program Files/PostgreSQL/18/bin（Windows 默认安装路径）
#   - 环境变量 PG_PASSWORD：口令。**脚本不写死任何口令**，缺了直接退出。
#
# 运行方式：
#   PG_PASSWORD=*** bash scripts/db/alter-portrait-tag-nullable.sh
#
# 两个必须注意的点（都踩过）：
#   1. psql 一律带 -w。不带 -w 时口令缺失会挂起等终端输入，非交互环境下表现为「命令卡死」。
#   2. 查询必须限定 schema='public'。campus_user 有 public 与 selfcheck 两个 schema，
#      各有一张 portrait_tag；不限定 schema 时同一列返回两行，判据读到哪个看返回顺序，
#      会误判成失败（而 public 其实已改成功）。selfcheck 是 h2selfcheck 自检档的独立 schema，不需改。
#
# 幂等：可重复执行。已可空的列再 DROP NOT NULL 不报错，脚本第 5 步专门验证这一点。
set -u

: "${PG_PASSWORD:?需要 PG_PASSWORD 环境变量（口令只从环境变量读，不写进任何文件）}"

PSQL=/c/Program\ Files/PostgreSQL/18/bin/psql.exe
DB=campus_user
export PGPASSWORD="$PG_PASSWORD"

echo "########## 1. 三个信号（只看一个会误判）##########"
echo "--- 信号1：Windows 服务包装器 ---"
sc query postgresql-x64-18 2>/dev/null | grep STATE || echo '  查不到服务'
echo "--- 信号2：实例是否 LISTENING ---"
netstat -ano 2>/dev/null | grep ':5432 ' | grep LISTEN | head -2 || echo '  5432 未监听'
echo "--- 信号3：是否 accepting connections ---"
/c/Program\ Files/PostgreSQL/18/bin/pg_isready.exe -h 127.0.0.1 -p 5432 2>&1
echo ""
echo "说明：服务包装器 STOPPED 但实例 LISTENING 是正常状态——实例以 pg_ctl 当前用户身份跑着，"
echo "      Windows 服务管理器不管它。只看信号1 会误判成「数据库没跑」。"
echo ""

# 只查 public schema：这个库里有两个 portrait_tag（public 与 selfcheck），
# selfcheck 是 h2selfcheck 自检档用的独立 schema（application-h2selfcheck.yml:36
# 写明「自检表建在独立 schema（默认 selfcheck）里，与 T1 的业务表（public）互不干扰」）。
# 不限定 schema 时同一列会出现两行，判据读到哪个取决于返回顺序——
# 第一版就是这么误判成 FAIL 的（实际 public 已是 YES，读到的是 selfcheck 的 NO）。
echo "########## 2. ALTER 前：public.portrait_tag 全部列 ##########"
"$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -c \
  "select column_name, is_nullable, data_type from information_schema.columns where table_schema='public' and table_name='portrait_tag' order by column_name" 2>&1

echo ""
echo "########## 3. 执行 DDL ##########"
"$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -v ON_ERROR_STOP=1 -c \
  'ALTER TABLE portrait_tag ALTER COLUMN tag_name DROP NOT NULL' 2>&1
RC=$?
echo "  ALTER 退出码=$RC"
if [ "$RC" != "0" ]; then echo "  [FAIL] ALTER 失败，见上方错误" >&2; exit 1; fi

echo ""
echo "########## 4. 读回证据（这才是交付物）##########"
"$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -c \
  "select table_schema, column_name, is_nullable, data_type from information_schema.columns where table_name='portrait_tag' and column_name='tag_name' order by table_schema" 2>&1

echo "--- public.portrait_tag 全部列 ---"
"$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -c \
  "select column_name, is_nullable, data_type from information_schema.columns where table_schema='public' and table_name='portrait_tag' order by column_name" 2>&1

NULLABLE=$("$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -tAc \
  "select is_nullable from information_schema.columns where table_schema='public' and table_name='portrait_tag' and column_name='tag_name'" 2>/dev/null | tr -d ' \r')
echo "  tag_name 的 is_nullable = $NULLABLE"
if [ "$NULLABLE" = "YES" ]; then
  echo "  [PASS] 真实库里 tag_name 已可空"
else
  echo "  [FAIL] 期望 YES，实际 $NULLABLE" >&2; exit 1
fi

echo ""
echo "########## 5. 幂等性：再执行一次 ALTER ##########"
"$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -v ON_ERROR_STOP=1 -c \
  'ALTER TABLE portrait_tag ALTER COLUMN tag_name DROP NOT NULL' 2>&1
RC2=$?
echo "  第二次 ALTER 退出码=$RC2"
if [ "$RC2" = "0" ]; then
  echo "  [PASS] 可重复执行（已可空的列再 DROP NOT NULL 不报错）"
else
  echo "  [FAIL] 不可重复执行" >&2; exit 1
fi

echo ""
echo "########## 6. 幂等后复核 ##########"
NULLABLE2=$("$PSQL" -w -h 127.0.0.1 -U postgres -d "$DB" -tAc \
  "select is_nullable from information_schema.columns where table_schema='public' and table_name='portrait_tag' and column_name='tag_name'" 2>/dev/null | tr -d ' \r')
echo "  tag_name 的 is_nullable = $NULLABLE2"
[ "$NULLABLE2" = "YES" ] && echo "  [PASS] 复跑后仍为 YES" || { echo "  [FAIL] 复跑后不是 YES" >&2; exit 1; }

echo ""
echo "########## 完成 ##########"