#!/usr/bin/env bash
# 本地无 Neo4j/MySQL/Kafka 时的演示启动（内存图 + H2）
cd "$(dirname "$0")/.." || exit 1
java -jar target/graph-service.jar \
  --graph.store=memory \
  --spring.datasource.url='jdbc:h2:mem:demo;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1' \
  --spring.datasource.driver-class-name=org.h2.Driver \
  --spring.datasource.username=sa \
  --spring.datasource.password= \
  --spring.sql.init.mode=always \
  --server.port=8084
