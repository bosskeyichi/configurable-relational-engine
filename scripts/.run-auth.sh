#!/usr/bin/env bash
cd /d/zuoye/xiang_mu || exit 1
# 口令与密钥只从环境变量注入（AGENTS.md 第 4 条）：本文件进版本库，
# 在这里写取值等于把口令提交上去。缺失时用 :? 在启动前报错，
# 而不是带着空值起服务、再用一个看不懂的登录失败去排查。
export PG_PASSWORD="${PG_PASSWORD:?缺少 PG_PASSWORD，例：PG_PASSWORD=<口令> bash scripts/.run-auth.sh}"
export JWT_SECRET="${JWT_SECRET:?缺少 JWT_SECRET（≥32 字节）}"
exec java -jar backend/auth-service/target/auth-service-1.0.0.jar \
  --spring.profiles.active=h2selfcheck \
  --server.port=8181 \
  --spring.cloud.nacos.config.import-check.enabled=false \
  --spring.cloud.nacos.discovery.enabled=false
