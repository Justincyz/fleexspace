#!/usr/bin/env bash
# test.fleexspace.com 公网入口（Worker 中继版，2026-12-25 通）
# 背景：本机出站只放行 HTTP 代理，cloudflared 直连边缘（DNS/7844）被拦，
# 故用 Cloudflare Worker fleexspace-test-relay 长轮询中继：
#   浏览器 -> test.fleexspace.com (Worker+DO) <-长轮询- 本机 relay-agent -> 127.0.0.1:18090 单入口 proxy
# 域名绑定：workers/domains 自定义域 + zone route test.fleexspace.com/*（覆盖通配 *.fleexspace.com/* 路由）
# 共享密钥：~/workspace/fleexspace-testenv/relay-key (chmod 600，不入 git)，Worker 侧 secret_text RELAY_KEY
# 用法：scripts/test-relay.sh start|stop|status|verify
set -u
ENV_HOME="${FLEEX_TESTENV_HOME:-$HOME/workspace/fleexspace-testenv}"
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
AGENT="$REPO_ROOT/scripts/relay/relay-agent.py"
mkdir -p "$ENV_HOME/logs" "$ENV_HOME/pid"
alive() { [ -f "$ENV_HOME/pid/$1.pid" ] && kill -0 "$(cat "$ENV_HOME/pid/$1.pid")" 2>/dev/null; }
case "${1:-status}" in
  start)
    [ -s "$ENV_HOME/relay-key" ] || { echo "[relay] 密钥缺失：$ENV_HOME/relay-key" >&2; exit 1; }
    chmod 600 "$ENV_HOME/relay-key"
    if alive relay-agent; then echo "[relay] agent 已运行 pid=$(cat "$ENV_HOME/pid/relay-agent.pid")"; exit 0; fi
    cd "$ENV_HOME" && setsid python3 "$AGENT" >> logs/relay-agent.log 2>&1 < /dev/null &
    echo $! > "$ENV_HOME/pid/relay-agent.pid"
    echo "[relay] agent started pid=$(cat "$ENV_HOME/pid/relay-agent.pid") -> https://test.fleexspace.com"
    ;;
  stop)
    if alive relay-agent; then kill "$(cat "$ENV_HOME/pid/relay-agent.pid")" || true; fi
    rm -f "$ENV_HOME/pid/relay-agent.pid"; echo "[relay] stopped" ;;
  status)
    if alive relay-agent; then echo "relay-agent: running pid=$(cat "$ENV_HOME/pid/relay-agent.pid")"; else echo "relay-agent: stopped"; fi
    tail -2 "$ENV_HOME/logs/relay-agent.log" 2>/dev/null || true ;;
  verify)
    for p in / /omp/ /oms/ /wms/; do
      echo -n "$p "; curl -s -o /dev/null -w '%{http_code}\n' --max-time 30 "https://test.fleexspace.com$p"
    done ;;
  *) echo "usage: $0 start|stop|status|verify" >&2; exit 1 ;;
esac
