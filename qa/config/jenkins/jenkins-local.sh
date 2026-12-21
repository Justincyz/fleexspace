#!/usr/bin/env bash
# jenkins-local.sh — Jenkins 夜间回归本地装配（B17/D0019、D0020）
#
# 口径：夜间全量回归含 E2E 挂 Jenkins 独立小机（D0020 五项定案：
# Jenkins 不与生产同机）。独立小机未到位前，先在本机把同一套配置
# 真正装起来跑通；配置可移植——迁到独立小机只需拷贝 JENKINS_HOME
# （含 job 与插件）+ jenkins.war，改 SCM 地址为 GitHub 远端并在
# Jenkins 凭据库配源码凭据，其余零改动（步骤见同目录 README）。
#
# 用法：qa/config/jenkins/jenkins-local.sh setup|start|stop|status|trigger
#   setup   下载 Jenkins LTS war + 插件（workflow-aggregator/git/
#           timestamper 及其依赖）到 ~/workspace/tools/jenkins 与
#           JENKINS_HOME/plugins，并生成 job 配置（幂等）
#   start   后台启动（127.0.0.1:18090，仅本机；跳过 setup wizard）
#   trigger 手动触发 fleexspace-nightly-regression 并跟随到结束
#
# 环境变量可覆盖：JENKINS_HOME / JENKINS_WAR / JENKINS_PORT /
#   FLEEX_REPO_URL（SCM 地址，默认本机仓库路径；独立小机改
#   https://github.com/Justincyz/fleexspace.git 并配凭据）/
#   JAVA_HOME（默认 ~/workspace/tools/jdk21）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"
JENKINS_HOME="${JENKINS_HOME:-$HOME/workspace/jenkins-home}"
JENKINS_TOOLS="${JENKINS_TOOLS:-$HOME/workspace/tools/jenkins}"
JENKINS_WAR="${JENKINS_WAR:-$JENKINS_TOOLS/jenkins.war}"
JENKINS_PORT="${JENKINS_PORT:-18090}"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
FLEEX_REPO_URL="${FLEEX_REPO_URL:-$HOME/workspace/fleexspace-system}"
FLEEX_REPO_BRANCH="${FLEEX_REPO_BRANCH:-main}"
JOB_NAME="fleexspace-nightly-regression"
export JENKINS_HOME JAVA_HOME

setup() {
  mkdir -p "$JENKINS_TOOLS" "$JENKINS_HOME/plugins" \
    "$JENKINS_HOME/jobs/$JOB_NAME" "$JENKINS_HOME/init.groovy.d"
  if [ ! -f "$JENKINS_WAR" ]; then
    echo "[jenkins] 下载 Jenkins LTS war → $JENKINS_WAR"
    curl -sL -o "$JENKINS_WAR" https://get.jenkins.io/war-stable/latest/jenkins.war
  fi
  "$JAVA_HOME/bin/java" -jar "$JENKINS_WAR" --version
  if [ ! -f "$JENKINS_HOME/plugins/workflow-aggregator.jpi" ]; then
    echo "[jenkins] 下载插件（workflow-aggregator/git/timestamper + 依赖）"
    # 经 update-center.actual.json 解析依赖后 curl 逐个拉 .hpi；
    # 不用 plugin-manager 的 Java 直连（部分环境代理下 Java SSL 不通，
    # curl 通道更稳；独立小机直连时此法同样成立）。
    curl -sL -m 60 https://updates.jenkins.io/update-center.actual.json -o /tmp/fleex-uc.json
    JENKINS_HOME="$JENKINS_HOME" python3 - <<'PY'
import json, os, subprocess
d = json.load(open('/tmp/fleex-uc.json'))['plugins']
seen, stack = {}, ['workflow-aggregator', 'git', 'timestamper']
while stack:
    n = stack.pop()
    if n in seen or n not in d:
        continue
    seen[n] = d[n]['version']
    stack += [x['name'] for x in d[n].get('dependencies', []) if not x.get('optional')]
out = os.path.join(os.environ['JENKINS_HOME'], 'plugins')
for n, v in sorted(seen.items()):
    subprocess.run(['curl', '-sL', '-m', '120', '-o', f'{out}/{n}.jpi',
                    f'https://updates.jenkins.io/download/plugins/{n}/{v}/{n}.hpi'],
                   check=True)
print(f'[jenkins] 插件 {len(seen)} 个已落 {out}')
PY
  fi
  # job 配置：模板占位符替换 SCM 地址（独立小机改 FLEEX_REPO_URL 重跑 setup）
  sed -e "s|__FLEEX_REPO_URL__|$FLEEX_REPO_URL|g" -e "s|__FLEEX_REPO_BRANCH__|$FLEEX_REPO_BRANCH|g" \
    "$SCRIPT_DIR/job-config.xml.tmpl" > "$JENKINS_HOME/jobs/$JOB_NAME/config.xml"
  cp "$SCRIPT_DIR/init-label.groovy" "$JENKINS_HOME/init.groovy.d/init-label.groovy"
  echo "[jenkins] job $JOB_NAME 已生成（SCM=$FLEEX_REPO_URL 分支=$FLEEX_REPO_BRANCH）"
}

start() {
  if curl -s -m 2 "http://127.0.0.1:$JENKINS_PORT/login" >/dev/null 2>&1; then
    echo "[jenkins] 已在运行 http://127.0.0.1:$JENKINS_PORT"; return
  fi
  setup
  echo "[jenkins] 启动（127.0.0.1:$JENKINS_PORT，日志 $JENKINS_HOME/jenkins.log）"
  mkdir -p "$JENKINS_HOME/tmp"
  # java.io.tmpdir 指到 JENKINS_HOME 下：本机 /tmp 为 512M tmpfs，
  # 低于 Jenkins TemporarySpaceMonitor 1GiB 阈值会把节点置离线
  # （2026-12-20 实测）；独立小机 /tmp 充足时此设置无害。
  PATH="$JAVA_HOME/bin:$PATH" nohup "$JAVA_HOME/bin/java" \
    -Djava.io.tmpdir="$JENKINS_HOME/tmp" \
    -Djenkins.install.runSetupWizard=false \
    -Dhudson.security.csrf.GlobalCrumbIssuerConfiguration.DISABLE_CSRF_PROTECTION=true \
    -Dhudson.plugins.git.GitSCM.ALLOW_LOCAL_CHECKOUT=true \
    -jar "$JENKINS_WAR" --httpListenAddress=127.0.0.1 --httpPort="$JENKINS_PORT" \
    > "$JENKINS_HOME/jenkins.log" 2>&1 &
  echo $! > "$JENKINS_HOME/jenkins.pid"
  for i in $(seq 1 60); do
    if curl -sf -m 2 "http://127.0.0.1:$JENKINS_PORT/api/json" >/dev/null 2>&1; then
      echo "[jenkins] 就绪 http://127.0.0.1:$JENKINS_PORT"; return
    fi
    sleep 2
  done
  echo "[jenkins] 启动超时，见 $JENKINS_HOME/jenkins.log"; exit 1
}

stop() {
  if [ -f "$JENKINS_HOME/jenkins.pid" ]; then
    kill "$(cat "$JENKINS_HOME/jenkins.pid")" 2>/dev/null || true
    rm -f "$JENKINS_HOME/jenkins.pid"
    echo "[jenkins] 已停止"
  else
    echo "[jenkins] 无 pid 文件，未运行或已停"
  fi
}

status() {
  curl -sf -m 3 "http://127.0.0.1:$JENKINS_PORT/job/$JOB_NAME/api/json" \
    | python3 -c 'import json,sys; d=json.load(sys.stdin); b=d.get("lastBuild") or {}; print("[jenkins]", d["name"], d["color"], "lastBuild", b.get("number"))' \
    || echo "[jenkins] 未运行"
}

trigger() {
  start
  # HTTP 触发 + 轮询（jenkins-cli 的 websocket 通道在部分代理环境下
  # 握手失败，实测 2026-12-20；HTTP 口径与 UI 手动触发等价）。
  curl -sf -X POST "http://127.0.0.1:$JENKINS_PORT/job/$JOB_NAME/build" >/dev/null
  echo "[jenkins] 已触发 $JOB_NAME，跟随至结束（控制台见 UI /job/$JOB_NAME/）"
  local n=""
  for i in $(seq 1 30); do
    n=$(curl -s "http://127.0.0.1:$JENKINS_PORT/job/$JOB_NAME/api/json" \
      | python3 -c 'import json,sys; b=json.load(sys.stdin).get("lastBuild"); print(b["number"] if b else "")' 2>/dev/null || true)
    [ -n "$n" ] && break; sleep 2
  done
  [ -n "$n" ] || { echo "[jenkins] 未见 build 产生"; exit 1; }
  while :; do
    local st
    st=$(curl -s "http://127.0.0.1:$JENKINS_PORT/job/$JOB_NAME/$n/api/json" \
      | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d.get("result") or "BUILDING")')
    echo "[jenkins] build #$n $st"
    [ "$st" != "BUILDING" ] && { [ "$st" = "SUCCESS" ]; return; }
    sleep 30
  done
}

case "${1:-}" in
  setup) setup ;;
  start) start ;;
  stop) stop ;;
  status) status ;;
  trigger) trigger ;;
  *) echo "用法: $0 setup|start|stop|status|trigger"; exit 2 ;;
esac
