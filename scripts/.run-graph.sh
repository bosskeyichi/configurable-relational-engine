#!/usr/bin/env bash
cd /d/zuoye/xiang_mu || exit 1
# 口令、内部令牌、地图服务密钥都只从环境变量注入（AGENTS.md 第 4 条）。
# 本文件进版本库：这里曾写死数据库口令、Neo4j 口令和高德 key，
# 等于把第三方凭据连同服务端口令一起提交。
# AMAP_KEY 泄漏尤其严重——它在高德侧是计费凭据，换仓库不等于换 key，需要在服务商处作废重签。
export PG_PASSWORD="${PG_PASSWORD:?缺少 PG_PASSWORD，例：PG_PASSWORD=<口令> bash scripts/.run-graph.sh}"
export JWT_SECRET="${JWT_SECRET:?缺少 JWT_SECRET（≥32 字节）}"
export GRAPH_INTERNAL_TOKEN="${GRAPH_INTERNAL_TOKEN:?缺少 GRAPH_INTERNAL_TOKEN（≥32 字节，仅本机运维用）}"
export NEO4J_URI="${NEO4J_URI:-bolt://127.0.0.1:17687}"
export NEO4J_USER="${NEO4J_USER:-neo4j}"
export NEO4J_PASSWORD="${NEO4J_PASSWORD:?缺少 NEO4J_PASSWORD}"
# 位置源默认 mock：没配 key 也能起服务跑通链路，换成 amap 时必须显式给 key
export AMAP_KEY="${AMAP_KEY:-}"
export AMAP_SERVICE_ID="${AMAP_SERVICE_ID:-}"
exec java -jar backend/graph-service/target/graph-service.jar \
  --spring.profiles.active=lite \
  --server.port=8084 \
  --graph.store=neo4j \
  --spring.cloud.nacos.config.import-check.enabled=false \
  --spring.cloud.nacos.discovery.enabled=false
