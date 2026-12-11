#!/usr/bin/env bash
# ============================================================
# 冒烟 C：全服务探活（对应测试方案 §11 执行状态 + t9 集成前置检查）
# 用法： bash scripts/api-smoke/smoke-health.sh
# 说明： 只做可达性探测，不产生业务断言；用于判断「环境是否具备跑用例的条件」
# ============================================================
cd "$(dirname "$0")/../.." || exit 1
source scripts/api-smoke/env.sh
source scripts/api-smoke/lib.sh

echo "== 10 个微服务 + 中间件探活 =="
probe() { # name url [expectGrep]
  local name="$1" url="$2" expect="${3:-}"
  local out body
  out=$(curl -s -m 4 -o /dev/null -w '%{http_code}' "$url" 2>/dev/null)
  if [ "$out" = "000" ]; then
    echo "  [DOWN ] $name  $url  (连接失败)"
    return 1
  fi
  # 非 200 一律视为异常：503 = actuator 已起但依赖 DOWN（如 MySQL/Redis/Nacos 未连上）
  if [ "$out" != "200" ]; then
    echo "  [WARN ] $name  $url  (http=$out，服务起了但依赖未就绪，业务用例会失败)"
    return 2
  fi
  if [ -n "$expect" ]; then
    body=$(curl -s -m 4 "$url")
    printf '%s' "$body" | grep -q "$expect" || { echo "  [WARN ] $name  $url  (200 但未匹配 '$expect')"; return 2; }
  fi
  echo "  [UP   ] $name  $url  (http=200)"
  return 0
}

UPN=0; WARNN=0; DOWNN=0
check() {
  probe "$@"
  case $? in
    0) UPN=$((UPN+1)) ;;
    2) WARNN=$((WARNN+1)) ;;
    *) DOWNN=$((DOWNN+1)) ;;
  esac
}

check "api-gateway        :8080" "${BASE_URL}/actuator/health" "UP"
check "auth-service       :8081" "${BASE_URL_DIRECT_AUTH}/actuator/health" "UP"
check "user-service       :8082" "${BASE_URL_DIRECT_USER}/actuator/health" "UP"
check "data-service       :8083" "http://127.0.0.1:8083/actuator/health" "UP"
check "graph-service      :8084" "http://127.0.0.1:8084/actuator/health" "UP"
check "realtime-service   :8085" "http://127.0.0.1:8085/actuator/health" "UP"
check "ai-service         :8086" "http://127.0.0.1:8086/actuator/health" "UP"
check "notification-svc   :8087" "http://127.0.0.1:8087/actuator/health" "UP"
check "file-service       :8088" "http://127.0.0.1:8088/actuator/health" "UP"
check "analytics-service  :8089" "http://127.0.0.1:8089/actuator/health" "UP"

echo "== 中间件 =="
check "Ollama             :11434" "${OLLAMA_URL}/api/tags" "qwen2.5"
check "Nacos              :8848"  "http://127.0.0.1:8848/nacos/actuator/health" ""

echo
echo "  服务 UP=$UPN  降级(503)=$WARNN  不可达=$DOWNN"
echo
if [ "$DOWNN" -gt 0 ] || [ "$WARNN" -gt 0 ]; then
  echo "  结论：环境未完全就绪，业务用例记 BLOCKED（不是失败）。"
  echo "        t9 集成联调完成后重跑本脚本，全部 UP 再执行 smoke-auth.sh / smoke-ai.sh。"
  [ "$WARNN" -gt 0 ] && echo "        注意：503 说明服务已启动但 MySQL/Redis/Nacos 等依赖未连上。"
else
  echo "  结论：环境就绪，可执行 smoke-auth.sh 与 smoke-ai.sh。"
fi
