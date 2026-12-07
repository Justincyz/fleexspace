#!/usr/bin/env bash
# ============================================================
# dev-db.sh — 联调 dev 数据库（本机 PG 16.4）启停管理（联调轮 2026-12-07）
#
# 用 zonky embedded 16.4.0 的 PG 二进制起一个独立实例（不依赖系统 PG / Docker）：
#   端口 15457（与测试端口 15439/15441/15443/15445/15447 错开）、socket 在 /tmp、
#   仅 socket 连接（listen_addresses=''）、数据目录 /tmp/fleex-dev-pgdata、库 fleex_dev。
# 二进制来源：本地 Maven 仓库的 zonky binaries jar（自动解压，幂等）。
# 本沙箱以 root 运行时 initdb 拒绝执行，脚本自动改以 nobody 身份跑（runuser）。
#
# 用法：
#   scripts/dev-db.sh start    # 解压二进制（首次）+ initdb（首次）+ 启动 + 建库
#   scripts/dev-db.sh stop
#   scripts/dev-db.sh status
#   scripts/dev-db.sh reset    # 停服 + 删数据目录 + 重新 initdb/启动/建库（种子重装用）
# 环境变量可覆盖：DEV_PG_PORT / DEV_PGDATA / DEV_PG_HOME / DEV_PG_DB / M2_REPO / JAVA_HOME
# ============================================================
set -euo pipefail

PG_PORT="${DEV_PG_PORT:-15457}"
PGDATA="${DEV_PGDATA:-/tmp/fleex-dev-pgdata}"
PG_HOME="${DEV_PG_HOME:-/tmp/fleex-pg16}"
PG_DB="${DEV_PG_DB:-fleex_dev}"
M2_REPO="${M2_REPO:-$HOME/.m2/repository}"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
BIN_JAR="$M2_REPO/io/zonky/test/postgres/embedded-postgres-binaries-linux-amd64/16.4.0/embedded-postgres-binaries-linux-amd64-16.4.0.jar"
export DEV_PG_PORT="$PG_PORT" DEV_PG_DB="$PG_DB" DEV_PG_SOCKET="/tmp/.s.PGSQL.$PG_PORT"

AS_PG=()
if [ "$(id -u)" = "0" ]; then
  AS_PG=(runuser -u nobody --)
fi

ensure_binaries() {
  if [ -x "$PG_HOME/bin/postgres" ]; then
    return
  fi
  echo "[dev-db] 解压 PG 16.4.0 二进制 → $PG_HOME"
  local tmp
  tmp="$(mktemp -d)"
  (cd "$tmp" && unzip -o -q "$BIN_JAR" && tar -xJf postgres-linux-x86_64.txz -C "$tmp")
  mkdir -p "$PG_HOME"
  cp -r "$tmp/bin" "$tmp/lib" "$tmp/share" "$PG_HOME/"
  chmod -R a+rX "$PG_HOME"
  rm -rf "$tmp"
}

jdbc_cp() {
  local pgjar
  pgjar="$(find "$M2_REPO/org/postgresql" -name 'postgresql-*.jar' ! -name '*sources*' | sort | tail -1)"
  echo "$pgjar:$M2_REPO/com/kohlschutter/junixsocket/junixsocket-common/2.10.1/junixsocket-common-2.10.1.jar:$M2_REPO/com/kohlschutter/junixsocket/junixsocket-native-common/2.10.1/junixsocket-native-common-2.10.1.jar"
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

dbtool() {
  "$JAVA_HOME/bin/java" -cp "$(jdbc_cp)" "$SCRIPT_DIR/DbTool.java" "$@"
}

is_running() {
  [ -S "/tmp/.s.PGSQL.$PG_PORT" ] && "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" status >/dev/null 2>&1
}

cmd_start() {
  ensure_binaries
  if is_running; then
    echo "[dev-db] 已在运行（port $PG_PORT, data $PGDATA）"
  else
    if [ ! -s "$PGDATA/PG_VERSION" ]; then
      echo "[dev-db] initdb → $PGDATA"
      rm -rf "$PGDATA"
      mkdir -p "$PGDATA"
      if [ "$(id -u)" = "0" ]; then chown nobody:nogroup "$PGDATA"; chmod 700 "$PGDATA"; fi
      "${AS_PG[@]}" "$PG_HOME/bin/initdb" -D "$PGDATA" -U postgres --auth=trust -E UTF8 >/dev/null
    fi
    echo "[dev-db] 启动 PG（port $PG_PORT）"
    "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" \
      -o "-p $PG_PORT -k /tmp -c listen_addresses=''" \
      -l /tmp/fleex-dev-pg.log -w start
  fi
  dbtool createdb
}

cmd_stop() {
  if is_running; then
    "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" -m fast stop
    echo "[dev-db] 已停止"
  else
    echo "[dev-db] 未运行"
  fi
}

cmd_status() {
  if is_running; then
    echo "[dev-db] RUNNING port=$PG_PORT data=$PGDATA db=$PG_DB"
    dbtool sql "SELECT count(*) AS tables_in_public FROM information_schema.tables WHERE table_schema='public'"
  else
    echo "[dev-db] STOPPED"
  fi
}

case "${1:-}" in
  start) cmd_start ;;
  stop) cmd_stop ;;
  status) cmd_status ;;
  reset)
    cmd_stop || true
    rm -rf "$PGDATA"
    cmd_start
    ;;
  *)
    echo "usage: $0 start|stop|status|reset" >&2
    exit 2
    ;;
esac
