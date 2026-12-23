#!/usr/bin/env bash
# ============================================================
# test-tunnel.sh — 测试环境公网入口（Justin 2026-12-22 批准
# test.fleexspace.com，Cloudflare Tunnel）
#
# 方案择一：单域名单入口（非三子域名）——test.fleexspace.com
#   / 落地页、/omp/ /oms/ /wms/ 三端、/api/ 应用。理由：Justin
#   只批一个子域名、Cloudflare 后台只配一条 Public Hostname、
#   UI 联调一个地址分流；三子域名需三条 DNS/主机名配置。
# 本地单入口代理 scripts/test-tunnel-proxy.py 监听回环 18090，
# cloudflared 出站隧道转发，无需开入站端口，HTTPS 由
# Cloudflare 边缘终止。访问控制建议在 Cloudflare Access 给
# test.fleexspace.com 加邮箱白名单（Justin/UI），后台配置。
#
# 前置（Justin 在 Cloudflare 后台操作，Muse 给步骤）：
#   Zero Trust → Networks → Tunnels → Create tunnel（Cloudflared）
#   → Public Hostname: test.fleexspace.com → http://localhost:18090
#   → 复制隧道令牌经安全填写交给 Muse 存入令牌文件（见下）。
# 令牌文件：$ENV_HOME/tunnel-token（chmod 600，不入 git、不回显、
#   不进命令行参数，经 TUNNEL_TOKEN 环境变量传 cloudflared）。
#
# 用法：scripts/test-tunnel.sh prepare|start|stop|status|verify
#   prepare 重建三端（base=/omp/ 等 + VITE_API_BASE='' 相对 API；
#           现 www 构建 API 写死 127.0.0.1 不可公网用）→ www-tunnel/
#   start   起单入口代理 + cloudflared（令牌缺失明示退出）
#   verify  本地代理三端/API 可达 + 隧道进程状态
# ============================================================
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_HOME="${FLEEX_TESTENV_HOME:-$HOME/workspace/fleexspace-testenv}"
CLOUDFLARED="${CLOUDFLARED:-$HOME/workspace/tools/cloudflared/cloudflared}"
PROXY_PORT=18090
TOKEN_FILE="$ENV_HOME/tunnel-token"
mkdir -p "$ENV_HOME"/{logs,pid,www-tunnel}

alive() { [ -f "$ENV_HOME/pid/$1.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/$1.pid")" 2>/dev/null; }

prepare() {
  cd "$REPO_ROOT/frontend"
  [ -x node_modules/.bin/tsc ] || npm ci --no-audit --no-fund
  npm run build:shared && npm run build:ui-shell
  for end in omp oms wms; do
    echo "[tunnel] build $end (base=/$end/, relative API)"
    (cd "apps/$end" && VITE_API_MODE=real VITE_API_BASE='' \
      npx vite build --base="/$end/" --outDir "$ENV_HOME/www-tunnel/$end" --emptyOutDir)
  done
  echo "[tunnel] prepare done → $ENV_HOME/www-tunnel"
}

start() {
  [ -x "$CLOUDFLARED" ] || { echo "[tunnel] cloudflared 未安装：$CLOUDFLARED" >&2; exit 1; }
  [ -s "$TOKEN_FILE" ] || { echo "[tunnel] 隧道令牌缺失：$TOKEN_FILE（Justin 后台建隧道后经安全填写存入，chmod 600）" >&2; exit 1; }
  chmod 600 "$TOKEN_FILE"
  if ! alive tunnel-proxy; then
    nohup python3 "$REPO_ROOT/scripts/test-tunnel-proxy.py" "$PROXY_PORT" \
      >>"$ENV_HOME/logs/tunnel-proxy.log" 2>&1 &
    echo $! > "$ENV_HOME/pid/tunnel-proxy.pid"
  fi
  if ! alive cloudflared; then
    TUNNEL_TOKEN="$(cat "$TOKEN_FILE")" nohup "$CLOUDFLARED" tunnel --no-autoupdate run \
      >>"$ENV_HOME/logs/cloudflared.log" 2>&1 &
    echo $! > "$ENV_HOME/pid/cloudflared.pid"
  fi
  echo "[tunnel] started: proxy :$PROXY_PORT + cloudflared → https://test.fleexspace.com"
}

stop() {
  for n in cloudflared tunnel-proxy; do
    if alive "$n"; then kill "$(cat "$ENV_HOME/pid/$n.pid")" || true; fi
    rm -f "$ENV_HOME/pid/$n.pid"
  done
  echo "[tunnel] stopped"
}

status() {
  alive tunnel-proxy && echo "proxy: running :$PROXY_PORT" || echo "proxy: stopped"
  alive cloudflared && echo "cloudflared: running" || echo "cloudflared: stopped"
  [ -s "$TOKEN_FILE" ] && echo "token: present (600)" || echo "token: MISSING"
}

verify() {
  for p in / /omp/ /oms/ /wms/; do
    printf '%s %s\n' "$p" "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PROXY_PORT$p")"
  done
  printf '/api health via proxy: '
  curl -s "http://127.0.0.1:$PROXY_PORT/api/actuator/health" || \
    curl -s -o /dev/null -w '%{http_code}\n' "http://127.0.0.1:$PROXY_PORT/api/"
  status
}

case "${1:-}" in
  prepare) prepare ;; start) start ;; stop) stop ;;
  status) status ;; verify) verify ;;
  *) echo "usage: $0 prepare|start|stop|status|verify" >&2; exit 2 ;;
esac
