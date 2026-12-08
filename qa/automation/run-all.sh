#!/usr/bin/env bash
# ============================================================
# run-all.sh — QA 自动化一条命令全量运行（联调轮收官后奠基，2026-12-07；
# 安全轮适配 2026-12-07：令牌鉴权 + 严格模式默认）
#
# 做什么（默认全量模式）：
#   1) 重置 dev 数据库并启动后端 + 演示种子（复用仓库 scripts/ 既有脚本，
#      不改它们）：scripts/dev-db.sh reset → scripts/dev-up.sh --seed。
#      此阶段服务处于 dev profile 的 legacy 过渡开态，仅为下一步自举让路。
#   2) 自举 QA 员工账号：node bootstrap-employee.mjs（种子不建员工；
#      经 OMP 建角色/员工 + 两端登录验证，凭据写 /tmp/fleex-qa-employee.env）。
#   3) 严格模式重启：FLEEX_SECURITY_LEGACY_HEADER_MODE=false 透传
#      scripts/dev-up.sh --restart --seed（环境变量覆盖 application-dev.yml
#      的过渡开态，实测有效）；重启后探针断言无令牌请求回 401，
#      不是 401 直接失败退出——保证套件跑在严格口径上而非悄悄回退。
#   4) 跑 Playwright API 回归套件（api/）→ HTML 报告 playwright-report/
#   5) 跑 Cucumber/Gherkin 回归（regression/）→ 报告 regression/reports/
#   6) 停后端服务（dev-db 保留，下次 reset 时重建）
# 任一步失败以非零码退出，已跑的报告保留。
#
# 模式：
#   ./run-all.sh              全量（含后端生命周期，最慢、最可复现）
#   SKIP_SERVER=1 ./run-all.sh  跳过后端启停，打已在跑的服务
#                               （FLEEX_API_BASE 可改地址，默认 :8080）。
#                               注意：套件按严格模式口径断言，目标服务须已
#                               以 legacy-header-mode=false 启动且员工已
#                               自举（先在 legacy 开态跑一次
#                               npm run bootstrap:employee），否则鉴权用例会红。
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
  echo "== 启动后端 + 演示种子（legacy 过渡开态，仅供员工自举） =="
  "$REPO_ROOT/scripts/dev-up.sh" --seed || exit 2
  trap '"$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true' EXIT
  echo "== 自举 QA 员工账号 =="
  node "$AUTO_DIR/bootstrap-employee.mjs" || exit 2
  echo "== 严格模式重启（legacy-header-mode=false） =="
  FLEEX_SECURITY_LEGACY_HEADER_MODE=false "$REPO_ROOT/scripts/dev-up.sh" --restart --seed || exit 2
  echo "== 严格模式探针（无令牌打业务端点应回 401） =="
  probe="$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:${PORT:-8080}/api/omp/customers" || true)"
  if [ "$probe" != "401" ]; then
    echo "严格模式未生效：探针回 $probe（期望 401），拒绝在非严格口径下跑套件" >&2
    exit 2
  fi
  echo "探针通过（401），套件将在严格模式下运行"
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
