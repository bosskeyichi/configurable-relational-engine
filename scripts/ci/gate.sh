#!/usr/bin/env bash
# ============================================================
# CI 门禁总入口（O-1：把 qa 实测法固化进 CI，失败即阻断）
#
# 为什么需要这个脚本
#   第十二轮之前，「能不能放行」靠人工按清单逐条敲命令：单测、I-1 数据真实性审计、
#   浏览器逐页实走。命令散落在文档里，漏跑一条看不出来，放行结论实际挂在执行者的记忆上。
#   本脚本把这几类验证固化成一条命令，任一阶段失败即整体非零退出，作为发版阻断点。
#
# 四个阶段
#   preflight  工具链与依赖自检（JDK17 / Maven / 前端依赖 / Playwright 浏览器）
#   tracking   源文件纳管自检：源码有没有被 .gitignore 吞掉、构建必需文件是否被跟踪、
#              有无调试输出残留与明文密钥、部署脚本是否写死绝对路径（纯静态，不需起服务）
#   wiring     能力-接线一致性审计（§104 E3-1）：声明了但没有任何调用方的端点，静态扫描，不需起服务
#   web        前端单测（node:test），不需要浏览器与服务
#   unit       后端单测，真实跑 surefire 报告
#   audit      I-1 数据真实性审计：页面聚合值 vs 后端真值、扰动跟随、降级显式标注、鉴权口径
#   ui         O-1 浏览器逐页实走：按角色打开各页，控制台零错误、期望形态成立
#
# 退出码
#   0  全部通过，放行
#   1  有阶段失败，阻断（产品缺陷）
#   2  环境未就绪导致阶段无法执行，阻断（不是产品缺陷，但同样不放行）
#
# 为什么失败后仍跑完所有阶段
#   门禁的价值是一次给出全部证据。遇到第一个失败就退出，会让人为了看下一个问题反复重跑。
#   需要本地快速反馈时用 --fail-fast。
#
# 用法
#   bash scripts/ci/gate.sh                  # 全量
#   bash scripts/ci/gate.sh --only=web,unit  # 只跑指定阶段（逗号分隔）
#   bash scripts/ci/gate.sh --skip=ui        # 跳过指定阶段
#   bash scripts/ci/gate.sh --fail-fast      # 首个失败立即停
#   bash scripts/ci/gate.sh --json           # 机器可读汇总（CI 采集用）
#   bash scripts/ci/gate.sh --list           # 列出阶段
# ============================================================
set -u
cd "$(dirname "$0")/../.." || exit 1

STAGES=(preflight tracking wiring web unit audit ui)
ONLY=""; SKIP=""; FAIL_FAST=0; JSON_ONLY=0
RESULT_DIR="${RESULT_DIR:-scripts/ci/.out}"
mkdir -p "$RESULT_DIR"

for a in "$@"; do
  case "$a" in
    --only=*) ONLY="${a#*=}" ;;
    --skip=*) SKIP="${a#*=}" ;;
    --fail-fast) FAIL_FAST=1 ;;
    --json) JSON_ONLY=1 ;;
    --list)
      printf '%s\n' "${STAGES[@]}"
      exit 0
      ;;
    -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
    *) echo "[FATAL] 未知参数: $a" >&2; exit 2 ;;
  esac
done

# 阶段命令可被环境变量覆盖：只为 selfcheck.sh 注入受控的通过/失败用例，
# 用来验证「阶段失败必然阻断」这条逻辑本身成立。生产不要设置这些变量。
TRACKING_CMD="${GATE_CMD_TRACKING:-node scripts/check-source-tracking.mjs}"
UNIT_CMD="${GATE_CMD_UNIT:-bash scripts/api-smoke/run-unit-tests.sh}"
# 前端单测：纯 node:test，不需要浏览器也不需要起服务，只要有 node 与已安装的依赖。
# 为什么单列一个阶段而不是并进 unit：unit 是 Maven 报表口径，混进来会让
# 「后端全绿」和「前端全绿」在汇总里只剩一个结论，坏了不知道坏在哪。
WEB_CMD="${GATE_CMD_WEB:-node --test test/*.test.mjs}"
WIRING_CMD="${GATE_CMD_WIRING:-node scripts/check-capability-wiring.mjs}"
AUDIT_CMD="${GATE_CMD_AUDIT:-bash scripts/api-smoke/audit-data-truth.sh --json}"
# 回放链路回归：同一窗口连跑两次 dry-run 比对 stateHash。
# 不要求服务在跑——脚本自己判可用性，连不上就记 BLOCK 而不是 FAIL。
REPLAY_CMD="${GATE_CMD_REPLAY:-bash scripts/api-smoke/replay-stable.sh}"
UI_BASE="${GATE_UI_BASE:-http://127.0.0.1:5173}"
UI_CMD="${GATE_CMD_UI:-node frontend/scripts/check-ui.mjs --base=$UI_BASE}"

say() { [ "$JSON_ONLY" -eq 1 ] || echo "$@"; }

in_list() { # needle csv（--only/--skip 用逗号分隔）
  case ",${2}," in *,"${1}",*) return 0 ;; *) return 1 ;; esac
}

# 阶段是否被选中：RUN_STAGES 是数组，按元素逐个比对。
# 不能复用 in_list——它匹配的是逗号分隔串，而 "${RUN_STAGES[*]}" 是空格分隔，
# 直接套用会让所有阶段都判成"未选中"，于是全跳过却汇总成 PASS（虚假放行）。
selected() {
  local n="$1" s
  for s in "${RUN_STAGES[@]:-}"; do
    [ "$s" = "$n" ] && return 0
  done
  return 1
}

# ---------- 环境自检说明 ----------
# 环境红（临时目录被清理、Maven 假成功、PG 作业回收、Neo4j 端口冲突、后台作业上限）
# 与代码红要分开看：前者重跑或换环境能过，后者才是实现问题。汇总里单独点名。

# ---------- 能力探测：缺什么就只阻断依赖它的阶段 ----------
CAP_JDK17=0; CAP_MVN=0; CAP_WEB=0; CAP_BROWSER=0
CAP_NOTE=()

probe_caps() {
  # 自检用桩命令替换各阶段时，能力探测没有意义（桩不依赖 JDK/浏览器）。
  # GATE_SKIP_CAPS=1 只给 selfcheck.sh 用，生产不要设。
  if [ "${GATE_SKIP_CAPS:-0}" = "1" ]; then
    CAP_JDK17=1; CAP_MVN=1; CAP_WEB=1; CAP_BROWSER=1
    return 0
  fi
  # 必须先 source env.sh 再探 JDK：env.sh 会把 JAVA_HOME 指向 17 并前置进 PATH。
  # 顺序反了探到的就是 shell 默认的 23，于是"JDK 不是 17"把 unit 阶段整段判成 BLOCK——
  # 那是探测顺序造成的假失败，不是环境真的缺 JDK17。
  # shellcheck disable=SC1091
  [ -f scripts/api-smoke/env.sh ] && source scripts/api-smoke/env.sh >/dev/null 2>&1
  case "$(java -version 2>&1 | head -1)" in
    *17*) CAP_JDK17=1 ;;
    *) CAP_NOTE+=("JDK 不是 17：$(java -version 2>&1 | head -1)") ;;
  esac
  if [ -n "${MVN:-}" ] && [ -x "${MVN:-}" ]; then CAP_MVN=1
  else CAP_NOTE+=("找不到 Maven：${MVN:-未定义}"); fi

  [ -d frontend/node_modules ] && [ -f frontend/node_modules/vite/package.json ] && CAP_WEB=1
  [ "$CAP_WEB" -eq 0 ] && CAP_NOTE+=("前端依赖未安装：先 cd frontend && pnpm install")

  # UI 阶段默认用「完整 chrome」，不用 headless shell。
  #
  # 为什么必须区分：playwright 的 chromium.executablePath() 默认指向
  # chromium_headless_shell-<rev>/chrome-headless-shell.exe，而 headless shell 是
  # 精简外壳，缺部分真实渲染能力。UI 门禁要验证的是「页面在真实浏览器里能开、控制台零错误」，
  # 用外壳跑出来的通过不能等同于真实浏览器通过——那会把门禁的结论放宽。
  #
  # 实测踩过两次：目录里只有 chromium-1208 时版本不匹配，启动抛
  # "Executable doesn't exist"，门禁把环境问题记成产品失败（FAIL），结论就错了。
  # 所以这里只认「完整 chrome 的 chrome.exe 真实存在」这一条判据，
  # 缺了就由调用方记 BLOCK（退出码 2），不放宽、不降级。
  if [ -z "${UI_CHROMIUM:-}" ]; then
    # LOCALAPPDATA 是 Windows 反斜杠路径（C:\Users\...），MSYS 的 glob 匹配不了，
    # 必须先 cygpath -u 转成 /c/Users/... 才能展开。实测踩过：不转的话循环拿到的
    # 是字面量 chromium-*，[ -x ] 恒假，于是明明装了完整 chrome 却被判 BLOCK。
    local root d want
    root=$(cygpath -u "${LOCALAPPDATA:-$HOME/AppData/Local}" 2>/dev/null || echo "${LOCALAPPDATA:-$HOME/AppData/Local}")
    # 优先取与当前 playwright 版本匹配的那个 rev，避免多版本并存时选到旧版
    want=$( cd frontend 2>/dev/null && node -e "const{chromium}=require('playwright');const m=chromium.executablePath().match(/chromium-(\\d+)/);process.stdout.write(m?m[1]:'')" 2>/dev/null )
    for d in "$root"/ms-playwright/chromium-*/chrome-win64/chrome.exe; do
      [ -x "$d" ] || continue
      if [ -n "$want" ]; then
        case "$d" in *"/chromium-$want/"*) UI_CHROMIUM="$d"; break ;; esac
      else
        UI_CHROMIUM="$d"; break
      fi
    done
    # 没有版本匹配的，退到任意一个完整 chrome（仍比 headless shell 更接近真实浏览器）
    if [ -z "${UI_CHROMIUM:-}" ]; then
      for d in "$root"/ms-playwright/chromium-*/chrome-win64/chrome.exe; do
        [ -x "$d" ] && { UI_CHROMIUM="$d"; break; }
      done
    fi
  fi
  if [ -n "${UI_CHROMIUM:-}" ] && [ -x "${UI_CHROMIUM}" ]; then
    CAP_BROWSER=1
    # 传给 check-ui.mjs 前必须转成 Windows 路径：Node 不认 MSYS 的 /c/Users/...，
    # 直接传会报 "executable doesn't exist"（实测踩过，bash 里 [ -x ] 却是真的）。
    # 用户显式设置的值原样保留，只对我们自己 glob 出来的路径做转换。
    case "${UI_CHROMIUM}" in
      /*) UI_CHROMIUM=$(cygpath -w "${UI_CHROMIUM}" 2>/dev/null || echo "${UI_CHROMIUM}") ;;
    esac
    # 显式传给 check-ui.mjs：它读 UI_CHROMIUM 决定 chromium.launch 的 executablePath，
    # 不导出的话子进程仍会退回 headless shell。
    export UI_CHROMIUM
  fi
  [ "$CAP_BROWSER" -eq 0 ] && CAP_NOTE+=("完整 chrome 不可用（需 chromium-<rev>/chrome-win64/chrome.exe）：cd frontend && pnpm exec playwright install chromium；或设 UI_CHROMIUM 指向已有 chrome.exe")
}

probe_caps

# ---------- 结果收集 ----------
declare -a ROWS=()
N_PASS=0; N_FAIL=0; N_BLOCK=0; N_SKIP=0
FIRST_FAIL=""

rec() { # stage verdict seconds detail
  ROWS+=("${1}|${2}|${3}|${4}")
  case "$2" in
    PASS)  N_PASS=$((N_PASS+1)) ;;
    FAIL)  N_FAIL=$((N_FAIL+1)); [ -z "$FIRST_FAIL" ] && FIRST_FAIL="$1" ;;
    BLOCK) N_BLOCK=$((N_BLOCK+1)) ;;
    SKIP)  N_SKIP=$((N_SKIP+1)) ;;
  esac
  say "  [$2] ${1}（${3}s）${4:+ $4}"
}

run_stage() { # name cmd capability_ok capability_note
  local name="$1" cmd="$2" capok="${3:-1}" capnote="${4:-}"
  local t0 t1 sec rc verdict log
  log="${RESULT_DIR}/${name}.log"

  if ! selected "$name"; then
    rec "$name" SKIP 0 "未选中"
    return 0
  fi
  if [ "$capok" -eq 0 ]; then
    rec "$name" BLOCK 0 "前置不满足：$capnote"
    return 0
  fi

  say "---- $name ----"
  t0=$(date +%s)
  # 输出同时落盘：CI 里只看到最终汇总，排查要能回看原始日志
  ( eval "$cmd" ) >"$log" 2>&1
  rc=$?
  t1=$(date +%s); sec=$((t1-t0))

  # 退出码约定与被调用脚本一致：0 通过；2 环境未就绪；其余为失败
  case "$rc" in
    0) verdict=PASS ;;
    2) verdict=BLOCK ;;
    *) verdict=FAIL ;;
  esac
  if [ "$verdict" != "PASS" ] && [ "$JSON_ONLY" -eq 0 ]; then
    sed -n '1,40p' "$log" | sed 's/^/    | /'
    say "    （完整日志：$log）"
  fi
  rec "$name" "$verdict" "$sec" ""
  [ "$verdict" = "FAIL" ] && [ "$FAIL_FAST" -eq 1 ] && return 1
  return 0
}

# ---------- 选中阶段 ----------
declare -a RUN_STAGES=()
for s in "${STAGES[@]}"; do
  [ -n "$ONLY" ] && ! in_list "$s" "$ONLY" && continue
  [ -n "$SKIP" ] && in_list "$s" "$SKIP" && continue
  RUN_STAGES+=("$s")
done
if [ "${#RUN_STAGES[@]}" -eq 0 ]; then
  echo "[FATAL] 没有选中任何阶段（--only=$ONLY --skip=$SKIP）" >&2
  exit 2
fi

say "== CI 门禁 =="
say "  阶段：${RUN_STAGES[*]}"
say "  结果目录：$RESULT_DIR"
if [ "${#CAP_NOTE[@]}" -gt 0 ]; then
  say "  能力缺口："
  for n in "${CAP_NOTE[@]}"; do say "    - $n"; done
fi
say ""

# preflight 自身：把能力探测结果作为一条判据落档
probe_stage() {
  if [ "$CAP_JDK17" -eq 1 ] && [ "$CAP_MVN" -eq 1 ]; then
    rec preflight PASS 0 "JDK17 + Maven 就绪"
    return 0
  fi
  rec preflight BLOCK 0 "${CAP_NOTE[*]:-工具链不完整}"
  return 0
}

# --fail-fast 时一旦出现失败/阻断就不再启动后续阶段：后续阶段可能耗时数分钟，
# 且失败原因已被前一个阶段说明，继续跑只是浪费。
STOP=0
stop_if_needed() {
  [ "$FAIL_FAST" -eq 1 ] || return 0
  if [ "$N_FAIL" -gt 0 ] || [ "$N_BLOCK" -gt 0 ]; then STOP=1; fi
}

# --fail-fast 跳过的阶段必须留下 SKIP 记录。
# 直接不调用 run_stage 会让该阶段在汇总里整行消失，CI 侧无法区分
# "没跑" 与 "跑过且通过"——这正是门禁最不该有的模糊。
skip_rest() { # stage...
  local s
  for s in "$@"; do
    selected "$s" && rec "$s" SKIP 0 "fail-fast 中止，未执行"
  done
}

if selected preflight; then
  say "---- preflight ----"
  probe_stage
else
  rec preflight SKIP 0 "未选中"
fi
stop_if_needed

# tracking：纯静态扫描，只要有 node 与 git 即可，不依赖 JDK/Maven/服务。
# 放在 wiring 之前：它查的是"源码在不在库里"，比"端点有没有人调"更靠前，
# 源码都不在版本管理里时，讨论接线没有意义。
if [ "$STOP" -eq 0 ]; then
  if ! selected tracking; then
    rec tracking SKIP 0 "未选中"
  else
    say "---- tracking ----"
    _t0=$(date +%s)
    ( eval "$TRACKING_CMD" ) >"${RESULT_DIR}/tracking.log" 2>&1
    _rc=$?
    _t1=$(date +%s)
    case "$_rc" in
      0) rec tracking PASS $((_t1-_t0)) "" ;;
      2) rec tracking BLOCK $((_t1-_t0)) "node 或 git 不可用" ;;
      *) rec tracking FAIL $((_t1-_t0)) ""; sed -n '1,40p' "${RESULT_DIR}/tracking.log" | sed 's/^/    | /' ;;
    esac
    stop_if_needed
  fi
fi

# wiring：纯静态扫描，只要有 node 即可，不依赖 JDK/Maven/服务。
# 退出码 3 表示"无未登记项但有已登记缺口"——那是如实标注，不是失败：
# 把已知缺口也当 FAIL，门禁会长期红着，红久了就没人看它了。
if [ "$STOP" -eq 0 ]; then
  if ! selected wiring; then
    rec wiring SKIP 0 "未选中"
  else
    say "---- wiring ----"
    _t0=$(date +%s)
    ( eval "$WIRING_CMD" ) >"${RESULT_DIR}/wiring.log" 2>&1
    _rc=$?
    _t1=$(date +%s)
    case "$_rc" in
      0) rec wiring PASS $((_t1-_t0)) "" ;;
      3) rec wiring PASS $((_t1-_t0)) "有已登记缺口（见 ${RESULT_DIR}/wiring.log）" ;;
      2) rec wiring BLOCK $((_t1-_t0)) "node 不可用" ;;
      *) rec wiring FAIL $((_t1-_t0)) ""; sed -n '1,40p' "${RESULT_DIR}/wiring.log" | sed 's/^/    | /' ;;
    esac
    stop_if_needed
  fi
fi

# web：前端单测。放在 unit 之前——纯 node:test 秒级完成，
# 而且它不依赖 JDK/Maven，工具链缺 Maven 时也不该把前端测试一起挡掉。
# 此前前端 160+ 项测试只能靠人记得手动跑 cd frontend && node --test，
# 漏跑的表现是「门禁全绿但前端断言早已失效」，和 check-ui 的锚点漂移是同一类问题。
if [ "$STOP" -eq 0 ]; then
  if ! selected web; then
    rec web SKIP 0 "未选中"
  elif [ "$CAP_WEB" -ne 1 ]; then
    rec web BLOCK 0 "前端依赖未安装：先 cd frontend && pnpm install"
  else
    run_stage web "cd frontend && $WEB_CMD" 1 ""
    stop_if_needed
  fi
fi

# unit：需要 JDK17 + Maven
if [ "$STOP" -eq 0 ]; then
  run_stage unit "$UNIT_CMD" "$([ "$CAP_JDK17" -eq 1 ] && [ "$CAP_MVN" -eq 1 ] && echo 1 || echo 0)" "JDK17 或 Maven 缺失"
  stop_if_needed
fi

# audit / ui：脚本自己探测服务，退出码 2 表示环境未就绪，由 run_stage 映射为 BLOCK
# 审计脚本能自己判断网关/图/分析服务是否可达（不可达时退出码 2）。
# 但它只探到网关：网关 health 是 200，下游 auth 没起时登录会失败，
# 脚本把「登录失败」记成 FAIL —— 那是环境问题，不是数据造假。
# 所以这里补一道 auth 可达性前置，避免把环境问题算成产品缺陷。
audit_ready() {
  [ "${GATE_AUDIT_SKIP_PREPROBE:-0}" = "1" ] && return 0
  local c
  c=$(curl -s -o /dev/null -w '%{http_code}' -m 3 "${BASE_URL_DIRECT_AUTH:-http://127.0.0.1:8081}/actuator/health" 2>/dev/null)
  # 只判 000 不够：实测 8081 返回 503（服务起了但依赖未连上），
  # 那种状态下登录照样失败，仍属环境未就绪。非 200 一律阻断。
  [ "$c" = "200" ] || { AUDIT_BLOCK_REASON="auth-service 未就绪（http=${c}，${BASE_URL_DIRECT_AUTH:-http://127.0.0.1:8081}），审计无法登录"; return 1; }
  return 0
}

# 同 ui：先判选中再判中止，避免把「跳过」记成别的结论
if ! selected audit; then
  rec audit SKIP 0 "未选中"
elif [ "$STOP" -eq 1 ]; then
  rec audit SKIP 0 "fail-fast 中止，未执行"
elif audit_ready; then
  run_stage audit "$AUDIT_CMD" 1 ""
  stop_if_needed
else
  rec audit BLOCK 0 "$AUDIT_BLOCK_REASON"
fi
# ui 阶段额外要求「前端可访问 + 网关可登录」。
# 实测踩过：后端没起时 check-ui 会登录失败，于是每页都缺关键元素、报一堆 FAIL。
# 那不是产品缺陷，是环境没就绪——直接跑会让门禁把环境问题算成产品失败，
# 结论就错了。所以先探前置，不满足就记 BLOCK。
ui_ready() {
  # 自检会用桩命令替换 ui 阶段，此时不应再被真实服务可达性拦住；
  # GATE_UI_SKIP_PREPROBE=1 只给 selfcheck.sh 用，生产不要设。
  [ "${GATE_UI_SKIP_PREPROBE:-0}" = "1" ] && return 0
  local fe be
  fe=$(curl -s -o /dev/null -w '%{http_code}' -m 3 "${GATE_UI_BASE:-http://127.0.0.1:5173}/" 2>/dev/null)
  [ "$fe" = "000" ] && { UI_BLOCK_REASON="前端未启动（$UI_BASE）"; return 1; }
  be=$(curl -s -o /dev/null -w '%{http_code}' -m 3 "${BASE_URL:-http://127.0.0.1:8080}/actuator/health" 2>/dev/null)
  [ "$be" = "000" ] && { UI_BLOCK_REASON="后端网关未启动（${BASE_URL:-http://127.0.0.1:8080}）"; return 1; }
  return 0
}

# 先判是否选中：--skip=ui 时该阶段应记 SKIP，
# 不能被前置探测改写成 BLOCK（跳过与阻断是两回事，混了就看不出是谁没跑）。
if ! selected ui; then
  rec ui SKIP 0 "未选中"
elif [ "$STOP" -eq 1 ]; then
  rec ui SKIP 0 "fail-fast 中止，未执行"
elif [ "$CAP_WEB" -ne 1 ] || [ "$CAP_BROWSER" -ne 1 ]; then
  rec ui BLOCK 0 "前端依赖或 Playwright 浏览器未就绪"
elif ui_ready; then
  run_stage ui "cd frontend && $UI_CMD" 1 ""
else
  rec ui BLOCK 0 "$UI_BLOCK_REASON"
fi

# ---------- 汇总 ----------
if [ "$N_FAIL" -gt 0 ]; then RC=1
elif [ "$N_BLOCK" -gt 0 ]; then RC=2
else RC=0; fi

say ""
say "==================== 门禁结果 ===================="
say "  PASS=$N_PASS  FAIL=$N_FAIL  BLOCKED=$N_BLOCK  SKIP=$N_SKIP"
case "$RC" in
  0) say "  放行：全部阶段通过。" ;;
  1) say "  阻断：阶段 $FIRST_FAIL 失败，不放行。" ;;
  2) say "  阻断：存在环境未就绪的阶段，不放行（补齐环境后重跑）。" ;;
esac
say "=================================================="

if [ "$JSON_ONLY" -eq 1 ]; then
  v=PASS; [ "$RC" -eq 1 ] && v=FAIL; [ "$RC" -eq 2 ] && v=BLOCKED
  printf '{"verdict":"%s","pass":%d,"fail":%d,"blocked":%d,"skip":%d,"stages":[' \
    "$v" "$N_PASS" "$N_FAIL" "$N_BLOCK" "$N_SKIP"
  first=1
  for r in "${ROWS[@]}"; do
    [ "$first" -eq 1 ] || printf ','
    first=0
    IFS='|' read -r nm vd sc dt <<< "$r"
    dt=$(printf '%s' "$dt" | sed 's/\\/\\\\/g; s/"/\\"/g')
    printf '{"stage":"%s","verdict":"%s","seconds":%s,"detail":"%s"}' "$nm" "$vd" "${sc:-0}" "$dt"
  done
  printf ']}\n'
fi

exit "$RC"