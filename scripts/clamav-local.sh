#!/usr/bin/env bash
# clamav-local.sh — 本地自建 ClamAV 装配（D0014 §6、D0017 B4）
#
# 口径：公告附件病毒扫描自建 ClamAV，clamd 同机 Unix socket
# （$CLAM_HOME/run/clamd.sock，D-TE-01 单机优先路）+ TCP 3310 兼容路，
# 应用以 FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav 装配、
# FLEEX_CLAMAV_SOCKET_PATH 指向 Unix socket 时不经 TCP。
# ClamAvAttachmentVirusScanner（INSTREAM 流式扫描、命中 QUARANTINED
# 隔离、扫描器不可用 fail-closed 拒收、require-scan 强制生效）。
# 生产部署：系统包 clamav-daemon + clamav-freshclam（freshclam 定时
# 更新病毒库、clamd 自检重载），配置见 database/README-Infra进度.md
# ClamAV 节；本脚本为无系统包环境（本沙箱）的本地等价装配：
# Ubuntu noble 官方包解包至 ~/workspace/tools/clamav（不改系统），
# 病毒库与运行目录同在该目录，/etc/clamav/certs 软链供 CVD 验签。
#
# 用法：scripts/clamav-local.sh setup|start|stop|status|update|verify
#   setup  下载官方包解包 + freshclam 首拉病毒库（幂等）
#   verify INSTREAM 验 EICAR 拦截 + 正常文件放行 + VERSION
set -euo pipefail

CLAM_HOME="${CLAM_HOME:-$HOME/workspace/tools/clamav}"
export LD_LIBRARY_PATH="$CLAM_HOME/usr/lib/x86_64-linux-gnu${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
CLAMD="$CLAM_HOME/usr/sbin/clamd"
FRESHCLAM="$CLAM_HOME/usr/bin/freshclam"

write_configs() {
  mkdir -p "$CLAM_HOME/db" "$CLAM_HOME/run"
  cat > "$CLAM_HOME/freshclam.conf" <<EOF
DatabaseDirectory $CLAM_HOME/db
UpdateLogFile $CLAM_HOME/run/freshclam.log
PidFile $CLAM_HOME/run/freshclam.pid
DatabaseOwner root
DatabaseMirror database.clamav.net
Checks 24
CVDCertsDirectory $CLAM_HOME/etc/clamav/certs
EOF
  cat > "$CLAM_HOME/clamd.conf" <<EOF
DatabaseDirectory $CLAM_HOME/db
LogFile $CLAM_HOME/run/clamd.log
PidFile $CLAM_HOME/run/clamd.pid
TCPSocket 3310
TCPAddr 127.0.0.1
LocalSocket $CLAM_HOME/run/clamd.sock
LocalSocketMode 666
Foreground false
User root
StreamMaxLength 25M
MaxFileSize 25M
MaxScanSize 100M
EOF
  # CVD 验签子进程读编译期路径 /etc/clamav/certs
  mkdir -p /etc/clamav
  ln -sfn "$CLAM_HOME/etc/clamav/certs" /etc/clamav/certs
}

setup() {
  if [ ! -x "$CLAMD" ]; then
    echo "[clamav] 下载 Ubuntu noble 官方包解包 → $CLAM_HOME"
    local apt_dir="$HOME/workspace/.clamav-apt"
    mkdir -p "$apt_dir/lists/partial" "$apt_dir/cache/archives/partial" "$CLAM_HOME"
    cat > /tmp/apt-azure.sources <<'EOF'
Types: deb
URIs: http://azure.archive.ubuntu.com/ubuntu
Suites: noble noble-updates noble-security
Components: main universe
Architectures: amd64
Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
EOF
    local apt_opts=(-o Dir::Etc::sourcelist=/tmp/apt-azure.sources -o Dir::Etc::sourceparts=-
      -o Dir::State::lists="$apt_dir/lists" -o Dir::Cache="$apt_dir/cache"
      -o APT::Sandbox::User=root)
    apt-get "${apt_opts[@]}" update
    apt-get "${apt_opts[@]}" install -y --download-only --no-install-recommends \
      clamav-daemon clamav-freshclam
    for d in "$apt_dir"/cache/archives/*.deb; do dpkg-deb -x "$d" "$CLAM_HOME"; done
  fi
  write_configs
  "$FRESHCLAM" --config-file="$CLAM_HOME/freshclam.conf"
}

case "${1:-status}" in
  setup) setup ;;
  update) write_configs; "$FRESHCLAM" --config-file="$CLAM_HOME/freshclam.conf" ;;
  start)
    write_configs
    "$CLAMD" --config-file="$CLAM_HOME/clamd.conf"
    echo "[clamav] clamd 已启动 127.0.0.1:3310（日志 $CLAM_HOME/run/clamd.log）"
    ;;
  stop)
    kill "$(cat "$CLAM_HOME/run/clamd.pid")" 2>/dev/null && echo "[clamav] clamd 已停" || echo "[clamav] clamd 未运行"
    ;;
  status)
    if [ -f "$CLAM_HOME/run/clamd.pid" ] && kill -0 "$(cat "$CLAM_HOME/run/clamd.pid")" 2>/dev/null; then
      echo "[clamav] clamd 运行中 pid=$(cat "$CLAM_HOME/run/clamd.pid")"
    else
      echo "[clamav] clamd 未运行"
    fi
    ls -lh "$CLAM_HOME/db"/*.cvd 2>/dev/null || echo "[clamav] 病毒库未拉取（先 setup）"
    ;;
  verify)
    python3 - <<'PYEOF'
import socket, struct, zipfile, io
def instream(data):
    s = socket.create_connection(('127.0.0.1', 3310), timeout=30)
    s.sendall(b'zINSTREAM\0')
    s.sendall(struct.pack('>I', len(data)) + data)
    s.sendall(struct.pack('>I', 0))
    resp = b''
    while b'\0' not in resp:
        chunk = s.recv(4096)
        if not chunk:
            break
        resp += chunk
    s.close()
    return resp.rstrip(b'\0').decode()
eicar = b'X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*'
buf = io.BytesIO()
with zipfile.ZipFile(buf, 'w') as z:
    z.writestr('eicar.txt', eicar)
print('EICAR      :', instream(eicar))
print('ZIP(EICAR) :', instream(buf.getvalue()))
print('CLEAN      :', instream(b'%PDF-1.7 clean announcement attachment'))
s = socket.create_connection(('127.0.0.1', 3310), timeout=10)
s.sendall(b'zVERSION\0')
print('VERSION    :', s.recv(4096).rstrip(b'\0').decode())
PYEOF
    ;;
  *) echo "用法: $0 setup|start|stop|status|update|verify" >&2; exit 2 ;;
esac
