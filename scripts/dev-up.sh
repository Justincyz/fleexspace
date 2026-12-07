#!/usr/bin/env bash
# ============================================================
# dev-up.sh — 联调后端服务启动（联调轮 2026-12-07）
#
# 固定口径：端口 8080、profile=dev（Flyway 跑 database/migrations 全链后启动）、
# 数据源 = dev-db.sh 的本机 PG（15457 / fleex_dev，Unix socket）。
# 用法：
#   scripts/dev-up.sh           # 确保 DB 在跑 → 构建 → 后台启动 → 等健康检查 UP
#   scripts/dev-up.sh --seed    # 同上，并激活 devseed profile 装载演示种子
#   scripts/dev-up.sh --stop    # 停服务
#   scripts/dev-up.sh --restart [--seed]
# 日志 /tmp/fleex-dev-app.log，PID /tmp/fleex-dev-app.pid，种子坐标 /tmp/fleex-dev-seed.env
# 环境变量可覆盖：JAVA_HOME / MVN / PORT（默认 8080，与 application.yml 一致）
# ============================================================
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
MVN="${MVN:-$HOME/workspace/tools/apache-maven-3.9.9/bin/mvn}"
PORT="${PORT:-8080}"
PID_FILE=/tmp/fleex-dev-app.pid
LOG_FILE=/tmp/fleex-dev-app.log
export JAVA_HOME
export MAVEN_OPTS="${MAVEN_OPTS:--Djava.net.preferIPv4Stack=true}"

app_pid() {
  if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    cat "$PID_FILE"
  fi
}

cmd_stop() {
  local pid
  pid="$(app_pid || true)"
  if [ -n "${pid:-}" ]; then
    kill "$pid"
    for _ in $(seq 1 30); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 1
    done
    kill -9 "$pid" 2>/dev/null || true
    echo "[dev-up] 服务已停（pid $pid）"
  else
    echo "[dev-up] 服务未运行"
  fi
  rm -f "$PID_FILE"
}

cmd_start() {
  local seed_profile=""
  if [ "${1:-}" = "--seed" ]; then
    seed_profile=",devseed"
  fi
  if [ -n "$(app_pid || true)" ]; then
    echo "[dev-up] 服务已在运行（pid $(app_pid)），先 --stop 或 --restart"
    exit 1
  fi
  "$REPO_ROOT/scripts/dev-db.sh" start
  echo "[dev-up] 构建 fleex-app …"
  (cd "$REPO_ROOT/backend" && "$MVN" -s /home/hatch/.m2/settings.xml \
      -Dmaven.repo.local=/home/hatch/.m2/repository \
      -pl fleex-app -am package -DskipTests -q)
  local jar
  jar="$(ls "$REPO_ROOT"/backend/fleex-app/target/fleex-app-*.jar | grep -v original | head -1)"
  echo "[dev-up] 启动 $jar（profile=dev$seed_profile, port=$PORT）"
  FLYWAY_LOCATIONS="filesystem:$REPO_ROOT/database/migrations" \
  PORT="$PORT" \
    nohup "$JAVA_HOME/bin/java" -jar "$jar" \
      --spring.profiles.active="dev$seed_profile" \
      > "$LOG_FILE" 2>&1 &
  echo $! > "$PID_FILE"
  echo "[dev-up] 等待健康检查 …"
  for _ in $(seq 1 90); do
    if curl -sf "http://localhost:$PORT/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      echo "[dev-up] UP http://localhost:$PORT （日志 $LOG_FILE）"
      if [ -n "$seed_profile" ] && [ -f /tmp/fleex-dev-seed.env ]; then
        echo "[dev-up] 种子坐标："; cat /tmp/fleex-dev-seed.env
      fi
      return 0
    fi
    if ! kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
      echo "[dev-up] 进程已退出，日志尾部：" >&2
      tail -30 "$LOG_FILE" >&2
      exit 1
    fi
    sleep 2
  done
  echo "[dev-up] 健康检查超时，日志尾部：" >&2
  tail -30 "$LOG_FILE" >&2
  exit 1
}

case "${1:-}" in
  --stop) cmd_stop ;;
  --restart) cmd_stop; cmd_start "${2:-}" ;;
  --seed|"") cmd_start "${1:-}" ;;
  *)
    echo "usage: $0 [--seed|--stop|--restart [--seed]]" >&2
    exit 2
    ;;
esac
