#!/usr/bin/env bash
# ============================================================
# test-env.sh — 测试环境单机部署（Justin 2026-12-22 批准本机部署测试）
#
# 口径：D0020 单机起步的测试形态——PostgreSQL 16 + Redis + ClamAV +
# 应用（prod profile 真服务冷启）+ 前端三端静态服务，同机回环监听。
# 与正式生产的边界：无公网域名/证书/固定出口 IP，调度主开关保持关
# （D0020 随首客开启），备份异地未挂；正式环境选型仍待 Justin 另说。
#
# 运行目录（不入 git）：${FLEEX_TESTENV_HOME:-~/workspace/fleexspace-testenv}
#   pgdata/ 数据库数据目录   attachments/ 公告+凭证附件持久卷
#   www/{omp,oms,wms}/ 前端构建产物   app.jar / migrations/ 部署副本
#   secrets.env 本机生成密钥（chmod 600，不入 git、不回显）
#   logs/ pid/ run/ 日志与进程/套接字
# 端口（回环）：应用 18080、OMP 18081、OMS 18082、WMS 18083、
#   PG 15460（Unix socket only）、Redis 16379、ClamAV 3310（既有装配）
#
# 种子：prod 与 devseed 互斥（ProdProfileStartupValidator），故两阶段——
# 首次部署先以 dev,devseed 对测试库装载演示种子（Flyway 全链同跑），
# 停服后切 prod 冷启（validate + legacy 关 + ClamAV 强制扫描）。
# 演示账号口径见 database/seed/dev-demo-dataset.md（仅测试环境）。
#
# 用法：scripts/test-env.sh deploy|start|stop|restart|status|verify
#   deploy  构建后端 jar + 前端三端（real 模式）→ 装配运行目录 →
#           首次装种子 → prod 启动 → 健康与三端可达验证
#   start   按已部署副本启动全部服务（不重建）
#   verify  健康检查 + 三端首页 + 登录冒烟（不打印令牌/口令）
# ============================================================
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_HOME="${FLEEX_TESTENV_HOME:-$HOME/workspace/fleexspace-testenv}"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
MVN="${MVN:-$HOME/workspace/tools/apache-maven-3.9.9/bin/mvn}"
PG_HOME="${PG_HOME:-$HOME/workspace/tools/pg16.4.0}"
REDIS_BIN="${REDIS_BIN:-$HOME/workspace/tools/redis/redis-server}"
APP_PORT=18080; OMP_PORT=18081; OMS_PORT=18082; WMS_PORT=18083
PG_PORT=15460; REDIS_PORT=16379
PGDATA="$ENV_HOME/pgdata"; SOCK_DIR="$ENV_HOME/run"
export JAVA_HOME
export MAVEN_OPTS="${MAVEN_OPTS:--Djava.net.preferIPv4Stack=true -Xmx512m}"

AS_PG=()
[ "$(id -u)" = "0" ] && AS_PG=(runuser -u nobody --)

mkdir -p "$ENV_HOME"/{logs,pid,run,attachments,www}

# ---- 密钥：本机生成、600 权限、不入 git、不回显 ----
ensure_secrets() {
  local f="$ENV_HOME/secrets.env"
  if [ ! -s "$f" ]; then
    umask 077
    {
      echo "DB_PASSWORD=$(head -c 24 /dev/urandom | base64 | tr -d '/+=' | head -c 32)"
      echo "FLEEX_INTEGRATION_CREDENTIAL_KEY=$(head -c 32 /dev/urandom | base64)"
    } > "$f"
    chmod 600 "$f"
    echo "[test-env] 已生成本机密钥文件（600，不入 git）"
  fi
  # shellcheck disable=SC1090
  set -a; . "$f"; set +a
}

db_url() {
  echo "jdbc:postgresql://localhost:$PG_PORT/fleex_test?sslmode=disable&socketFactory=org.newsclub.net.unix.AFUNIXSocketFactory\$FactoryArg&socketFactoryArg=$SOCK_DIR/.s.PGSQL.$PG_PORT"
}

dbtool() {
  local m2="$HOME/.m2/repository"
  local pgjar
  pgjar="$(find "$m2/org/postgresql" -name 'postgresql-*.jar' ! -name '*sources*' | sort | tail -1)"
  DEV_PG_PORT="$PG_PORT" DEV_PG_SOCKET="$SOCK_DIR/.s.PGSQL.$PG_PORT" \
  DEV_PG_DB=fleex_test DEV_PG_PASSWORD="$DB_PASSWORD" \
    "$JAVA_HOME/bin/java" -cp "$pgjar:$m2/com/kohlschutter/junixsocket/junixsocket-common/2.10.1/junixsocket-common-2.10.1.jar:$m2/com/kohlschutter/junixsocket/junixsocket-native-common/2.10.1/junixsocket-native-common-2.10.1.jar" \
    "$REPO_ROOT/scripts/DbTool.java" "$@"
}

pg_running() {
  [ -S "$SOCK_DIR/.s.PGSQL.$PG_PORT" ] && \
    "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" status >/dev/null 2>&1
}

start_pg() {
  ensure_secrets
  if [ "$(id -u)" = "0" ]; then
    # PG 以 nobody 身份跑（initdb 拒 root）：只给路径穿越 ACL + 二进制可读，
    # 不放开 workspace 内容读权限
    chmod -R a+rX "$PG_HOME" 2>/dev/null || true
    local d
    for d in "$HOME" "$HOME/workspace" "$HOME/workspace/tools" "$ENV_HOME" "$SOCK_DIR" "$ENV_HOME/logs"; do
      setfacl -m u:nobody:--x "$d" 2>/dev/null || chmod o+x "$d"
    done
  fi
  if pg_running; then echo "[test-env] PG 已运行（socket $PG_PORT）"; return; fi
  if [ ! -s "$PGDATA/PG_VERSION" ]; then
    echo "[test-env] initdb → $PGDATA"
    rm -rf "$PGDATA"; mkdir -p "$PGDATA"
    if [ "$(id -u)" = "0" ]; then chown nobody:nogroup "$PGDATA" "$SOCK_DIR"; chmod 700 "$PGDATA"; fi
    local pwfile="$ENV_HOME/.pgpw"
    umask 077; printf '%s' "$DB_PASSWORD" > "$pwfile"; chmod 600 "$pwfile"
    [ "$(id -u)" = "0" ] && chown nobody:nogroup "$pwfile"
    "${AS_PG[@]}" "$PG_HOME/bin/initdb" -D "$PGDATA" -U postgres \
      --auth-local=scram-sha-256 --auth-host=scram-sha-256 \
      --pwfile="$pwfile" -E UTF8 >/dev/null
    rm -f "$pwfile"
  fi
  if [ "$(id -u)" = "0" ]; then
    chown nobody:nogroup "$SOCK_DIR"
    touch "$ENV_HOME/logs/postgres.log"; chown nobody:nogroup "$ENV_HOME/logs/postgres.log"
  fi
  "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" \
    -o "-p $PG_PORT -k $SOCK_DIR -c listen_addresses='' -c shared_buffers=128MB" \
    -l "$ENV_HOME/logs/postgres.log" -w start
  dbtool createdb
  echo "[test-env] PG UP（fleex_test，socket only）"
}

start_redis() {
  if [ -f "$ENV_HOME/pid/redis.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/redis.pid")" 2>/dev/null; then
    echo "[test-env] Redis 已运行（$REDIS_PORT）"; return
  fi
  "$REDIS_BIN" --port "$REDIS_PORT" --bind 127.0.0.1 --daemonize yes \
    --dir "$ENV_HOME" --dbfilename redis-test.rdb \
    --pidfile "$ENV_HOME/pid/redis.pid" --logfile "$ENV_HOME/logs/redis.log" \
    --maxmemory 128mb
  echo "[test-env] Redis UP（$REDIS_PORT；应用当前无 Redis 依赖，预留装配）"
}

CLAM_SOCK="${CLAM_HOME:-$HOME/workspace/tools/clamav}/run/clamd.sock"

start_clamav() {
  if (exec 3<>/dev/tcp/127.0.0.1/3310) 2>/dev/null; then
    exec 3>&- 3<&-
    if [ -S "$CLAM_SOCK" ]; then
      echo "[test-env] ClamAV 已运行（3310 + Unix socket）"
    else
      # D-TE-01：旧配置 clamd 无 LocalSocket，应用 Java 出站 TCP 被沙箱
      # other_tcp 拦截恒 fail-closed；重启 clamd 拾取 Unix socket 配置
      # （重启窗口内附件扫描 fail-closed，避开 QA 全量附件腿时段执行）。
      echo "[test-env] ClamAV 缺 Unix socket，重启拾取 LocalSocket 配置"
      "$REPO_ROOT/scripts/clamav-local.sh" stop || true
      sleep 2
      "$REPO_ROOT/scripts/clamav-local.sh" start
    fi
  else
    "$REPO_ROOT/scripts/clamav-local.sh" start
  fi
}

app_pid() {
  [ -f "$ENV_HOME/pid/app.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/app.pid")" 2>/dev/null \
    && cat "$ENV_HOME/pid/app.pid"
}

wait_health() {
  local label="$1"
  for _ in $(seq 1 90); do
    if curl -sf -m 3 "http://127.0.0.1:$APP_PORT/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      echo "[test-env] $label 健康 UP http://127.0.0.1:$APP_PORT/actuator/health"; return 0
    fi
    kill -0 "$(cat "$ENV_HOME/pid/app.pid")" 2>/dev/null || {
      echo "[test-env] 应用进程已退出，日志尾部：" >&2; tail -40 "$ENV_HOME/logs/app.log" >&2; return 1; }
    sleep 2
  done
  echo "[test-env] 健康检查超时，日志尾部：" >&2; tail -40 "$ENV_HOME/logs/app.log" >&2; return 1
}

# $1=profiles $2=日志文件
launch_app() {
  ensure_secrets
  DB_URL="$(db_url)" DB_USERNAME=postgres DB_PASSWORD="$DB_PASSWORD" \
  DEV_DB_URL="$(db_url)" DEV_DB_USERNAME=postgres DEV_DB_PASSWORD="$DB_PASSWORD" \
  FLEEX_INTEGRATION_CREDENTIAL_KEY="$FLEEX_INTEGRATION_CREDENTIAL_KEY" \
  FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT="$ENV_HOME/attachments" \
  FLEEX_CLAMAV_SOCKET_PATH="$CLAM_SOCK" \
  FLYWAY_LOCATIONS="filesystem:$ENV_HOME/migrations" \
  FLEEX_SEED_ENV_FILE="$ENV_HOME/seed.env" \
  PORT="$APP_PORT" \
    nohup "$JAVA_HOME/bin/java" -Xmx512m -jar "$ENV_HOME/app.jar" \
      --spring.profiles.active="$1" > "$2" 2>&1 &
  echo $! > "$ENV_HOME/pid/app.pid"
}

stop_app() {
  local pid; pid="$(app_pid || true)"
  if [ -n "${pid:-}" ]; then
    kill "$pid"
    for _ in $(seq 1 30); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    kill -9 "$pid" 2>/dev/null || true
    echo "[test-env] 应用已停（pid $pid）"
  fi
  rm -f "$ENV_HOME/pid/app.pid"
}

start_frontend() {
  local pair name port
  for pair in "omp:$OMP_PORT" "oms:$OMS_PORT" "wms:$WMS_PORT"; do
    name="${pair%%:*}"; port="${pair##*:}"
    if [ -f "$ENV_HOME/pid/$name.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/$name.pid")" 2>/dev/null; then
      echo "[test-env] $name 已运行（$port）"; continue
    fi
    nohup python3 -m http.server "$port" --bind 127.0.0.1 \
      --directory "$ENV_HOME/www/$name" > "$ENV_HOME/logs/$name.log" 2>&1 &
    echo $! > "$ENV_HOME/pid/$name.pid"
    echo "[test-env] $name UP http://127.0.0.1:$port/"
  done
}

cmd_start() {
  start_pg; start_redis; start_clamav
  if [ -n "$(app_pid || true)" ]; then
    echo "[test-env] 应用已运行（pid $(app_pid)）"
  else
    [ -s "$ENV_HOME/app.jar" ] || { echo "[test-env] 未部署（无 app.jar），先 deploy" >&2; exit 1; }
    launch_app prod "$ENV_HOME/logs/app.log"
    wait_health "应用 prod"
  fi
  start_frontend
}

cmd_stop() {
  stop_app
  local name
  for name in omp oms wms redis; do
    if [ -f "$ENV_HOME/pid/$name.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/$name.pid")" 2>/dev/null; then
      kill "$(cat "$ENV_HOME/pid/$name.pid")" 2>/dev/null || true
      echo "[test-env] $name 已停"
    fi
    rm -f "$ENV_HOME/pid/$name.pid"
  done
  if pg_running; then
    "${AS_PG[@]}" "$PG_HOME/bin/pg_ctl" -D "$PGDATA" -m fast stop
    echo "[test-env] PG 已停（数据保留 $PGDATA）"
  fi
  echo "[test-env] ClamAV 为共享装配，不随测试环境停（scripts/clamav-local.sh stop 可停）"
}

cmd_deploy() {
  if [ "${FLEEX_TESTENV_SKIP_BUILD:-}" = "1" ] && [ -s "$ENV_HOME/app.jar" ] && [ -s "$ENV_HOME/www/omp/index.html" ]; then
    echo "[test-env] 跳过构建（沿用已部署副本）"
  else
  echo "[test-env] 构建后端 jar …"
  (cd "$REPO_ROOT/backend" && "$MVN" -s /home/hatch/.m2/settings.xml \
      -Dmaven.repo.local=/home/hatch/.m2/repository \
      -pl fleex-app -am package -DskipTests -q)
  local jar
  jar="$(ls "$REPO_ROOT"/backend/fleex-app/target/fleex-app-*.jar | grep -v original | head -1)"
  cp "$jar" "$ENV_HOME/app.jar"
  rm -rf "$ENV_HOME/migrations"; cp -r "$REPO_ROOT/database/migrations" "$ENV_HOME/migrations"
  echo "[test-env] 构建前端三端（real 模式，API http://127.0.0.1:$APP_PORT）…"
  if [ ! -x "$REPO_ROOT/frontend/node_modules/.bin/tsc" ]; then
    echo "[test-env] 前端依赖未装，npm ci …"
    (cd "$REPO_ROOT/frontend" && npm ci --no-audit --no-fund)
  fi
  (cd "$REPO_ROOT/frontend" && \
    VITE_API_MODE=real VITE_API_BASE="http://127.0.0.1:$APP_PORT" npm run build)
  local name
  for name in omp oms wms; do
    rm -rf "$ENV_HOME/www/$name"
    cp -r "$REPO_ROOT/frontend/apps/$name/dist" "$ENV_HOME/www/$name"
  done
  fi
  start_pg; start_redis; start_clamav
  stop_app
  if [ ! -s "$ENV_HOME/seed.env" ] || [ ! -s "$ENV_HOME/employee.env" ]; then
    # 种子只建 OMS 客户账号；OMP/WMS 员工须在 legacy 开态自举（qa 脚本），
    # 与种子同在 dev 阶段完成，prod 阶段 legacy 硬关不再可建首个员工
    echo "[test-env] dev 阶段：装载演示种子 + 自举 OMP/WMS 演示员工…"
    launch_app "dev,devseed" "$ENV_HOME/logs/app-seed.log"
    wait_health "种子装载"
    for _ in $(seq 1 60); do [ -s "$ENV_HOME/seed.env" ] && break; sleep 2; done
    [ -s "$ENV_HOME/seed.env" ] || { echo "[test-env] 种子坐标未写出，见 app-seed.log" >&2; tail -40 "$ENV_HOME/logs/app-seed.log" >&2; exit 1; }
    sleep 5
    FLEEX_API_BASE="http://127.0.0.1:$APP_PORT"     FLEEX_SEED_ENV_FILE="$ENV_HOME/seed.env"     FLEEX_QA_EMPLOYEE_ENV_FILE="$ENV_HOME/employee.env"       node "$REPO_ROOT/qa/automation/bootstrap-employee.mjs"
    stop_app
    echo "[test-env] 种子+员工自举完成，切 prod 冷启"
  fi
  launch_app prod "$ENV_HOME/logs/app.log"
  wait_health "应用 prod 冷启"
  start_frontend
  cmd_verify
}

cmd_verify() {
  echo "[test-env] 健康：$(curl -sf -m 5 "http://127.0.0.1:$APP_PORT/actuator/health")"
  local pair name port code
  for pair in "omp:$OMP_PORT" "oms:$OMS_PORT" "wms:$WMS_PORT"; do
    name="${pair%%:*}"; port="${pair##*:}"
    code=000
    for _ in $(seq 1 15); do
      code="$(curl -s -o /dev/null -w '%{http_code}' -m 5 "http://127.0.0.1:$port/" || echo 000)"
      [ "$code" = "200" ] && break; sleep 1
    done
    echo "[test-env] $name 首页 HTTP $code http://127.0.0.1:$port/"
    [ "$code" = "200" ] || return 1
  done
  # 登录冒烟：演示种子账号（口径见 database/seed/dev-demo-dataset.md），不打印令牌
  local stage tenant_id=1
  [ -s "$ENV_HOME/seed.env" ] && tenant_id="$(sed -n 's/^TENANT_ID=//p' "$ENV_HOME/seed.env" | head -1)"
  stage="$(curl -sf -m 10 -X POST "http://127.0.0.1:$APP_PORT/api/oms/auth/login" \
    -H 'Content-Type: application/json' -H "X-Tenant-Id: ${tenant_id:-1}" \
    -d '{"account":"devcust","password":"DevCust!2345","deviceId":"dev-automation-device"}' \
    | python3 -c 'import sys,json; d=json.load(sys.stdin); print((d.get("data") or {}).get("stage","?"))')"
  echo "[test-env] OMS 演示账号登录 stage=$stage"
  [ "$stage" = "SUCCESS" ]
}

cmd_status() {
  pg_running && echo "[test-env] PG RUNNING socket=$PG_PORT" || echo "[test-env] PG STOPPED"
  echo "[test-env] 应用 pid=$(app_pid || echo -) http://127.0.0.1:$APP_PORT"
  local pair
  for pair in "omp:$OMP_PORT" "oms:$OMS_PORT" "wms:$WMS_PORT" "redis:$REDIS_PORT"; do
    echo "[test-env] ${pair%%:*} 127.0.0.1:${pair##*:}"
  done
  curl -s -m 3 "http://127.0.0.1:$APP_PORT/actuator/health" || echo "(健康检查无响应)"
  echo
}

case "${1:-}" in
  deploy) cmd_deploy ;;
  start) cmd_start ;;
  stop) cmd_stop ;;
  restart) cmd_stop; cmd_start ;;
  status) cmd_status ;;
  verify) cmd_verify ;;
  *) echo "usage: $0 deploy|start|stop|restart|status|verify" >&2; exit 2 ;;
esac
