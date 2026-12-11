#!/usr/bin/env bash
# ============================================================
# CI 门禁自检（验证「失败即阻断」这条逻辑本身成立）
#
# 为什么需要自检
#   门禁脚本最危险的失效方式是「永远放行」：脚本本身写错、阶段命令根本没被执行、
#   或者退出码被吞掉，结果全绿但什么都没验证。这种情况比没有门禁更糟——
#   它给出的是虚假的放行证据。所以门禁必须能证明自己在失败时确实阻断。
#
# 做法
#   用 GATE_CMD_* 环境变量把阶段命令替换成受控的假实现（exit 0 / exit 1 / exit 2），
#   再断言 gate.sh 的整体退出码与汇总判定符合预期。全程不碰真实服务，
#   毫秒级完成，可在任何环境反复跑。
#
# 覆盖的判据
#   S-1 全通过            → exit 0，verdict=PASS
#   S-2 单阶段失败        → exit 1，verdict=FAIL（失败即阻断）
#   S-3 环境未就绪        → exit 2，verdict=BLOCKED（不放行，但与产品缺陷区分）
#   S-4 --fail-fast       → 首个失败后不再启动后续阶段
#   S-5 阶段选择          → --only/--skip 生效，未选中记 SKIP
#   S-6 JSON 汇总         → 可被 CI 解析，字段与退出码一致
#
# 退出码：0 自检通过；1 自检发现门禁逻辑缺陷
# ============================================================
set -u
cd "$(dirname "$0")/../.." || exit 1

GATE="bash scripts/ci/gate.sh"
TMP="${TMPDIR:-/tmp}/gate-selfcheck.$$"
mkdir -p "$TMP"
trap 'rm -rf "$TMP"' EXIT

PASS=0; FAIL=0
ck() { # name expected actual
  if [ "$2" = "$3" ]; then
    echo "  [PASS] $1"
    PASS=$((PASS+1))
  else
    echo "  [FAIL] $1  期望=$2 实际=$3"
    FAIL=$((FAIL+1))
  fi
}

# 受控阶段命令：用 sh -c 固定退出码，避免依赖任何真实依赖
cmd_ok()   { echo "stub: pass"; exit 0; }
cmd_bad()  { echo "stub: 断言失败"; exit 1; }
cmd_env()  { echo "stub: 环境未就绪"; exit 2; }

# 三个阶段全部替换成指定行为。
# GATE_UI_SKIP_PREPROBE 让 ui 阶段跳过「前端/网关可达性」前置探测——
# 自检要验证的是「阶段结果如何被汇总与阻断」，不是本机此刻有没有起服务。
stub_all() { # rc
  # 桩命令不依赖真实工具链与浏览器，能力探测对本自检无意义；
  # 不绕过的话，本机 Playwright 版本不匹配会把 ui 判成 BLOCK，
  # 自检就在验证「环境」而不是验证「门禁逻辑」了。
  export GATE_SKIP_CAPS=1
  export GATE_UI_SKIP_PREPROBE=1
  export GATE_AUDIT_SKIP_PREPROBE=1
  export GATE_UI_BASE="http://127.0.0.1:5173"
  export BASE_URL="http://127.0.0.1:8080"
  # wiring 与 tracking 也必须打桩：它们读的是仓库当前状态，
  # 别人在途的改动（新增了还没接线的端点）会让自检变红——
  # 那验证的是"此刻仓库什么样"，不是"门禁逻辑对不对"。
  export GATE_CMD_WIRING="exit $1"
  export GATE_CMD_UNIT="exit $1"
  export GATE_CMD_TRACKING="exit $1"
  export GATE_CMD_AUDIT="exit $1"
  export GATE_CMD_UI="exit $1"
}

echo "== CI 门禁自检 =="
echo ""

echo "[S-1] 全通过应放行（exit 0）"
stub_all 0
$GATE --only=unit,audit,ui --json >"$TMP/s1.json" 2>&1
ck "exit=0" "0" "$?"
ck "verdict=PASS" "PASS" "$(grep -o '"verdict":"[A-Z]*"' "$TMP/s1.json" | head -1 | cut -d'"' -f4)"
ck "fail=0" "0" "$(grep -o '"fail":[0-9]*' "$TMP/s1.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-2] 单阶段失败必须阻断（exit 1）"
stub_all 0
export GATE_CMD_AUDIT="exit 1"
$GATE --only=unit,audit,ui --json >"$TMP/s2.json" 2>&1
RC=$?
ck "exit=1" "1" "$RC"
ck "verdict=FAIL" "FAIL" "$(grep -o '"verdict":"[A-Z]*"' "$TMP/s2.json" | head -1 | cut -d'"' -f4)"
ck "fail=1" "1" "$(grep -o '"fail":[0-9]*' "$TMP/s2.json" | head -1 | cut -d: -f2)"
ck "audit 记为 FAIL" "1" "$(grep -o '{"stage":"audit","verdict":"FAIL"' "$TMP/s2.json" | wc -l | tr -d ' ')"

echo ""
echo "[S-3] 环境未就绪应阻断但不记为产品失败（exit 2）"
stub_all 0
export GATE_CMD_UI="exit 2"
$GATE --only=unit,audit,ui --json >"$TMP/s3.json" 2>&1
RC=$?
ck "exit=2" "2" "$RC"
ck "verdict=BLOCKED" "BLOCKED" "$(grep -o '"verdict":"[A-Z]*"' "$TMP/s3.json" | head -1 | cut -d'"' -f4)"
ck "fail=0（不算产品缺陷）" "0" "$(grep -o '"fail":[0-9]*' "$TMP/s3.json" | head -1 | cut -d: -f2)"
ck "blocked=1" "1" "$(grep -o '"blocked":[0-9]*' "$TMP/s3.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-4] --fail-fast 后不再启动后续阶段"
stub_all 0
export GATE_CMD_UNIT="exit 1"
# 让后续阶段留下可检测的副作用：真的被执行就会写出标记文件
rm -f "$TMP/audit-ran"
export GATE_CMD_AUDIT="touch $TMP/audit-ran; exit 0"
$GATE --only=unit,audit --fail-fast --json >"$TMP/s4.json" 2>&1
RC=$?
ck "exit=1" "1" "$RC"
if [ -f "$TMP/audit-ran" ]; then
  ck "audit 未被执行" "未执行" "已执行"
else
  ck "audit 未被执行" "未执行" "未执行"
fi
ck "audit 记 SKIP" "1" "$(grep -o '{"stage":"audit","verdict":"SKIP"' "$TMP/s4.json" | wc -l | tr -d ' ')"

echo ""
echo "[S-5] --skip 生效且不影响其它阶段"
stub_all 0
$GATE --skip=ui --json >"$TMP/s5.json" 2>&1
ck "exit=0" "0" "$?"
ck "ui 记 SKIP" "1" "$(grep -o '{"stage":"ui","verdict":"SKIP"' "$TMP/s5.json" | wc -l | tr -d ' ')"
ck "unit 仍执行" "1" "$(grep -o '{"stage":"unit","verdict":"PASS"' "$TMP/s5.json" | wc -l | tr -d ' ')"

echo ""
echo "[S-6] 非法参数必须报错而不是静默放行"
$GATE --only=nosuch >"$TMP/s6.log" 2>&1
ck "exit=2" "2" "$?"

echo ""
echo "[S-7] ui 前置探测：服务未就绪必须记 BLOCK 而非 FAIL"
# 放在子 shell 里跑：本用例要 unset 绕过开关、并改写 BASE_URL，
# 直接在当前 shell 改会污染后续用例（实测踩过，S-1 因此误判）。
(
  stub_all 0
  unset GATE_UI_SKIP_PREPROBE
  export GATE_CMD_UI="exit 0"
  # 指向一个必然没有服务的地址，验证前置探测真的在拦
  export GATE_UI_BASE="http://127.0.0.1:1"
  export BASE_URL="http://127.0.0.1:1"
  $GATE --only=ui --json >"$TMP/s7.json" 2>&1
)
RC=$?
ck "exit=2" "2" "$RC"
ck "ui 记 BLOCK" "1" "$(grep -o '{"stage":"ui","verdict":"BLOCK"' "$TMP/s7.json" | wc -l | tr -d ' ')"
ck "fail=0（环境问题不算产品缺陷）" "0" "$(grep -o '"fail":[0-9]*' "$TMP/s7.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-8] audit 前置探测：auth 未就绪必须记 BLOCK 而非 FAIL"
# 同样是子 shell 隔离：本用例要改 BASE_URL_DIRECT_AUTH 指向无服务端口
(
  stub_all 0
  unset GATE_AUDIT_SKIP_PREPROBE
  export GATE_CMD_AUDIT="exit 0"
  export BASE_URL_DIRECT_AUTH="http://127.0.0.1:1"
  $GATE --only=audit --json >"$TMP/s8.json" 2>&1
)
RC=$?
ck "exit=2" "2" "$RC"
ck "audit 记 BLOCK" "1" "$(grep -o '{"stage":"audit","verdict":"BLOCK"' "$TMP/s8.json" | wc -l | tr -d ' ')"
ck "fail=0（环境问题不算产品缺陷）" "0" "$(grep -o '"fail":[0-9]*' "$TMP/s8.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-9] tracking 阶段：未纳管源码必须阻断"
# 这一条守的是"源码不进版本管理"这类问题能被门禁拦住。
# 用桩命令模拟 check-source-tracking.mjs 判定失败，验证它确实把整体判成 FAIL，
# 而不是像已登记缺口那样被降级成 PASS。
stub_all 0
export GATE_CMD_TRACKING="exit 1"
$GATE --only=tracking --json >"$TMP/s9.json" 2>&1
RC=$?
ck "exit=1" "1" "$RC"
ck "tracking 记 FAIL" "1" "$(grep -o '{"stage":"tracking","verdict":"FAIL"' "$TMP/s9.json" | wc -l | tr -d ' ')"
ck "fail=1" "1" "$(grep -o '"fail":[0-9]*' "$TMP/s9.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-10] web 阶段：前端断言失败必须阻断"
# 这一条守的是「加了阶段但阶段永远是绿的」——那等于没加。
# 用桩命令让前端测试必然失败，验证门禁把它判成 FAIL 而不是跳过或放行。
stub_all 0
export GATE_CMD_WEB="exit 1"
$GATE --only=web --json >"$TMP/s10.json" 2>&1
RC=$?
unset GATE_CMD_WEB
ck "exit=1" "1" "$RC"
ck "web 记 FAIL" "1" "$(grep -o '{"stage":"web","verdict":"FAIL"' "$TMP/s10.json" | wc -l | tr -d ' ')"
ck "fail=1" "1" "$(grep -o '"fail":[0-9]*' "$TMP/s10.json" | head -1 | cut -d: -f2)"

echo ""
echo "[S-10b] web 阶段：前端测试通过时记 PASS"
stub_all 0
export GATE_CMD_WEB="exit 0"
$GATE --only=web --json >"$TMP/s10b.json" 2>&1
RC=$?
unset GATE_CMD_WEB
ck "exit=0" "0" "$RC"
ck "web 记 PASS" "1" "$(grep -o '{"stage":"web","verdict":"PASS"' "$TMP/s10b.json" | wc -l | tr -d ' ')"

echo ""
echo "== 自检结果：PASS=$PASS FAIL=$FAIL =="
[ "$FAIL" -eq 0 ] || exit 1
