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
# 公告附件持久卷（D0014，2026-12-13 Infra 落位）：文件体根目录默认
# $HOME/workspace/fleexspace-data/announcement-attachments（workspace 内
# 持久目录、不入 git、不在代码目录/临时层），FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT
# 可覆盖；启动时确保目录存在。水位巡检 scripts/dev-attachment-volume-check.sh；
# 备份须与数据库同窗口协调（口径见该脚本头注与 database/README-Infra进度.md）。
#
# 种子就绪语义（2026-12-09 竞态根治，QA 第 34 轮登记）：DevSeedRunner 是
# ApplicationRunner，在 Web 容器对外服务之后才执行、坐标文件在其 run()
# 末尾才写出——actuator health 会先于种子装载完成翻 UP（实测早约 3.4s，
# 冷启动/高负载下更长）。故 --seed 时 health UP 不等于种子就绪：本脚本在
# health UP 后继续等到「种子就绪条件」成立才返回成功，返回即代表坐标文件
# 已就绪可读。就绪条件（二者居一）：
#   ① 坐标文件被本轮进程写出（mtime ≥ 本轮启动时刻，排除上一轮残留文件）；
#   ② 租户已存在、Runner 整包跳过（应用日志出现「种子整包跳过」）且坐标
#      文件存在——该文件由建租户的那轮启动写出、坐标对现库仍有效。
# 等待以条件成立为退出依据（1s 轮询），上限 SEED_WAIT_TIMEOUT 秒（默认
# 120，可覆盖）；超时或进程死亡均明示失败并打印日志尾，不静默返回。
# ============================================================
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
MVN="${MVN:-$HOME/workspace/tools/apache-maven-3.9.9/bin/mvn}"
PORT="${PORT:-8080}"
PID_FILE=/tmp/fleex-dev-app.pid
LOG_FILE=/tmp/fleex-dev-app.log
# 与 DevSeedRunner 的产物路径同口径（其读 FLEEX_SEED_ENV_FILE 环境变量）
SEED_ENV_FILE="${FLEEX_SEED_ENV_FILE:-/tmp/fleex-dev-seed.env}"
SEED_WAIT_TIMEOUT="${SEED_WAIT_TIMEOUT:-120}"
export JAVA_HOME
export MAVEN_OPTS="${MAVEN_OPTS:--Djava.net.preferIPv4Stack=true}"

app_pid() {
  if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    cat "$PID_FILE"
  fi
}

# 等种子就绪（仅 --seed 调用，语义见文件头）：以条件成立为退出依据的有界
# 等待——① 坐标文件被本轮进程写出（mtime ≥ $1 本轮启动时刻）；或 ② Runner
# 整包跳过（日志含「种子整包跳过」）且坐标文件存在。进程死亡立即失败；
# 超过 SEED_WAIT_TIMEOUT 秒未就绪，明示失败并打印日志尾，返回非零。
wait_seed_ready() {
  local launch_epoch="$1" waited=0 mtime
  echo "[dev-up] 等待种子装载完成（坐标文件 $SEED_ENV_FILE，上限 ${SEED_WAIT_TIMEOUT}s）…"
  while [ "$waited" -lt "$SEED_WAIT_TIMEOUT" ]; do
    if [ -f "$SEED_ENV_FILE" ]; then
      mtime="$(stat -c %Y "$SEED_ENV_FILE" 2>/dev/null || echo 0)"
      if [ "$mtime" -ge "$launch_epoch" ]; then
        echo "[dev-up] 种子就绪（本轮装载写出坐标文件）"
        return 0
      fi
      if grep -q '种子整包跳过' "$LOG_FILE" 2>/dev/null; then
        echo "[dev-up] 种子就绪（租户已存在、Runner 整包跳过，沿用既有坐标文件）"
        return 0
      fi
    fi
    if ! kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
      echo "[dev-up] 等待种子期间进程已退出，日志尾部：" >&2
      tail -30 "$LOG_FILE" >&2
      return 1
    fi
    sleep 1
    waited=$((waited + 1))
  done
  echo "[dev-up] 种子就绪等待超时（${SEED_WAIT_TIMEOUT}s）：坐标文件未被本轮写出且日志无整包跳过行，日志尾部：" >&2
  tail -30 "$LOG_FILE" >&2
  return 1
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
  # 种子就绪判定以本轮启动时刻为界（见文件头「种子就绪语义」）：在此之前
  # 记录时刻，本轮 Runner 写出的坐标文件 mtime 必不早于它。
  local launch_epoch
  launch_epoch="$(date +%s)"
  local attachment_root="${FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT:-$HOME/workspace/fleexspace-data/announcement-attachments}"
  mkdir -p "$attachment_root"
  echo "[dev-up] 公告附件持久卷：$attachment_root"
  FLYWAY_LOCATIONS="filesystem:$REPO_ROOT/database/migrations" \
  FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT="$attachment_root" \
  PORT="$PORT" \
    nohup "$JAVA_HOME/bin/java" -jar "$jar" \
      --spring.profiles.active="dev$seed_profile" \
      > "$LOG_FILE" 2>&1 &
  echo $! > "$PID_FILE"
  echo "[dev-up] 等待健康检查 …"
  for _ in $(seq 1 90); do
    if curl -sf "http://localhost:$PORT/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      echo "[dev-up] UP http://localhost:$PORT （日志 $LOG_FILE）"
      if [ -n "$seed_profile" ]; then
        wait_seed_ready "$launch_epoch" || exit 1
        echo "[dev-up] 种子坐标："; cat "$SEED_ENV_FILE"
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
