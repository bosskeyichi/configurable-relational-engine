#!/usr/bin/env bash
# ============================================================
# 确保 PostgreSQL 可用。所有依赖真实库的任务，跑验证前先执行本脚本。
#
# 定位（项目负责人纠正后的准确表述）：
#   本机 PG 实例不被 Windows 服务管理器托管（服务包装器恒为 STOPPED），
#   实例以 pg_ctl 当前用户身份起。这种实例**被停掉后不会自己起来**，
#   但**一旦起来就能稳定工作**。所以需要的是一个「确保它在跑」的入口，
#   而不是去追查一个并不存在的「自动停止」根因。
#
# 做的事（顺序不可颠倒）：
#   1. 三信号检查：服务包装器 / 5432 监听 / pg_isready
#      —— 判定只看「5432 能连」，服务包装器状态仅打印作参考
#   2. 不可用则 pg_ctl start（后台方式，避免 MSYS 下挂起无输出）
#   3. 轮询 /dev/tcp 探测 + pg_isready，带超时（不用固定 sleep）
#   4. 退出码明确：0=可用、1=起不来、2=环境不满足
#
# 为什么用 /dev/tcp 而不是只靠 pg_isready：
#   pg_isready 发的是 PG 协议包，某些中间状态（进程在但还没 listen）会返回 no response；
#   /dev/tcp 只做 TCP 握手，能更早发现端口已开。两者结合判得更准。
#
# 为什么后台启动而不是直接 pg_ctl start -w：
#   实测在 MSYS 下 pg_ctl start 会挂起无输出（项目负责人也遇到过），
#   表现为「命令卡死」。用 >/dev/null 2>&1 & 脱离当前会话，再由本脚本自己轮询。
#
# 用法：
#   bash scripts/db/pg-ensure.sh              # 确保在跑（默认超时 60s）
#   bash scripts/db/pg-ensure.sh --timeout 120
#   bash scripts/db/pg-ensure.sh --check-only  # 只检查不启动（CI 里用）
#   bash scripts/db/pg-ensure.sh --quiet       # 只输出结论行
#
# 不需要 PG_PASSWORD：本脚本只判「端口能不能连」，不发认证包。
# 需要口令的验证脚本自己从 PG_PASSWORD 读，不要在本脚本里传。
# ============================================================
set -u

PG_CTL=${PG_CTL:-/c/Program\ Files/PostgreSQL/18/bin/pg_ctl.exe}
PG_ISREADY=${PG_ISREADY:-/c/Program\ Files/PostgreSQL/18/bin/pg_isready.exe}
PGDATA=${PGDATA:-C:/Program Files/PostgreSQL/18/data}
PGPORT=${PGPORT:-5432}
PGHOST=${PGHOST:-127.0.0.1}
TIMEOUT=60
CHECK_ONLY=0
QUIET=0

while [ $# -gt 0 ]; do
  case "$1" in
    --timeout)   TIMEOUT="${2:-60}"; shift 2 ;;
    --check-only) CHECK_ONLY=1; shift ;;
    --quiet)     QUIET=1; shift ;;
    -h|--help)   sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "未知参数：$1（--help 看用法）" >&2; exit 2 ;;
  esac
done

log() { [ "$QUIET" = "1" ] || echo "$@"; }

# ---------- 环境检查 ----------
[ -x "$PG_CTL" ]     || { echo "[FATAL] 找不到 pg_ctl：$PG_CTL" >&2; exit 2; }
[ -x "$PG_ISREADY" ] || { echo "[FATAL] 找不到 pg_isready：$PG_ISREADY" >&2; exit 2; }
[ -d "$PGDATA" ]     || { echo "[FATAL] 找不到 data 目录：$PGDATA" >&2; exit 2; }

# ---------- 探测函数 ----------
# 判据：**三信号任一满足即可用**（项目负责人明确要求）。
#
# 为什么不是三个都满足才算可用：三者测的是不同层面的东西——
#   netstat 看端口有没有被 listen，pg_isready 看 PG 协议能不能握手，sc query 看服务管理器管没管。
#   这台机器服务包装器恒为 STOPPED（实例是 pg_ctl 起的，服务管理器不管），
#   若要求「三个都满足」会永远判成不可用。反过来，只要端口能连上且协议能握手，
#   就足以说明「可以跑真实库验证」——这正是本脚本要保证的事。
# 注意 2>&1 的位置：/dev/tcp 连不上时 bash 会往 stderr 打「Connection refused」，
# 那是探测的正常结果、不是错误。若只重定向命令本身的输出，这行会漏到调用方 stderr 里，
# 让调用方误以为脚本出错（实测踩过）。所以整条子 shell 一起重定向。
tcp_open() { { (echo > /dev/tcp/$PGHOST/$PGPORT); } >/dev/null 2>&1; }
pg_ready() { "$PG_ISREADY" -h "$PGHOST" -p "$PGPORT" -q >/dev/null 2>&1; }

probe() {
  local listening=0 ready=0 svc='unknown'
  tcp_open && listening=1
  pg_ready && ready=1
  command -v sc >/dev/null 2>&1 && svc=$(sc query postgresql-x64-18 2>/dev/null | grep -oE 'RUNNING|STOPPED' | head -1)

  log "  信号1 服务包装器 : ${svc:-unknown}"
  log "  信号2 $PGPORT 端口  : $([ $listening -eq 1 ] && echo OPEN || echo CLOSED)"
  log "  信号3 pg_isready : $([ $ready -eq 1 ] && echo accepting || echo 'no response')"

  # 任一满足即可用。实际以「端口 OPEN」或「pg_isready accepting」为准；
  # 服务包装器 RUNNING 也算可用（若将来改成服务托管，这条就生效）。
  if [ $listening -eq 1 ] || [ $ready -eq 1 ] || [ "$svc" = "RUNNING" ]; then
    return 0
  fi
  return 1
}

log "== PG 可用性检查 =="
if probe; then
  log "[OK] PG 可用"
  [ "$QUIET" = "1" ] && echo "PG=OK"
  exit 0
fi

if [ "$CHECK_ONLY" = "1" ]; then
  echo "[FAIL] PG 不可用（--check-only，不尝试启动）" >&2
  [ "$QUIET" = "1" ] && echo "PG=DOWN"
  exit 1
fi

# ---------- 拉起 ----------
log ""
log "== PG 不可用，尝试启动 =="
mkdir -p "$PGDATA/log" 2>/dev/null
LOG="$PGDATA/log/pg-ensure-$(date +%Y%m%d-%H%M%S).log"

# 后台启动：>/dev/null 2>&1 & 让 pg_ctl 脱离当前会话。
# 不加 -w：MSYS 下 -w 会挂起，等待交给下面的轮询。
"$PG_CTL" start -D "$PGDATA" -l "$LOG" >/dev/null 2>&1 &
log "  已发起启动，等待 accepting connections（超时 ${TIMEOUT}s）"

# ---------- 轮询等待 ----------
ELAPSED=0
while [ $ELAPSED -lt "$TIMEOUT" ]; do
  sleep 1
  ELAPSED=$((ELAPSED+1))
  if pg_ready; then
    log ""
    log "[OK] PG 已就绪（等待 ${ELAPSED}s）"
    probe || true
    [ "$QUIET" = "1" ] && echo "PG=OK"
    exit 0
  fi
  # 每 10 秒报一次进度，避免看起来卡死
  [ $((ELAPSED % 10)) -eq 0 ] && log "  ...已等待 ${ELAPSED}s"
done

# ---------- 失败诊断 ----------
echo "" >&2
echo "[FAIL] 等待 ${TIMEOUT}s 后 PG 仍不可用" >&2
echo "" >&2
echo "当前三信号：" >&2
QUIET=0 probe >&2 2>&1 || true
echo "" >&2
echo "启动日志（$LOG）：" >&2
if [ -f "$LOG" ]; then
  # 日志是 GBK，用 python 解码，否则乱码看不出问题
  python - "$LOG" <<'PY' 2>/dev/null || tail -20 "$LOG" >&2
import sys
raw = open(sys.argv[1], 'rb').read()
for enc in ('gbk','cp936','utf-8'):
    try:
        print(raw.decode(enc)[-1500:]); break
    except Exception:
        continue
PY
else
  echo "  （日志不存在，pg_ctl 可能没启动成功）" >&2
fi
echo "" >&2
echo "常见原因与处置：" >&2
echo "  1. data/postmaster.pid 里的 PID 还活着 → 已有实例占着，先确认那个进程是不是 PG" >&2
echo "  2. 5432 被别的进程占 → netstat -ano | grep :5432 看 PID，tasklist /FI 'PID eq <pid>'" >&2
echo "  3. 日志有「数据库系统没有正确的关闭」→ 正在崩溃恢复，把 --timeout 加大再试" >&2
echo "  4. 日志有「共享冲突」→ 反病毒/备份软件锁住 data 目录" >&2
exit 1
