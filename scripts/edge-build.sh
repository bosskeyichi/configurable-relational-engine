#!/usr/bin/env bash
# ============================================================
# 边缘档构建：把四个服务打成可运行的 boot jar。
#
# 【为什么不能一条 mvn 命令搞定】
# graph-service 的 parent 是 spring-boot-starter-parent，不在 backend/pom-backend.xml
# 的聚合器里（聚合器只含 campus-common / campus-common-web / api-gateway / auth-service /
# user-service / data-service）。用 "-f pom-backend.xml -pl api-gateway -am" 构建时，
# reactor 里没有 graph-service，而 Maven 在 reactor 目录下会清理不相关模块的 target——
# 实测过两次：构建 gateway 后 graph-service.jar 消失，启动时报
# "Unable to access jarfile backend/graph-service/target/graph-service.jar"，
# 但错误出现在启动阶段，看起来像"配置没生效"，实际是产物没了。
#
# 所以这里分两步：先按聚合器建公共模块与三个服务，再单独建 graph-service。
# 顺序不能反：graph 不依赖聚合器产物，先建它也不会被影响，但后建更保险。
#
# 用法：bash scripts/edge-build.sh
# 退出码：0 四个 jar 都在；1 有构建失败
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

export JAVA_HOME="${JAVA_HOME:-$JAVA_HOME}"
MVN="${MVN:-~/.m2/wrapper/dists/apache-maven-3.8.7-bin/1ktonn2lleg549uah6ngl1r74r/apache-maven-3.8.7/bin/mvn.cmd}"

[ -x "$MVN" ] || { echo "[FATAL] 找不到 mvn: $MVN" >&2; exit 1; }

# 【先停进程】maven 的 clean 要删 target/*.jar，jar 被运行中的服务占用时
# 删除失败，构建以 BUILD FAILURE 结束，但产物还停在上一次的旧 jar 上。
# 实测踩过：以为"构建成功但 jar 是 464K"，实际是 clean 失败、package 根本没跑。
# 管道后面接 grep/head 会吃掉 mvn 的退出码（$? 变成 head 的），
# 所以这里先落文件再取码。
echo "== 停掉占用 jar 的进程 =="
if command -v wmic >/dev/null 2>&1; then
  wmic process where "name='java.exe'" delete >/dev/null 2>&1 || true
fi
sleep 2
echo "  已停"

echo ""
echo "== 构建聚合器模块（含 api-gateway / auth / user）=="
"$MVN" -B -q -f backend/pom-backend.xml -DskipTests install > /tmp/edge-build-agg.log 2>&1
RC1=$?
grep -E '^\[ERROR\]|BUILD' /tmp/edge-build-agg.log | head -8

echo ""
echo "== 构建 graph-service（不在聚合器里，必须单独建）=="
# 必须 clean：不 clean 时 maven 认为 class 没变会跳过 spring-boot:repackage，
# 产出一个 464KB 的普通 jar（没有主清单），启动时报
# "没有主清单属性"。实测踩过两次，两次都以为是配置问题。
"$MVN" -B -q -f backend/graph-service/pom.xml -DskipTests clean package > /tmp/edge-build-graph.log 2>&1
RC2=$?
grep -E '^\[ERROR\]|BUILD' /tmp/edge-build-graph.log | head -8

echo ""
echo "== 校验产物 =="
MISSING=0
for j in \
  backend/auth-service/target/auth-service-1.0.0.jar \
  backend/user-service/target/user-service-1.0.0.jar \
  backend/api-gateway/target/api-gateway-1.0.0.jar \
  backend/graph-service/target/graph-service.jar; do
  if [ -f "$j" ]; then
    size=$(stat -c%s "$j" 2>/dev/null || echo 0)
    # boot jar 至少 20MB（含全部依赖）；小于 5MB 说明只打了业务 class，
    # 没跑 spring-boot:repackage，启动会报"没有主清单属性"。
    # 只判"文件存在"会让这种残废 jar 通过校验，问题留到启动时才暴露。
    if [ "$size" -lt 5000000 ]; then
      printf '  [BAD]  %-52s %s（不是 boot jar，缺 repackage）\n' "$j" "$(du -h "$j" | cut -f1)"
      MISSING=$((MISSING+1))
    else
      printf '  [OK]   %-52s %s\n' "$j" "$(du -h "$j" | cut -f1)"
    fi
  else
    printf '  [MISS] %s\n' "$j"
    MISSING=$((MISSING+1))
  fi
done

echo ""
if [ "$MISSING" -gt 0 ]; then
  echo "[FAIL] 缺 $MISSING 个 jar" >&2
  exit 1
fi
echo "四个 jar 齐全"
[ "$RC1" -eq 0 ] && [ "$RC2" -eq 0 ] && exit 0 || exit 1
