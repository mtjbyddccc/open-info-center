#!/usr/bin/env bash
# =====================================================================
# 本地开发环境一键脚本
#
#   ./scripts/dev.sh start    启动（后台，日志 .local/dev.log）
#   ./scripts/dev.sh stop     停止
#   ./scripts/dev.sh restart  重启
#   ./scripts/dev.sh status   查看运行状态
#   ./scripts/dev.sh logs     跟踪日志
#   ./scripts/dev.sh check    只做环境体检，不启动
#
# 脚本负责：
#   1. 修正 JAVA_HOME（本机常被指成 JDK 的 bin 目录，导致 Maven 拒绝启动）
#   2. 注入 .local/env.sh 里的环境变量（口令不落命令行、不进仓库）
#   3. 校验 JDK 21 / 环境变量齐备 / 端口占用
# =====================================================================
set -euo pipefail

SERVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SERVER_DIR"

PROFILE="${INFOCENTER_PROFILE:-local}"
PORT="${INFOCENTER_PORT:-8080}"
LOG_FILE="$SERVER_DIR/.local/dev.log"
PID_FILE="$SERVER_DIR/.local/dev.pid"
ENV_FILE="$SERVER_DIR/.local/env.sh"
MIN_JDK_MAJOR=21

info()  { printf '\033[36m[dev]\033[0m %s\n' "$*"; }
ok()    { printf '\033[32m[dev]\033[0m %s\n' "$*"; }
warn()  { printf '\033[33m[dev]\033[0m %s\n' "$*"; }
fail()  { printf '\033[31m[dev]\033[0m %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------------
# 1. JDK 定位与校验
# ---------------------------------------------------------------------
detect_java_home() {
  # 已是合法的 JDK 根目录？直接用
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/javac" ]]; then
    echo "$JAVA_HOME"; return
  fi
  # JAVA_HOME 被误设成 .../bin 或 .../jre —— 纠正为上一级
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" && -x "${JAVA_HOME}/bin/javac" ]]; then
    echo "$JAVA_HOME"; return
  fi
  # 常见安装位置
  for candidate in "/e/JDK21" "/c/Program Files/Java/jdk-21" "/c/Program Files/Eclipse Adoptium/jdk-21" "/usr/lib/jvm/java-21"; do
    if [[ -x "$candidate/bin/javac" ]]; then echo "$candidate"; return; fi
  done
  # 兜底：从 PATH 上的 java 反推
  local javacmd; javacmd="$(command -v java 2>/dev/null || true)"
  if [[ -n "$javacmd" ]]; then
    local real; real="$(readlink -f "$javacmd" 2>/dev/null || echo "$javacmd")"
    echo "$(dirname "$(dirname "$real")")"; return
  fi
  echo ""
}

JAVA_HOME_RESOLVED="$(detect_java_home)"
if [[ -z "$JAVA_HOME_RESOLVED" ]]; then
  fail "未找到 JDK。请安装 JDK ${MIN_JDK_MAJOR} 或设置 JAVA_HOME 后重试。"
fi
export JAVA_HOME="$JAVA_HOME_RESOLVED"

if [[ ! -x "$JAVA_HOME/bin/javac" ]]; then
  fail "JAVA_HOME 指向的目录不是 JDK 根目录：$JAVA_HOME（应含 bin/javac）"
fi

JAVA_VERSION="$("$JAVA_HOME/bin/java" -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+).*/\1/')"
if [[ -z "$JAVA_VERSION" || "$JAVA_VERSION" -lt "$MIN_JDK_MAJOR" ]]; then
  fail "JDK 版本过低：$JAVA_VERSION（需要 ≥ ${MIN_JDK_MAJOR}），当前 JAVA_HOME=$JAVA_HOME"
fi
ok "JDK $JAVA_VERSION  ($JAVA_HOME)"

# ---------------------------------------------------------------------
# 2. 注入环境变量
# ---------------------------------------------------------------------
load_env() {
  if [[ ! -f "$ENV_FILE" ]]; then
    warn "未找到 $ENV_FILE"
    warn "请执行： cp .env.example .local/env.sh  然后填入口令与密钥"
    return 1
  fi
  # shellcheck disable=SC1090
  set -a; source "$ENV_FILE"; set +a
  ok "已加载 $ENV_FILE"
  return 0
}

check_required_env() {
  local missing=()
  [[ -n "${INFOCENTER_DB_PASSWORD:-}" ]] || missing+=("INFOCENTER_DB_PASSWORD")
  [[ -n "${INFOCENTER_JWT_SECRET:-}" ]]  || missing+=("INFOCENTER_JWT_SECRET")
  [[ -n "${INFOCENTER_CREDENTIAL_KEY:-}" ]] || missing+=("INFOCENTER_CREDENTIAL_KEY")
  if (( ${#missing[@]} > 0 )); then
    fail "缺少必需的环境变量：${missing[*]}（请写入 .local/env.sh）"
  fi
  ok "必需环境变量齐备"
}

# ---------------------------------------------------------------------
# 3. 端口
# ---------------------------------------------------------------------
port_pid() {
  netstat -ano 2>/dev/null | grep -E "[:.]$1[[:space:]].*LISTENING" | awk '{print $NF}' | head -1
}

port_busy() {
  local pid; pid="$(port_pid "$1")"
  [[ -n "$pid" ]]
}

# ---------------------------------------------------------------------
# 4. 命令实现
# ---------------------------------------------------------------------
do_check() {
  load_env || true
  check_required_env
  if port_busy "$PORT"; then
    warn "端口 $PORT 已被占用（PID $(port_pid "$PORT")），启动前请先 stop"
  else
    ok "端口 $PORT 空闲"
  fi
  ok "环境体检通过（profile=$PROFILE）"
}

do_start() {
  load_env || fail "缺少 .local/env.sh，无法启动"
  check_required_env
  mkdir -p "$(dirname "$LOG_FILE")"

  if port_busy "$PORT"; then
    local pid; pid="$(port_pid "$PORT")"
    warn "端口 $PORT 已被占用（PID $pid），先执行 ./scripts/dev.sh stop"
    exit 1
  fi

  info "启动中（profile=$PROFILE，日志 $LOG_FILE）…"
  MAVEN_OPTS="-Dfile.encoding=UTF-8" \
    nohup ./mvnw spring-boot:run \
      -Dspring-boot.run.profiles="$PROFILE" \
      >>"$LOG_FILE" 2>&1 &
  echo $! > "$PID_FILE"
  ok "已拉起（PID $(cat "$PID_FILE")），跟踪日志： ./scripts/dev.sh logs"
}

do_stop() {
  local pid=""
  if [[ -f "$PID_FILE" ]]; then pid="$(cat "$PID_FILE")"; fi
  local busy_pid; busy_pid="$(port_pid "$PORT")"
  if [[ -n "$busy_pid" ]]; then pid="$busy_pid"; fi

  if [[ -z "$pid" ]]; then
    ok "服务未在运行"
    return
  fi
  info "停止 PID $pid …"
  taskkill //F //PID "$pid" >/dev/null 2>&1 || kill -9 "$pid" 2>/dev/null || true
  rm -f "$PID_FILE"
  ok "已停止"
}

do_status() {
  if port_busy "$PORT"; then
    ok "运行中（PID $(port_pid "$PORT")），端口 $PORT"
  else
    warn "未运行"
  fi
}

do_logs() {
  [[ -f "$LOG_FILE" ]] || fail "暂无日志：$LOG_FILE"
  tail -f "$LOG_FILE"
}

case "${1:-start}" in
  start)   do_start ;;
  stop)    do_stop ;;
  restart) do_stop; sleep 2; do_start ;;
  status)  do_status ;;
  logs)    do_logs ;;
  check)   do_check ;;
  *)       fail "未知命令：$1（可用：start|stop|restart|status|logs|check）" ;;
esac
