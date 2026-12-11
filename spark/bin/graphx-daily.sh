#!/usr/bin/env bash
# GraphX 每日作业（full 档）—— 架构 §5.2：03:00 导出、03:30 计算
# 用法：deploy/scripts/graphx-daily.sh [biz-date]
set -euo pipefail

BIZ_DATE="${1:-$(date +%F)}"
SPARK_HOME="${SPARK_HOME:-/opt/spark}"
JAR="${GRAPHX_JAR:-/opt/campus/graphx-jobs.jar}"
MYSQL_JDBC="${MYSQL_JDBC:-/opt/spark-extra/mysql-connector-j-8.3.0.jar}"
MYSQL_URL="${GRAPH_DB_URL_ROOT:-jdbc:mysql://mysql:3306}"
MYSQL_USER="${GRAPH_DB_USER:-root}"
MYSQL_PASSWORD="${GRAPH_DB_PASSWORD:?GRAPH_DB_PASSWORD must be set}"

echo "[graphx] 开始 $BIZ_DATE 图算法作业"
"$SPARK_HOME/bin/spark-submit" \
  --master '${GRAPHX_MASTER:-local[4]}' \
  --driver-memory '${GRAPHX_DRIVER_MEM:-2g}' \
  --class com.campus.graphx.GraphXJob \
  --jars "$MYSQL_JDBC" \
  "$JAR" \
  --mode all \
  --biz-date "$BIZ_DATE" \
  --mysql-url "$MYSQL_URL" \
  --mysql-user "$MYSQL_USER" \
  --mysql-password "$MYSQL_PASSWORD"

echo "[graphx] 完成，结果已写入 campus_graph.algo_result"
echo "[graphx] 验证：curl http://localhost:8084/api/graph/rank/courses?top=5"
