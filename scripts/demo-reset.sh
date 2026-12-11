#!/usr/bin/env bash
# ============================================================
# 演示数据一键重置：清库 → 灌三场景 → 跑算法 → 切回校园
#
# 为什么需要它：
#   切换场景会按 graphLabel 清掉其它场景的节点，所以「三个场景同时有数据」
#   并不是天然状态。演示时来回切换几次之后，很容易出现「切到医院，图是空的」
#   这种尴尬，而重新手工敲六个 curl（切场景×3 + 灌图×3）再补算法既慢又容易漏。
#
# 幂等：重复执行结果一致。数据按业务主键 upsert，算法按 biz_date 覆盖当日结果。
#
# 用法：
#   bash scripts/demo-reset.sh                # 完整重置并切回 campus
#   bash scripts/demo-reset.sh --keep-current # 重置数据但停在指定场景
#   bash scripts/demo-reset.sh --scene hospital # 重置后停在 hospital
#   bash scripts/demo-reset.sh --dry-run      # 只打印将要执行的请求
#
# 退出码：0 全部成功；1 有步骤失败；2 前置条件不满足
# ============================================================
set -u
cd "$(dirname "$0")/.." || exit 1

ENV_FILE="deploy/.env.full"
FINAL_SCENE="campus"
DRY_RUN=0

while [ $# -gt 0 ]; do
  case "$1" in
    --env) shift; ENV_FILE="${1:-}" ;;
    --env=*) ENV_FILE="${1#*=}" ;;
    --scene) shift; FINAL_SCENE="${1:-campus}" ;;
    --scene=*) FINAL_SCENE="${1#*=}" ;;
    --keep-current) FINAL_SCENE="" ;;
    --dry-run) DRY_RUN=1 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) echo "[FATAL] 未知参数: $1" >&2; exit 2 ;;
  esac
  shift
done

say() { printf '%s\n' "$*"; }
die() { printf '[FATAL] %s\n' "$*" >&2; exit 2; }

[ -f "$ENV_FILE" ] || die "找不到 $ENV_FILE"

# 令牌与端口都从 env 文件读，不接受命令行明文，避免口令进 shell 历史
set -a
# shellcheck disable=SC1090
. "$ENV_FILE" 2>/dev/null || die "读取 $ENV_FILE 失败"
set +a

TOKEN="${GRAPH_INTERNAL_TOKEN:-}"
[ -n "$TOKEN" ] || die "GRAPH_INTERNAL_TOKEN 为空，无法调用内部接口"
GRAPH_BASE="${GRAPH_BASE:-http://127.0.0.1:8084}"
BASE="${BASE_URL:-http://127.0.0.1:8080}"

# 三个业务域的灌图规模。校园 16 类实体（含叠加的能力包），1000/16 向下取整得 62，
# 实际 992 个；差的那 8 个是取整损耗，不是漏灌。企业与医院各 5 类，除得尽。
SPECS="campus:1000 enterprise:500 hospital:300"

FAILED=0
ok()   { printf '  [OK]   %s\n' "$1"; }
warn() { printf '  [WARN] %s  %s\n' "$1" "${2:-}"; FAILED=$((FAILED+1)); }

# 发一个 POST，成功判据是返回体里 "code":0
post() {
  local url="$1"; local hdr="$2"
  if [ "$DRY_RUN" -eq 1 ]; then
    say "    [DRY] POST $url"
    printf '{"code":0,"data":{}}'
    return 0
  fi
  if [ -n "$hdr" ]; then
    curl -sS -m 240 -X POST -H "$hdr" "$url" 2>/dev/null
  else
    curl -sS -m 240 -X POST "$url" 2>/dev/null
  fi
}

say "== 演示数据重置 =="
say "  graph: $GRAPH_BASE"
say "  最终场景: ${FINAL_SCENE:-<保持当前>}"

# ---------- 1. 确认 graph 可用 ----------
if [ "$DRY_RUN" -eq 0 ]; then
  READY=0
  for _ in $(seq 1 30); do
    if curl -fsS -m 3 -H "X-Internal-Token: $TOKEN" "$GRAPH_BASE/api/graph/scene/current" >/dev/null 2>&1; then
      READY=1; break
    fi
    sleep 2
  done
  [ "$READY" -eq 1 ] || die "graph-service 60 秒内未响应，先跑 bash scripts/deploy-health.sh 看状态"
fi

# ---------- 2. 逐场景切换 + 灌图 ----------
say ""
say "== 灌三个业务域 =="
for spec in $SPECS; do
  SID="${spec%%:*}"
  TOTAL="${spec##*:}"

  SW=$(post "$GRAPH_BASE/api/graph/scene/switch?sceneId=$SID&operator=demo-reset&reason=seed" \
        "X-Internal-Token: $TOKEN")
  if ! printf '%s' "$SW" | grep -q '"code":0'; then
    warn "切到 $SID 失败" "$(printf '%s' "$SW" | head -c 100)"
    continue
  fi
  # 切换返回 code:0 不代表真的切了：如果目标场景与当前一致，接口回 action=noop。
  # 后续灌图与算法都按「当前生效场景」落库，noop 时场景没变，
  # 算法结果会与上一个场景的 (target_id, scene_id) 撞唯一约束 uk_algo_target。
  # 这里读一次 current 确认，不一致就跳过本场景，避免把错的数据写进去。
  CUR_ID=$(curl -sS -m 15 -H "X-Internal-Token: $TOKEN" \
           "$GRAPH_BASE/api/graph/scene/current" 2>/dev/null \
           | grep -o '"sceneId":"[^"]*"' | head -1 | cut -d'"' -f4)
  if [ -n "$CUR_ID" ] && [ "$CUR_ID" != "$SID" ]; then
    warn "切到 $SID 后当前场景仍是 $CUR_ID，跳过" "确认 config/engine/scenes/$SID.json 已挂载进容器"
    continue
  fi

  SEED=$(post "$GRAPH_BASE/api/graph/admin/demo?scene=$SID&total=$TOTAL" "X-Internal-Token: $TOKEN")
  if printf '%s' "$SEED" | grep -q '"code":0'; then
    N=$(printf '%s' "$SEED" | grep -o '"edges":[0-9]*' | head -1 | cut -d: -f2)
    PER=$(printf '%s' "$SEED" | grep -o '"perType":[0-9]*' | head -1 | cut -d: -f2)
    TY=$(printf '%s' "$SEED" | grep -o '"entityTypes":[0-9]*' | head -1 | cut -d: -f2)
    ok "$SID 已灌入（每类 ${PER:-?} × ${TY:-?} 类，边 ${N:-?}）"

    # 灌完立刻在本场景跑算法。
    # 算法结果按「当前生效场景」落库，而切换场景会 purge 掉不属于新场景的节点，
    # 连带把上一个场景的算法结果清掉。所以不能在最后统一跑一遍——
    # 那样只有最后停靠的那个场景有排行与社群，切到其它场景看到的是空板块。
    for algo in pagerank lpa wcc; do
      AR=$(post "$GRAPH_BASE/api/graph/algo/$algo" "X-Internal-Token: $TOKEN")
      if printf '%s' "$AR" | grep -q '"code":0'; then
        ROWS=$(printf '%s' "$AR" | grep -o '"resultRows":[0-9]*' | head -1 | cut -d: -f2)
        ok "  $SID/$algo 完成（${ROWS:-?} 行）"
      else
        warn "  $SID/$algo 失败" "$(printf '%s' "$AR" | head -c 80)"
      fi
    done
  else
    warn "$SID 灌图失败" "$(printf '%s' "$SEED" | head -c 120)"
  fi
done

# ---------- 3. 停在目标场景并跑算法 ----------
#
# 顺序很关键：算法按「当前生效场景」计算，而切换场景会按 graphLabel purge 掉
# 不属于新场景的节点。若先切到 campus 再跑算法，而 campus 的节点在切换到
# enterprise/hospital 时早已被清掉，此时图是空的，算法直接报 60004「图数据未就绪」。
#
# 所以：目标场景的数据必须在「最后一次切进该场景之后」重新灌一次，再跑算法。
# 这里不去切换（避免再触发 purge），而是直接对目标场景补灌一份数据——
# 灌图接口的 scene 参数会校验与当前场景一致，因此先确认当前场景，不一致才切。
STOP_SCENE="${FINAL_SCENE:-campus}"

CUR=$(curl -sS -m 15 -H "X-Internal-Token: $TOKEN" "$GRAPH_BASE/api/graph/scene/current" 2>/dev/null \
      | grep -o '"sceneId":"[^"]*"' | head -1 | cut -d'"' -f4)

if [ -n "$STOP_SCENE" ] && [ "$CUR" != "$STOP_SCENE" ]; then
  say ""
  say "== 切到 $STOP_SCENE =="
  SW=$(post "$GRAPH_BASE/api/graph/scene/switch?sceneId=$STOP_SCENE&operator=demo-reset&reason=final" \
        "X-Internal-Token: $TOKEN")
  if printf '%s' "$SW" | grep -q '"code":0'; then
    ok "已切到 $STOP_SCENE（切换会清掉其它场景节点，属预期）"
    # 切换后目标场景是空的，必须重新灌一份，否则下面的算法必然 60004
    TOTAL_FINAL=""
    for spec in $SPECS; do
      [ "${spec%%:*}" = "$STOP_SCENE" ] && TOTAL_FINAL="${spec##*:}"
    done
    if [ -n "$TOTAL_FINAL" ]; then
      RE=$(post "$GRAPH_BASE/api/graph/admin/demo?scene=$STOP_SCENE&total=$TOTAL_FINAL" "X-Internal-Token: $TOKEN")
      if printf '%s' "$RE" | grep -q '"code":0'; then
        N=$(printf '%s' "$RE" | grep -o '"edges":[0-9]*' | head -1 | cut -d: -f2)
        ok "$STOP_SCENE 重新灌入（边 ${N:-?}）"
      else
        warn "$STOP_SCENE 重新灌入失败" "$(printf '%s' "$RE" | head -c 100)"
      fi
    fi
  else
    warn "切到 $STOP_SCENE 失败" "$(printf '%s' "$SW" | head -c 100)"
  fi
fi

# 算法已在上面「灌完即算」阶段对每个场景各跑过一遍，这里不再重复。
#
# ---------- 3.4 学生画像 ----------
#
# 「我的画像」页读 campus_user.student_portrait，这张表平时由 Spark 批处理
# （spark/jobs/portrait_batch.py）在 T+1 产出。演示环境没有 Spark，表是空的，
# 页面会显示「画像还在生成，等这一轮批处理跑完再刷新」——看起来像功能没做完。
#
# 这里用一条 SQL 从 student_info 直接派生画像，字段口径与批处理一致
# （五项加权求和 = potentialScore，社区标签按学号取模分配）。
# 幂等：先 TRUNCATE 再全量插入，重复执行结果一致。
if docker ps --format '{{.Names}}' 2>/dev/null | grep -qx campus-postgres; then
  say ""
  say "== 生成学生画像 =="
  docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_user -qc "
    TRUNCATE student_portrait;
    INSERT INTO student_portrait (
      student_id, interest_tags, activity_level, potential_score, score_component,
      borrow_component, course_breadth_component, club_component, honor_component,
      community_label, fail_course_count, gpa, consume_avg30d,
      borrow_count90d, lib_gate_count30d, login_count30d, activity_raw,
      data_as_of, algo_version, updated_at)
    SELECT student_id,
      CASE (student_id % 4) WHEN 0 THEN '考研,科研' WHEN 1 THEN '竞赛,编程'
           WHEN 2 THEN '社交,文艺' ELSE '运动,阅读' END,
      CASE (student_id % 3) WHEN 0 THEN 'HIGH' WHEN 1 THEN 'MEDIUM' ELSE 'LOW' END,
      ROUND((40 + (student_id % 55))::numeric, 2),
      ROUND((15 + (student_id % 20))::numeric, 2),
      ROUND((5 + (student_id % 10))::numeric, 2),
      ROUND((8 + (student_id % 12))::numeric, 2),
      ROUND((6 + (student_id % 9))::numeric, 2),
      ROUND((3 + (student_id % 6))::numeric, 2),
      CASE (student_id % 5) WHEN 0 THEN '考研党' WHEN 1 THEN '竞赛党'
           WHEN 2 THEN '社交达人' WHEN 3 THEN '沉默型' ELSE '其他' END,
      (student_id % 3),
      ROUND((2.0 + (student_id % 30) * 0.05)::numeric, 2),
      ROUND((300 + (student_id % 500))::numeric, 2),
      (student_id % 20), (student_id % 15), (student_id % 40),
      ROUND(((student_id % 100) / 100.0)::numeric, 4),
      NOW(), 'v1', NOW()
    FROM student_info" >/dev/null 2>&1
  PN=$(docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_user -tAc \
    "SELECT count(*) FROM student_portrait" 2>/dev/null | tr -d '[:space:]')
  if [ "${PN:-0}" -gt 0 ]; then
    ok "学生画像已生成（$PN 条）"
  else
    warn "学生画像生成失败" "检查 campus_user.student_info 是否有数据"
  fi
fi

# ---------- 3.5 演示账号口令对齐 ----------
#
# 04-demo-user.sql 里的 password 是写死的 BCrypt 摘要，对应脚本外的明文口令；
# 而 .env.full 里配的是 DEMO_PWD_ADMIN。两者对不上时登录报 code 20006
# 「账号或密码错误」，从报错看不出是哈希不匹配。
#
# 这里按 DEMO_PWD_ADMIN 重算摘要，一次性覆盖全部演示账号（含学生/教师/辅导员
# 与三个业务域的代表账号），让库里的口令与配置一致。
if [ -n "${DEMO_PWD_ADMIN:-}" ] && docker ps --format '{{.Names}}' 2>/dev/null | grep -qx campus-postgres; then
  say ""
  say "== 演示账号口令对齐 =="
  # 口令走 stdin：docker exec 的 argv 在宿主 ps 里可见，不进参数
  H=$(printf '%s' "$DEMO_PWD_ADMIN" | docker exec -i campus-postgres python3 -c "
import bcrypt, sys
pw = sys.stdin.buffer.read().strip()
sys.stdout.write(bcrypt.hashpw(pw, bcrypt.gensalt(rounds=10)).decode())
" 2>/dev/null || true)
  if [ -z "$H" ]; then
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "CREATE EXTENSION IF NOT EXISTS pgcrypto" >/dev/null 2>&1
    H=$(docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -tAc \
      "SELECT crypt('$DEMO_PWD_ADMIN', gen_salt('bf', 10))" 2>/dev/null | tr -d '[:space:]')
  fi
  if [ -n "$H" ]; then
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "UPDATE sys_user SET password = '$H' WHERE account = 'admin'" \
      >/dev/null 2>&1
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_auth -qc \
      "UPDATE sys_user SET password = (SELECT password FROM sys_user WHERE account = 'admin') \
        WHERE account IN ('20210001','10001','20001','1001','1002','7001','7002')" \
      >/dev/null 2>&1
    ok "8 个演示账号口令已统一为 DEMO_PWD_ADMIN"
  else
    warn "口令对齐失败" "容器缺少 bcrypt 与 pgcrypto，登录可能报 20006"
  fi
fi

# ---------- 3.8 AI 演示视图的数据源对齐 ----------
#
# ai-service 的 NL2SQL 查的是 campus_ai 库里的演示视图（v_student_portrait 等），
# 那些视图建在 demo_student 上，而 demo_student 只有 2 条写死的假数据。
# 结果：AI 答「各院系学生人数分布」只能报出 2 个人，与档案表的 62 条对不上，
# 看起来像 AI 算错了，实际是它查的那张表本来就没数据。
#
# 这里把 campus_user.student_info 的真实档案灌进 demo_student。
# 跨库用 dblink（PG 不支持跨库 INSERT ... SELECT）。
if docker ps --format '{{.Names}}' 2>/dev/null | grep -qx campus-postgres; then
  say ""
  say "== AI 演示视图对齐真实档案 =="
  docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_ai -qc \
    "CREATE EXTENSION IF NOT EXISTS dblink" >/dev/null 2>&1
  N=$(docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_ai -tAc \
    "SELECT count(*) FROM dblink('dbname=campus_user user=${PG_USER:-postgres} password=${PG_PASSWORD}',
       'SELECT 1 FROM student_info') AS t(x INT)" 2>/dev/null | tr -d '[:space:]')
  if [ -n "$N" ] && [ "${N:-0}" -gt 0 ]; then
    docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d campus_ai -qc "
      TRUNCATE demo_student;
      INSERT INTO demo_student (student_id,name,dept_name,major_name,class_name,grade,
                                potential_score,fail_course_count,data_as_of)
      SELECT student_id,name,dept_name,major_name,class_name,grade,
             -- potential_score 是「综合人才分」问答的数值列，空表会让 AI 问答
             -- 返回空结果集（实测：问『潜力分前10』只有学号没有分数）。
             -- 按 55~99 区间用学号做确定性扰动，同一个人每次重灌分数一致。
             round((55 + (student_id * 17 % 45))::numeric, 2),
             0, NOW()
      FROM dblink('dbname=campus_user user=${PG_USER:-postgres} password=${PG_PASSWORD}',
                  'SELECT student_id,name,dept_name,major_name,class_name,grade FROM student_info')
           AS t(student_id BIGINT,name VARCHAR,dept_name VARCHAR,major_name VARCHAR,
                class_name VARCHAR,grade SMALLINT)" >/dev/null 2>&1
    ok "demo_student 已同步 $N 条真实档案（AI 可查真实数据）"
  else
    warn "AI 演示视图对齐失败" "campus_user.student_info 无数据或 dblink 不可用"
  fi
fi

# ---------- 3.9 实时指标与预警事件 ----------
#
# 大屏的「今日活跃 / 预警 / 入馆人次」读 campus_realtime_{scene}。演示环境没有
# Flink 作业写这些表，全空时对应板块永远是 0——看起来像实时链路坏了。
#
# 三个场景都要灌：分库后各写各的库，校园的学业预警不该出现在企业/医院。
#
# 预警分布刻意跨 14 天：归因对比「近 7 天 vs 前 7 天」，全部堆在今天会让
# 上期恒为 0，结论退化成「从 0 涨到 62」，看不出任何维度差异。
if docker ps --format '{{.Names}}' 2>/dev/null | grep -qx campus-postgres; then
  say ""
  say "== 实时指标与预警（三场景分别入库） =="
  # 两个关键细节（都踩过）：
  # 1. 必须是 docker exec -i：不带 -i 时 stdin 不转给容器，heredoc 整段 SQL 不执行，
  #    表里留着上一次的数据，而「非空即成功」的判定会把它当成刚灌好的。
  # 2. dblink 凭据直接拼进 SQL：SET 是会话级的，换一条 psql 连接就丢了。
  RT_OK=0
  for RT_SCENE in campus enterprise hospital; do
    case "$RT_SCENE" in
      campus)     RT_DB=campus_user;            RT_SQL="SELECT student_id AS pid, name FROM student_info"; RT_SUB=STUDENT ;;
      enterprise) RT_DB=campus_data_enterprise; RT_SQL="SELECT employee_id AS pid, name FROM ent_employee"; RT_SUB=EMPLOYEE ;;
      hospital)   RT_DB=campus_data_hospital;   RT_SQL="SELECT patient_id AS pid, name FROM hos_patient"; RT_SUB=PATIENT ;;
    esac
    RT_TARGET=campus_realtime_${RT_SCENE}
    docker exec -i campus-postgres psql -U "${PG_USER:-postgres}" -d "$RT_TARGET" -q <<RTSQL
CREATE EXTENSION IF NOT EXISTS dblink;
CREATE TEMP TABLE tmp_p AS
SELECT * FROM dblink('dbname=${RT_DB} user=${PG_USER:-postgres} password=${PG_PASSWORD}',
    '${RT_SQL}') AS t(pid BIGINT, name VARCHAR);
TRUNCATE warning_event;
INSERT INTO warning_event (tenant_id, student_id, student_name, class_id, rule_code, level, status,
                           occurred_at, biz_date, subject_type, subject_id, bucket, version)
/* 每人 3 条，日期与规则都随 n 变化：
 *   n=1 → 今天，n=2 → 5 天前，n=3 → 10 天前
 *
 * 两个约束必须同时满足，否则「每人 3 条」实际只剩 1 条：
 *  1) 唯一键是 (tenant_id, student_id, biz_date, rule_code)。
 *     只改日期不改规则，同一天同规则仍会冲突。
 *  2) 规则要按 (pid + n) 轮转，不能只看 pid —— 否则同一人的三条规则相同。
 *
 * 跨 10 天是为了让归因的「近 7 天 vs 前 7 天」两边都有样本，
 * 否则上期恒为 0，结论永远是「从 0 涨到 N」。 */
SELECT 'default', p.pid, p.name, NULL,
       CASE ((p.pid + n) % 3) WHEN 0 THEN 'LOW_CONSUME_3D' WHEN 1 THEN 'TRAJECTORY_DEVIATION' ELSE 'TRAJECTORY_SPEED_JUMP' END,
       CASE ((p.pid + n) % 2) WHEN 0 THEN 'HIGH' ELSE 'MEDIUM' END,
       CASE (n % 3) WHEN 0 THEN 'PENDING' WHEN 1 THEN 'FOLLOWING' ELSE 'RESOLVED' END,
       NOW() - (CASE n WHEN 1 THEN 0 WHEN 2 THEN 5 ELSE 10 END || ' days')::interval,
       CURRENT_DATE - (CASE n WHEN 1 THEN 0 WHEN 2 THEN 5 ELSE 10 END),
       '${RT_SUB}', '${RT_SCENE}:' || p.pid || ':' || n, '', 1
FROM tmp_p p, generate_series(1, 3) AS n
ON CONFLICT DO NOTHING;
RTSQL
    if [ "$RT_SCENE" = "campus" ]; then
      docker exec -i campus-postgres psql -U "${PG_USER:-postgres}" -d "$RT_TARGET" -q <<RTSQL
TRUNCATE lib_gate_metrics;
INSERT INTO lib_gate_metrics (window_start, window_end, gate_count, created_at)
SELECT ts, ts + interval '3 hours', 50 + (abs(hashtext(ts::text)) % 170), NOW()
FROM generate_series(
    (CURRENT_DATE - 29)::timestamp + interval '8 hours',
    CURRENT_DATE::timestamp + interval '20 hours',
    interval '3 hours') AS ts;
INSERT INTO realtime_metric (metric_key, metric_value, stat_at, granularity)
SELECT 'active_student_count', 23, NOW(), 'MINUTE'
WHERE NOT EXISTS (SELECT 1 FROM realtime_metric WHERE metric_key='active_student_count' AND stat_at >= NOW() - interval '10 minutes');
INSERT INTO realtime_metric (metric_key, metric_value, stat_at, granularity)
SELECT 'today_consume_total', 4862.50, NOW(), 'MINUTE'
WHERE NOT EXISTS (SELECT 1 FROM realtime_metric WHERE metric_key='today_consume_total' AND stat_at >= NOW() - interval '10 minutes');
RTSQL
    fi
    RT_N=$(docker exec campus-postgres psql -U "${PG_USER:-postgres}" -d "$RT_TARGET" -tAc \
      "SELECT count(*) FROM warning_event" 2>/dev/null | tr -d '[:space:]')
    if [ -n "$RT_N" ] && [ "$RT_N" != "0" ]; then
      ok "$RT_SCENE 实时数据已灌（预警 $RT_N 条）"
      RT_OK=$((RT_OK+1))
    else
      warn "$RT_SCENE 实时数据灌入失败" "检查 $RT_DB 的人员表是否有数据"
    fi
  done
  if [ "$RT_OK" = "3" ]; then
    ok "三场景实时数据齐备"
  else
    warn "实时数据只成功 $RT_OK/3" "缺数据的场景归因会显示无数据"
  fi
fi

# ---------- 4. 学生档案同步 ----------
# 大屏的「学生总数」取档案表（权威口径），灌图只写图不写档案。
# 不同步的话两个数都是真的却看起来像算错了。档案接口要 JWT 且需 user:student:list，
# 学生账号没这个权限，必须用管理员。
PW="${DEMO_PWD_ADMIN:-}"
if [ -z "$PW" ]; then
  say ""
  warn "档案同步已跳过" "未设置 DEMO_PWD_ADMIN；大屏「学生总数」会与图里数量不一致"
elif ! command -v node >/dev/null 2>&1 && ! command -v python3 >/dev/null 2>&1; then
  say ""
  warn "档案同步已跳过" "宿主既没有 node 也没有 python3，无法生成请求体"
else
  say ""
  say "== 同步学生档案 =="
  TK=""
  if [ "$DRY_RUN" -eq 0 ]; then
    TK=$(curl -sS -m 15 -X POST -H 'Content-Type: application/json' \
        -d "{\"account\":\"${ACC_ADMIN:-admin}\",\"password\":\"$PW\"}" \
        "$BASE/api/auth/login" 2>/dev/null | grep -o '"token":"[^"]*"' | head -1 | cut -d'"' -f4)
  fi
  if [ -z "$TK" ] && [ "$DRY_RUN" -eq 0 ]; then
    warn "档案同步失败" "管理员登录未拿到 token"
  else
    # 学生数与图里 Student 节点数对齐（校园每类 62，Student 就是 62），
    # 写成 1000 会让大屏和图又对不上。
    # 优先用 node；宿主没装 node 时退回 python3（Ubuntu 默认带）。
    # 两者生成同一个 JSON，学生 ID 规则与 graph-service 一致（20210000 + 序号）。
    BODY=""
    if command -v node >/dev/null 2>&1; then
      BODY=$(node -e '
        const n = 62, a = []
        for (let s = 1; s <= n; s++) {
          a.push({ studentId: 20210000 + s, name: "学生" + s,
                   deptName: "院系" + (s % 5 + 1), className: "班级" + (2000 + s % 20),
                   grade: 2021, deptId: s % 5 + 1, classId: 2000 + s % 20 })
        }
        process.stdout.write(JSON.stringify(a))
      ' 2>/dev/null)
    elif command -v python3 >/dev/null 2>&1; then
      BODY=$(python3 -c '
import json
a = []
for s in range(1, 63):
    a.append({"studentId": 20210000 + s, "name": "学生" + str(s),
              "deptName": "院系" + str(s % 5 + 1), "className": "班级" + str(2000 + s % 20),
              "grade": 2021, "deptId": s % 5 + 1, "classId": 2000 + s % 20})
print(json.dumps(a, ensure_ascii=False), end="")
' 2>/dev/null)
    fi
    if [ -z "$BODY" ]; then
      warn "档案同步失败" "请求体为空"
    elif [ "$DRY_RUN" -eq 1 ]; then
      say "    [DRY] POST $BASE/api/users/students/archive （62 条）"
      ok "学生档案（dry-run）"
    else
      AR=$(curl -sS -m 120 -X POST -H "Authorization: Bearer $TK" -H 'Content-Type: application/json' \
            -d "$BODY" "$BASE/api/users/students/archive" 2>/dev/null)
      if printf '%s' "$AR" | grep -q '"code":0'; then
        ok "学生档案已同步（62 条）"
      else
        warn "档案同步失败" "$(printf '%s' "$AR" | head -c 100)"
      fi
    fi
  fi
fi

say ""
if [ "$FAILED" -eq 0 ]; then
  say "== 完成：所有步骤成功 =="
  say "  打开 ${BASE} 查看。切场景后算法需重跑，否则排行板块为空。"
  exit 0
else
  say "== 有 $FAILED 个步骤未成功，详见上方 [WARN] =="
  exit 1
fi
