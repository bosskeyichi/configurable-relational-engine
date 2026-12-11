#!/usr/bin/env bash
cd /d/zuoye/xiang_mu || exit 1
# 口令与密钥只从环境变量注入（AGENTS.md 第 4 条）；缺失即报错，不留默认值。
export PG_PASSWORD="${PG_PASSWORD:?缺少 PG_PASSWORD，例：PG_PASSWORD=<口令> bash scripts/.run-analytics.sh}"
export JWT_SECRET="${JWT_SECRET:?缺少 JWT_SECRET（≥32 字节）}"
export USER_SERVICE_URL='http://127.0.0.1:8182'
exec java -jar backend/analytics-service/target/analytics-service.jar \
  --spring.profiles.active=local \
  --server.port=8089 \
  --spring.cloud.nacos.config.import-check.enabled=false \
  --spring.cloud.nacos.discovery.enabled=false
