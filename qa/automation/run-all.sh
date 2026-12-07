#!/usr/bin/env bash
# ============================================================
# run-all.sh — QA 自动化一条命令全量运行（联调轮收官后奠基，2026-12-07）
#
# 做什么（默认全量模式）：
#   1) 重置 dev 数据库并启动后端 + 演示种子（复用仓库 scripts/ 既有脚本，
#      不改它们）：scripts/dev-db.sh reset → scripts/dev-up.sh --seed
#   2) 跑 Playwright API 回归套件（api/）→ HTML 报告 playwright-report/
#   3) 跑 Cucumber/Gherkin 回归（regression/）→ 报告 regression/reports/
#   4) 停后端服务（dev-db 保留，下次 reset 时重建）
# 任一步失败以非零码退出，已跑的报告保留。
#
# 模式：
#   ./run-all.sh              全量（含后端生命周期，最慢、最可复现）
#   SKIP_SERVER=1 ./run-all.sh  跳过后端启停，打已在跑的服务
#                               （FLEEX_API_BASE 可改地址，默认 :8080）
# 前置：Node ≥ 20、已 npm install（脚本会代跑一次）、JDK/Maven 环境
#       与 scripts/dev-up.sh 的要求一致（全量模式）。
# ============================================================
set -uo pipefail

AUTO_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$AUTO_DIR/../.." && pwd)"
cd "$AUTO_DIR"

FAIL=0

if [ ! -d node_modules ]; then
  echo "== npm install（首次） =="
  npm install --no-audit --no-fund || exit 2
fi

if [ "${SKIP_SERVER:-0}" != "1" ]; then
  echo "== 停可能在跑的 dev 服务（重置前置） =="
  "$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true
  echo "== 重置 dev 数据库 =="
  "$REPO_ROOT/scripts/dev-db.sh" reset || exit 2
  echo "== 启动后端 + 演示种子 =="
  "$REPO_ROOT/scripts/dev-up.sh" --seed || exit 2
  trap '"$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true' EXIT
fi

echo "== Playwright API 回归套件 =="
npx playwright test || FAIL=1

echo "== Cucumber/Gherkin 回归 =="
npm run test:bdd || FAIL=1

echo "== 报告 =="
echo "  Playwright HTML: $AUTO_DIR/playwright-report/index.html"
echo "  Cucumber  HTML: $AUTO_DIR/regression/reports/cucumber.html"

if [ "$FAIL" = "0" ]; then
  echo "AUTOMATION ALL PASS"
else
  echo "AUTOMATION FAILED"
  exit 1
fi
