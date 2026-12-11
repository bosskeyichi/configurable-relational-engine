#!/usr/bin/env bash
# ============================================================
# 个人关系智能引擎 · 测试环境定位脚本（T6 / qa）
# 用法： source scripts/api-smoke/env.sh
# 说明： 本文件是「工具链定值的唯一来源」，所有测试脚本必须 source 它，
#        禁止在别处硬编码 JDK / Maven / BASE_URL。
#        定值依据：项目负责人 2026-11-23 实测确认（项目负责人已同意方案）。
# ============================================================

# ---------- 1. JDK：强制 17，禁用 shell 默认的 23 ----------
# Windows 路径用反斜杠（MSYS 下实测通过）
export JAVA_HOME='$JAVA_HOME'
export PATH="$JAVA_HOME/bin:$PATH"

# ---------- 2. Maven：使用 wrapper 缓存里的 3.8.7 发行版 ----------
# 【实测坑·必读】必须写成「完整绝对路径 + mvn.cmd + 显式 JDK17」三件套，缺一不可。
#   ① PATH 里**没有** mvn：项目负责人实测 command -v mvn 与 command -v mvn.cmd 均为空，
#      只把 mvn 改成 mvn.cmd 仍然「command not found」→ 必须给完整绝对路径。
#   ② 必须带 .cmd 扩展名：无扩展名的 /c/.../bin/mvn 直接跑也行，但在
#      「重定向到文件 / 子 shell」时 MSYS 会把 /c/Users/... 错转成 \c\Users\...，
#      导致 m2.conf FileNotFoundException、exit=100。
#   ③ 必须显式 JAVA_HOME=JDK17：shell 默认 java 是 23，项目 pom 锁 17，否则编译失败。
#   验证命令（实测输出 Maven 3.8.7 + Java 17.0.17）：
#     MVN='<下面这个路径>'; JAVA_HOME='$JAVA_HOME' "$MVN" -version
export MVN='~/.m2/wrapper/dists/apache-maven-3.8.7-bin/1ktonn2lleg549uah6ngl1r74r/apache-maven-3.8.7/bin/mvn.cmd'
# 国内镜像（阿里云），优先级：项目内 settings > 用户 ~/.m2/settings.xml
export MAVEN_SETTINGS_ALIYUN='backend/maven-settings-aliyun.xml'

# ---------- 3. 被测系统入口 ----------
export BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"                             # 统一走 api-gateway
export BASE_URL_GW="${BASE_URL_GW:-http://127.0.0.1:8080}"
export BASE_URL_DIRECT_AUTH="${BASE_URL_DIRECT_AUTH:-http://127.0.0.1:8081}"    # 绕过网关直连（排障用）
export BASE_URL_DIRECT_USER="${BASE_URL_DIRECT_USER:-http://127.0.0.1:8082}"
export OLLAMA_URL="${OLLAMA_URL:-http://127.0.0.1:11434}"

# ---------- 4. 演示账号（deploy/db/04-demo-user.sql 约定） ----------
# 口令不写在这个文件里：AGENTS.md 第 4 条要求口令只从环境变量注入，
# 源码、配置默认值、日志、文档示例都不得出现取值。
#
# 这里曾经写死演示口令，于是所有 source 了本文件的脚本（审计、部署体检、
# 边缘链路验证）都把它们逐个复制了一份默认值——13 个脚本因此带明文口令。
# 改成只从环境变量读，缺了就由调用方显式报错（见 smoke_require_demo_pwd），
# 而不是用一个「大家都以为只是本地默认」的取值悄悄兜住。
export ACC_STUDENT="${ACC_STUDENT:-20210001}"
export ACC_TEACHER="${ACC_TEACHER:-}"
export ACC_COUNSELOR="${ACC_COUNSELOR:-}"
export ACC_ADMIN="${ACC_ADMIN:-}"

# 每业务场景一个普通演示账号（校园学生 / 企业员工 / 医院医护）+ 管理员。
# 口令变量各自独立：DEMO_PWD_CAMPUS / DEMO_PWD_ENTERPRISE / DEMO_PWD_HOSPITAL /
# DEMO_PWD_ADMIN。取值只从环境变量注入，本文件不写任何口令。
export ACC_EMPLOYEE="${ACC_EMPLOYEE:-1001}"
export ACC_DOCTOR="${ACC_DOCTOR:-7001}"
export DEMO_PWD_CAMPUS="${DEMO_PWD_CAMPUS:-}"
export DEMO_PWD_ENTERPRISE="${DEMO_PWD_ENTERPRISE:-}"
export DEMO_PWD_HOSPITAL="${DEMO_PWD_HOSPITAL:-}"
export DEMO_PWD_ADMIN="${DEMO_PWD_ADMIN:-}"

# ---------- 5. 网络策略（国内镜像，项目负责人强制要求） ----------
export NPM_REGISTRY='https://registry.npmmirror.com'
export PIP_INDEX='https://pypi.tuna.tsinghua.edu.cn/simple'

# ---------- 6. 超时与结果目录 ----------
export CURL_TIMEOUT="${CURL_TIMEOUT:-10}"
export RESULT_DIR="${RESULT_DIR:-scripts/api-smoke/.out}"

# 演示口令自检：需要登录的脚本开工前调用。
# 缺变量时给出可执行的下一步，而不是让 curl 拿着空串去换一个 20006「账号或密码错误」——
# 那个报错指向的是账号问题，会把人引到错误方向。
# 按场景取口令：scene 取 campus / enterprise / hospital / admin。
# 旧脚本仍传 DEMO_PWD 时作为兜底，避免一次性改坏所有调用点。
smoke_scene_pwd() {
  local scene="$1"
  case "$scene" in
    campus) echo "${DEMO_PWD_CAMPUS:-${DEMO_PWD:-}}" ;;
    enterprise) echo "${DEMO_PWD_ENTERPRISE:-${DEMO_PWD:-}}" ;;
    hospital) echo "${DEMO_PWD_HOSPITAL:-${DEMO_PWD:-}}" ;;
    admin) echo "${DEMO_PWD_ADMIN:-${DEMO_PWD:-}}" ;;
    *) echo "${DEMO_PWD:-}" ;;
  esac
}

smoke_require_demo_pwd() {
  local scene="${1:-campus}"
  if [ -z "$(smoke_scene_pwd "$scene")" ]; then
    echo "  [FATAL] 缺少 DEMO_PWD（$scene 场景）：演示口令只从环境变量注入。" >&2
    echo "          校园/企业/医院/管理员分别用 DEMO_PWD_CAMPUS /" >&2
    echo "          DEMO_PWD_ENTERPRISE / DEMO_PWD_HOSPITAL / DEMO_PWD_ADMIN；用法：" >&2
    echo "          DEMO_PWD_CAMPUS=<演示口令> bash <脚本路径>" >&2
    return 1
  fi
  return 0
}

# 工具链自检：任何测试脚本开工前调用，定位失败立即报错而不是让后续步骤"假失败"
smoke_toolchain_check() {
  local rc=0
  if [ ! -x "$MVN" ]; then
    echo "  [FATAL] 找不到 Maven: $MVN" >&2; rc=1
  fi
  case "$(java -version 2>&1 | head -1)" in
    *17*) : ;;
    *) echo "  [FATAL] JDK 不是 17，当前: $(java -version 2>&1 | head -1)" >&2; rc=1 ;;
  esac
  return $rc
}

smoke_env_report() {
  echo "== 测试环境 =="
  echo "  JAVA_HOME    : $JAVA_HOME"
  echo "  java -version: $(java -version 2>&1 | head -1)"
  echo "  MVN          : $MVN"
  echo "  BASE_URL     : $BASE_URL"
  echo "  学生账号     : $ACC_STUDENT"
  mkdir -p "$RESULT_DIR"
}