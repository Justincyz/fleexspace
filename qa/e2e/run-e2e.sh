#!/usr/bin/env bash
# ============================================================
# run-e2e.sh — 浏览器 E2E 套件一条命令全量运行（B10 前置基建，2026-12-08）
#
# 做什么（默认全量模式）：
#   1) E2E 专用 PG（dev-db.sh 环境覆盖：端口 15461 / 库 fleex_e2e /
#      数据目录 /tmp/fleex-e2e-pgdata）reset 重建——与 dev 15457、
#      API 套件全量模式的共享 dev 库完全隔离。
#   2) 构建后端 jar，自管进程启动（独立 PID/日志，不经 dev-up.sh 的
#      固定 PID 文件）：profile=dev,devseed，端口 18082，种子坐标写
#      .runtime/seed.env（FLEEX_SEED_ENV_FILE 覆盖，不碰 /tmp 共享坐标）。
#   3) 员工自举：复用 qa/automation/bootstrap-employee.mjs（环境变量
#      指向本栈），凭据写 .runtime/employee.env。
#   4) 严格模式重启（FLEEX_SECURITY_LEGACY_HEADER_MODE=false）+ 无令牌
#      401 探针——套件只在严格口径下跑，与 run-all.sh 同纪律。
#   5) 三端前端以 real 模式构建（VITE_API_MODE=real、VITE_API_BASE=''
#      同源相对基址、VITE_TENANT_ID / VITE_CUSTOMER_ID /
#      VITE_WAREHOUSE_ID 取种子坐标——后两者是前端既有联调期数值
#      ID 上下文，缺失时 OMS 出库可选产品等 real 页恒空集），产物经 server/serve.mjs
#      静态托管（OMP 5183 / OMS 5184 / WMS 5185），/api 由站点同源代理
#      转发后端（后端无 CORS 配置，浏览器零跨域；纯基建，不动产品）。
#   6) 跑 Playwright 浏览器套件（tests/）→ HTML 报告 playwright-report/。
#   7) 停本栈全部进程（KEEP_STACK=1 时保留，事后 ./run-e2e.sh --stop 清理）。
#
# 模式：
#   ./run-e2e.sh                全量（含本栈生命周期）
#   SKIP_STACK=1 ./run-e2e.sh   跳过栈启停，打已在跑的 E2E 栈
#   KEEP_STACK=1 ./run-e2e.sh   全量但跑完不停栈（调试用）
#   ./run-e2e.sh --stop         停本栈（后端 + 三站点 + 专用 PG）
#
# 前置：Node ≥ 20、JDK/Maven 环境与 scripts/dev-up.sh 一致。
# 浏览器：默认 Playwright 自带 Chromium（首次自动 npx playwright install
# chromium 下载）；FLEEX_E2E_CHROMIUM 可显式指定其他可执行文件。
# 注意：本机 /opt/meta-chromium/chrome 是 Muse 浏览器定制构建，启动时
# 要求其自身域策略（实测报错 "Hatch WebGL domain policy is required"），
# 不能被 Playwright 通用启动参数驱动，勿自动选用。
# ============================================================
set -uo pipefail

E2E_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$E2E_DIR/../.." && pwd)"
RUNTIME="$E2E_DIR/.runtime"
mkdir -p "$RUNTIME"

JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
MVN="${MVN:-$HOME/workspace/tools/apache-maven-3.9.9/bin/mvn}"
export JAVA_HOME
export MAVEN_OPTS="${MAVEN_OPTS:--Djava.net.preferIPv4Stack=true}"

BACKEND_PORT="${E2E_BACKEND_PORT:-18082}"
PG_PORT="${E2E_PG_PORT:-15461}"
PG_DB="${E2E_PG_DB:-fleex_e2e}"
PGDATA="${E2E_PGDATA:-/tmp/fleex-e2e-pgdata}"
OMP_PORT="${E2E_OMP_PORT:-5183}"
OMS_PORT="${E2E_OMS_PORT:-5184}"
WMS_PORT="${E2E_WMS_PORT:-5185}"
BACKEND_BASE="http://localhost:$BACKEND_PORT"
SEED_ENV="$RUNTIME/seed.env"
EMP_ENV="$RUNTIME/employee.env"
BACKEND_PID="$RUNTIME/backend.pid"
BACKEND_LOG="$RUNTIME/backend.log"

export DEV_PG_PORT="$PG_PORT" DEV_PGDATA="$PGDATA" DEV_PG_DB="$PG_DB"
export FLEEX_SEED_ENV_FILE="$SEED_ENV"
export FLEEX_QA_EMPLOYEE_ENV_FILE="$EMP_ENV"
export E2E_BACKEND_BASE="$BACKEND_BASE"
export E2E_OMP_BASE="http://localhost:$OMP_PORT"
export E2E_OMS_BASE="http://localhost:$OMS_PORT"
export E2E_WMS_BASE="http://localhost:$WMS_PORT"

kill_pidfile() {
  local f="$1"
  if [ -f "$f" ]; then
    local pid
    pid="$(cat "$f")"
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      for _ in $(seq 1 15); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
      kill -9 "$pid" 2>/dev/null || true
    fi
    rm -f "$f"
  fi
}

stop_stack() {
  kill_pidfile "$RUNTIME/web-omp.pid"
  kill_pidfile "$RUNTIME/web-oms.pid"
  kill_pidfile "$RUNTIME/web-wms.pid"
  kill_pidfile "$BACKEND_PID"
  "$REPO_ROOT/scripts/dev-db.sh" stop >/dev/null 2>&1 || true
}

if [ "${1:-}" = "--stop" ]; then
  stop_stack
  echo "[e2e] 本栈已停（PG 数据目录 $PGDATA 保留）"
  exit 0
fi

wait_health() {
  for _ in $(seq 1 90); do
    if curl -sf "$BACKEND_BASE/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    if [ -f "$BACKEND_PID" ] && ! kill -0 "$(cat "$BACKEND_PID")" 2>/dev/null; then
      echo "[e2e] 后端进程已退出，日志尾部：" >&2
      tail -30 "$BACKEND_LOG" >&2
      return 1
    fi
    sleep 2
  done
  echo "[e2e] 后端健康检查超时，日志尾部：" >&2
  tail -30 "$BACKEND_LOG" >&2
  return 1
}

start_backend() {
  local jar
  jar="$(ls "$REPO_ROOT"/backend/fleex-app/target/fleex-app-*.jar | grep -v original | head -1)"
  echo "[e2e] 启动后端 $jar（port=$BACKEND_PORT, legacy=${FLEEX_SECURITY_LEGACY_HEADER_MODE:-true(dev默认)}）"
  DEV_DB_URL="jdbc:postgresql://localhost:$PG_PORT/$PG_DB?sslmode=disable&socketFactory=org.newsclub.net.unix.AFUNIXSocketFactory\$FactoryArg&socketFactoryArg=/tmp/.s.PGSQL.$PG_PORT" \
  FLYWAY_LOCATIONS="filesystem:$REPO_ROOT/database/migrations" \
  PORT="$BACKEND_PORT" \
  FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav \
  FLEEX_SHOPIFY_CLIENT_SECRET=fleex-qa-shopify-webhook-secret \
    nohup "$JAVA_HOME/bin/java" -Djava.net.preferIPv4Stack=true -jar "$jar" \
      --spring.profiles.active="dev,devseed" \
      > "$BACKEND_LOG" 2>&1 &
  echo $! > "$BACKEND_PID"
  wait_health
}

wait_seed() {
  # 健康检查 UP 早于 ApplicationRunner（DevSeedRunner）完成：种子坐标文件
  # 在种子装载末尾才写出，须等文件落地再进员工自举，否则竞态误报缺文件。
  for _ in $(seq 1 60); do
    if [ -f "$SEED_ENV" ] && grep -q '^TENANT_ID=' "$SEED_ENV"; then
      return 0
    fi
    if [ -f "$BACKEND_PID" ] && ! kill -0 "$(cat "$BACKEND_PID")" 2>/dev/null; then
      echo "[e2e] 后端在种子装载期退出，日志尾部：" >&2
      tail -30 "$BACKEND_LOG" >&2
      return 1
    fi
    sleep 2
  done
  echo "[e2e] 种子坐标文件未落地（$SEED_ENV），日志尾部：" >&2
  tail -30 "$BACKEND_LOG" >&2
  return 1
}

start_web() {
  local app="$1" port="$2"
  local dist="$REPO_ROOT/frontend/apps/$app/dist"
  nohup node "$E2E_DIR/server/serve.mjs" --dir "$dist" --port "$port" --backend "$BACKEND_BASE" \
    > "$RUNTIME/web-$app.log" 2>&1 &
  echo $! > "$RUNTIME/web-$app.pid"
  for _ in $(seq 1 30); do
    if curl -sf "http://localhost:$port/" >/dev/null 2>&1; then
      echo "[e2e] $app 站点就绪 http://localhost:$port"
      return 0
    fi
    sleep 1
  done
  echo "[e2e] $app 站点启动超时，日志：" >&2
  cat "$RUNTIME/web-$app.log" >&2
  return 1
}

FAIL=0

if [ ! -d "$E2E_DIR/node_modules" ]; then
  echo "== npm install（qa/e2e 首次） =="
  (cd "$E2E_DIR" && npm install --no-audit --no-fund) || exit 2
fi

# 浏览器内核选择（见文件头）：显式指定优先，否则 Playwright 自带 Chromium
if [ -z "${FLEEX_E2E_CHROMIUM:-}" ]; then
  if [ ! -d "$HOME/.cache/ms-playwright" ] || [ -z "$(ls -A "$HOME/.cache/ms-playwright" 2>/dev/null)" ]; then
    echo "[e2e] 下载 Playwright 自带 Chromium …"
    (cd "$E2E_DIR" && npx playwright install chromium) || exit 2
  fi
fi

if [ "${SKIP_STACK:-0}" != "1" ]; then
  trap 'if [ "${KEEP_STACK:-0}" != "1" ]; then stop_stack; fi' EXIT

  echo "== 停本栈残留进程 =="
  kill_pidfile "$RUNTIME/web-omp.pid"; kill_pidfile "$RUNTIME/web-oms.pid"; kill_pidfile "$RUNTIME/web-wms.pid"
  kill_pidfile "$BACKEND_PID"

  echo "== 重置 E2E 专用 PG（port $PG_PORT / db $PG_DB） =="
  "$REPO_ROOT/scripts/dev-db.sh" reset || exit 2

  echo "== 构建后端 jar =="
  (cd "$REPO_ROOT/backend" && "$MVN" -s /home/hatch/.m2/settings.xml \
      -Dmaven.repo.local=/home/hatch/.m2/repository \
      -pl fleex-app -am package -DskipTests -q) || exit 2

  echo "== 启动后端 + 演示种子（legacy 过渡开态，仅供员工自举） =="
  rm -f "$SEED_ENV"
  start_backend || exit 2
  wait_seed || exit 2
  echo "[e2e] 种子坐标："; cat "$SEED_ENV"

  echo "== 自举 QA 员工账号 =="
  FLEEX_API_BASE="$BACKEND_BASE" \
    node "$REPO_ROOT/qa/automation/bootstrap-employee.mjs" || exit 2

  echo "== 严格模式重启（legacy-header-mode=false） =="
  kill_pidfile "$BACKEND_PID"
  FLEEX_SECURITY_LEGACY_HEADER_MODE=false start_backend || exit 2

  echo "== 严格模式探针（无令牌打业务端点应回 401） =="
  probe="$(curl -s -o /dev/null -w '%{http_code}' "$BACKEND_BASE/api/omp/customers" || true)"
  if [ "$probe" != "401" ]; then
    echo "严格模式未生效：探针回 $probe（期望 401），拒绝在非严格口径下跑套件" >&2
    exit 2
  fi
  echo "探针通过（401），套件将在严格模式下运行"

  TENANT_ID="$(grep '^TENANT_ID=' "$SEED_ENV" | cut -d= -f2)"
  CUSTOMER_ID="$(grep '^CUSTOMER_ID=' "$SEED_ENV" | cut -d= -f2)"
  WAREHOUSE_ID="$(grep '^WAREHOUSE_ID=' "$SEED_ENV" | cut -d= -f2)"
  echo "== 构建三端前端（real 模式，tenant=$TENANT_ID customer=$CUSTOMER_ID warehouse=$WAREHOUSE_ID） =="
  if [ ! -d "$REPO_ROOT/frontend/node_modules" ]; then
    (cd "$REPO_ROOT/frontend" && npm install --no-audit --no-fund) || exit 2
  fi
  (cd "$REPO_ROOT/frontend" && VITE_API_MODE=real VITE_TENANT_ID="$TENANT_ID" \
      VITE_CUSTOMER_ID="$CUSTOMER_ID" VITE_WAREHOUSE_ID="$WAREHOUSE_ID" npm run build) || exit 2

  echo "== 启动三端静态站点（同源 /api 代理 → $BACKEND_BASE） =="
  start_web omp "$OMP_PORT" || exit 2
  start_web oms "$OMS_PORT" || exit 2
  start_web wms "$WMS_PORT" || exit 2
fi

echo "== Playwright 浏览器 E2E 套件 =="
(cd "$E2E_DIR" && npx playwright test "$@") || FAIL=1

echo "== 报告 =="
echo "  Playwright HTML: $E2E_DIR/playwright-report/index.html"

if [ "$FAIL" = "0" ]; then
  echo "E2E ALL PASS"
else
  echo "E2E FAILED"
  exit 1
fi
