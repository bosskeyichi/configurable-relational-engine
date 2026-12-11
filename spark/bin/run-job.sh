#!/usr/bin/env bash
# =====================================================================
# Spark 作业运行封装（T4b）
# 解决 Windows + JDK17+ 的 getSubject 兼容问题：--driver-java-options -Djava.security.manager=allow
# 用法：bash spark/bin/run-job.sh portrait_batch.py --sink local
# =====================================================================
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
JOB="${1:?用法: run-job.sh <job.py> [args...]}"; shift || true

PY="${PYTHON_BIN:-python}"
export PYSPARK_PYTHON="${PYSPARK_PYTHON:-$PY}"
export PYSPARK_DRIVER_PYTHON="${PYSPARK_DRIVER_PYTHON:-$PY}"
export PYTHONIOENCODING=utf-8
export PYSPARK_SUBMIT_ARGS="--driver-java-options \"-Djava.security.manager=allow\" pyspark-shell"
export SPARK_LOCAL_IP=127.0.0.1

JARS=""
for j in "$ROOT/deploy/lake/jars/"*.jar; do
  [ -e "$j" ] && JARS="$JARS,$j"
done
if [ -n "$JARS" ]; then
  export PYSPARK_SUBMIT_ARGS="--driver-java-options \"-Djava.security.manager=allow\" --jars \"${JARS#,}\" pyspark-shell"
fi

cd "$ROOT/spark/jobs"
exec "$PY" "$JOB" "$@"
