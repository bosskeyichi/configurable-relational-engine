#!/usr/bin/env bash
cd /d/zuoye/xiang_mu || exit 1
# 口令只从环境变量注入（AGENTS.md 第 4 条）；缺失即报错，不留默认值。
export PG_PASSWORD="${PG_PASSWORD:?缺少 PG_PASSWORD，例：PG_PASSWORD=<口令> bash scripts/.run-notify.sh}"
export REDIS_HOST="${REDIS_HOST:-127.0.0.1}"
exec java -jar backend/notification-service/target/notification-service.jar \
  --server.port=8087 \
  --campus.jwt.secret='local-verify-secret-32bytes-minimum-length-ok' \
  --campus.notify.jwt.secret='local-verify-secret-32bytes-minimum-length-ok' \
  --spring.cloud.nacos.config.import-check.enabled=false \
  --spring.cloud.nacos.discovery.enabled=false
