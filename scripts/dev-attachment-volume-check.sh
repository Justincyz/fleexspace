#!/usr/bin/env bash
# ============================================================
# dev-attachment-volume-check.sh — 公告附件持久卷水位检查（Infra，2026-12-13）
#
# 公告附件文件体首发本地持久卷（D0014）：根目录由
# FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT 指定，dev 口径默认
# $HOME/workspace/fleexspace-data/announcement-attachments（scripts/dev-up.sh
# 注入，workspace 内持久目录、不入 git）。本脚本只读巡检：目录存在性、
# 文件数、占用字节、所在文件系统使用率；使用率达到阈值（默认 80%，
# ATTACHMENT_VOLUME_WARN_PERCENT 可覆盖）时以非零码退出并明示，
# 供人工/定时巡检调用。无自动扩容、无自动清理——废弃公告附件随记录
# 保留不物理删除（D0014），水位告警后由 Infra 人工处置（扩卷或迁
# 对象存储，触发条件见 D0014）。
# 备份口径：持久卷必须与数据库相协调备份（同一备份窗口先停写或
# 先快照卷再备份库，恢复时库与卷同点回滚；只备库不备卷将产生
# READY 行指向缺失文件体的孤儿引用）。
# ============================================================
set -euo pipefail

ROOT="${FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT:-$HOME/workspace/fleexspace-data/announcement-attachments}"
WARN_PERCENT="${ATTACHMENT_VOLUME_WARN_PERCENT:-80}"

if [ ! -d "$ROOT" ]; then
  echo "[attachment-volume] 持久卷目录不存在: $ROOT" >&2
  exit 1
fi

files="$(find "$ROOT" -type f | wc -l | tr -d ' ')"
bytes="$(du -sb "$ROOT" | cut -f1)"
use_percent="$(df -P "$ROOT" | awk 'NR==2 {gsub(/%/,"",$5); print $5}')"
echo "[attachment-volume] root=$ROOT files=$files bytes=$bytes fs_use=${use_percent}% warn_at=${WARN_PERCENT}%"

if [ "$use_percent" -ge "$WARN_PERCENT" ]; then
  echo "[attachment-volume] 警告：文件系统使用率 ${use_percent}% 达到阈值 ${WARN_PERCENT}%，请 Infra 人工处置（扩卷或迁对象存储）" >&2
  exit 1
fi
