#!/usr/bin/env bash
# 存量 auth 库补 scene_id 列（第十九轮每场景一账号的迁移）。
# 只做 schema 变更，不写任何口令；PG_PASSWORD 由调用方从环境变量注入。
# 幂等：ADD COLUMN IF NOT EXISTS 重复执行不报错。
set -eu
PSQL=${PSQL:-/c/Program\ Files/PostgreSQL/18/bin/psql.exe}
PGHOST=${PGHOST:-127.0.0.1}
PGPORT=${PGPORT:-5432}
PGUSER=${PGUSER:-postgres}
PGDB=${PGDB:-campus_auth}
: "${PG_PASSWORD:?缺少 PG_PASSWORD（只从环境变量注入）}"
for schema in public selfcheck; do
  PGPASSWORD="$PG_PASSWORD" "$PSQL" -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDB" \
    -v ON_ERROR_STOP=1 -c "ALTER TABLE ${schema}.sys_user ADD COLUMN IF NOT EXISTS scene_id VARCHAR(32);" \
    -c "UPDATE ${schema}.sys_user SET scene_id = 'campus' WHERE scene_id IS NULL AND account IN ('20210001','10001','20001');" \
    -c "UPDATE ${schema}.sys_user SET scene_id = 'enterprise' WHERE scene_id IS NULL AND account = '1001';" \
    -c "UPDATE ${schema}.sys_user SET scene_id = 'hospital' WHERE scene_id IS NULL AND account = '7001';"
done
echo "ALTER-OK scene_id 补列与存量回填完成"
