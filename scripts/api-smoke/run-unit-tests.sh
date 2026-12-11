#!/usr/bin/env bash
# ============================================================
# 单元测试执行器（对应测试方案 §7：真实跑出 surefire 报告）
# 用法： bash scripts/api-smoke/run-unit-tests.sh [组] [--clean]
#   组   ： all(默认) | backend | realtime | graph
#   --clean：先删 target 再构建。**默认不 clean**——api-gateway 的 jar 常被运行中的
#            网关进程占用，clean 会失败并误报为测试失败（实测踩过）。
# 退出码： 0=全部构建成功  1=有模块构建/单测失败  2=无 surefire 产出(环境问题)
# ============================================================
cd "$(dirname "$0")/../.." || exit 1
source scripts/api-smoke/env.sh

GROUP="all"; DO_CLEAN=0
for a in "$@"; do
  case "$a" in
    --clean) DO_CLEAN=1 ;;
    backend|realtime|graph|all) GROUP="$a" ;;
  esac
done
CLEAN_ARG=""; [ "$DO_CLEAN" -eq 1 ] && CLEAN_ARG="clean"

REPORT_DIR="${RESULT_DIR}/surefire"
LOG_DIR="${RESULT_DIR}/logs"
mkdir -p "$REPORT_DIR" "$LOG_DIR"

echo "== 单元测试执行 =="
echo "  JAVA_HOME = $JAVA_HOME"
java -version 2>&1 | head -1 | sed 's/^/  java: /'
"$MVN" -version 2>&1 | head -1 | sed 's/^/  mvn : /'
echo "  组=$GROUP  clean=$DO_CLEAN"
echo

BUILD_RC=0
run() { # label workdir mvnArgs...
  local label="$1"; shift
  local dir="$1"; shift
  local log="${LOG_DIR}/$(echo "$label" | tr '/()' '___').log"
  echo "---- [$label] $dir : mvn $* ----"
  ( cd "$dir" && "$MVN" "$@" ) > "$log" 2>&1
  local rc=$?
  # 【实测坑】mvn.cmd 在中文 Windows 下输出 GBK 日志，iconv 整文件转码在混合字节上会失败。
  # 解决：判定与提取只依赖 ASCII 关键字（"BUILD SUCCESS" / "Tests run:"），GBK 下同样可匹配；
  #       仅在**展示** [ERROR] 行时做 best-effort 转码，避免中文字段乱码影响阅读。
  if grep -aq "BUILD SUCCESS" "$log"; then
    echo "    BUILD SUCCESS"
  else
    echo "    BUILD FAILURE  (日志: $log)"
    iconv -f GBK -t UTF-8//TRANSLIT "$log" 2>/dev/null | grep -E "^\[ERROR\]" | head -6 | sed 's/^/      /' \
      || grep -aE "^\[ERROR\]" "$log" | head -6 | sed 's/^/      /'
    BUILD_RC=1
  fi
  # 打印测试摘要行（surefire 的 Tests run: ...）
  grep -aE "Tests run:.*-- in |^\[INFO\] Tests run: [0-9]+, Failures" "$log" | tail -12 | sed 's/^\[INFO\] //;s/^/    /'
  echo "    [exit=$rc]"
  echo
  return 0
}

case "$GROUP" in
  all|backend)
    run "backend(网关/认证/用户/公共)" backend -f pom-backend.xml $CLEAN_ARG test
    ;;
esac
case "$GROUP" in
  all|realtime)
    run "realtime-ai(实时/AI)" backend -f pom.xml -pl realtime-core,realtime-service,ai-service -am $CLEAN_ARG test
    ;;
esac
case "$GROUP" in
  all|graph)
    run "graph-service" backend/graph-service $CLEAN_ARG test
    ;;
esac

echo "== 采集 surefire 报告 =="
found=0
while IFS= read -r xml; do
  found=$((found+1)); cp "$xml" "$REPORT_DIR/" 2>/dev/null
done < <(find backend -path '*/target/surefire-reports/*.xml' 2>/dev/null)
echo "  已收集 $found 份 surefire XML 到 $REPORT_DIR"

echo
echo "== 汇总（按模块，取最近一次 surefire 报告）=="
printf "  %-20s %-8s %-10s %-8s %-8s\n" "模块" "tests" "failures" "errors" "skipped"
TOTAL_T=0; TOTAL_F=0; TOTAL_E=0; TOTAL_S=0
for m in campus-common campus-common-web api-gateway auth-service user-service graph-service realtime-core realtime-service ai-service; do
  d="backend/$m/target/surefire-reports"
  if [ -d "$d" ] && ls "$d"/*.xml >/dev/null 2>&1; then
    # 从 surefire XML 的根节点属性聚合（属性名是纯 ASCII，用 grep -a 防二进制判定）
    sum_attr() { cat "$d"/*.xml 2>/dev/null | grep -oa "$1=\"[0-9]*\"" | grep -o '[0-9]*' | awk '{s+=$1} END{printf "%d", s+0}'; }
    t=$(sum_attr tests); f=$(sum_attr failures); e=$(sum_attr errors); s=$(sum_attr skipped)
    printf "  %-20s %-8s %-10s %-8s %-8s\n" "$m" "${t:-0}" "${f:-0}" "${e:-0}" "${s:-0}"
    TOTAL_T=$((TOTAL_T+${t:-0})); TOTAL_F=$((TOTAL_F+${f:-0})); TOTAL_E=$((TOTAL_E+${e:-0})); TOTAL_S=$((TOTAL_S+${s:-0}))
  else
    printf "  %-20s %s\n" "$m" "(无 surefire 报告 —— 该模块未构建或未含单测)"
  fi
done
echo "  --------------------------------------------------------"
printf "  %-20s %-8s %-10s %-8s %-8s\n" "合计" "$TOTAL_T" "$TOTAL_F" "$TOTAL_E" "$TOTAL_S"

echo
if [ "$found" -eq 0 ]; then
  echo "结论：未产出任何 surefire 报告，构建未真正执行（环境问题，记 BLOCKED）"
  exit 2
elif [ "$BUILD_RC" -ne 0 ] || [ "$TOTAL_F" -gt 0 ] || [ "$TOTAL_E" -gt 0 ]; then
  echo "结论：存在构建失败或单测失败（失败用例需按 A/B/C/D 四分类分流后再决定是否入 Bug 单）"
  exit 1
else
  echo "结论：全部模块构建成功，单测 tests=$TOTAL_T failures=0 errors=0"
  exit 0
fi
