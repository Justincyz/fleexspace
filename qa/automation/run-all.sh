#!/usr/bin/env bash
# ============================================================
# run-all.sh — QA 自动化一条命令全量运行（联调轮收官后奠基，2026-12-07；
# 安全轮适配 2026-12-07：令牌鉴权 + 严格模式默认）
#
# 做什么（默认全量模式）：
#   1) 重置 dev 数据库并启动后端 + 演示种子（复用仓库 scripts/ 既有脚本，
#      不改它们）：scripts/dev-db.sh reset → scripts/dev-up.sh --seed。
#      此阶段服务处于 dev profile 的 legacy 过渡开态，仅为下一步自举让路。
#      第 30 轮起后端启动另带两组环境（QA_SERVER_ENV，仅作用于两次
#      dev-up 启动，不改 scripts/ 本身）：
#      ① 调度仅开 warning-scan（cron 每 10 秒，其余四个子任务关闭）——
#         预警超时扫描无手动触发 REST 端点，预警模块卷的超时类场景靠
#         调度真实扫描产生消息；其余子任务保持关闭以维持既有各卷的
#         「无调度」基线语义不变。
#      ② JAVA_TOOL_OPTIONS 指向 webhook-stub-setup.sh 生成的
#         truststore（JDK cacerts 副本 + 本地 CA，信任集只增不减）——
#         预警 webhook 假端点（lib/webhook-stub.ts，本地 HTTPS）的证书
#         须被后端 JVM 信任，errcode 判定场景才能黑盒实证；同串另带
#         -Djava.net.preferIPv4Stack=true——本沙箱 Java 直连口径的
#         既有必备项（与 MAVEN_OPTS 同理）：缺失时 JVM 解析 localhost
#         走 IPv6 回环被沙箱拦截，webhook 推送报「plaintext
#         connection」传输失败（第 30 轮实证定位，非产品缺陷）。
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
#   WITH_E2E=1 ./run-all.sh   全量 + 追加浏览器 E2E 套件（qa/e2e，
#                               B10 页面卷；第 49 轮接入）。默认关：
#                               E2E 自管独立栈（后端 18082 / PG 15461 /
#                               三站点 5183-5185）全量重建 + 三端生产
#                               构建，显著拉长收尾门时长（实测数字见
#                               qa/e2e/README 与第 49 轮报告）；夜间回归
#                               再考虑默认开。开启时先停 dev 后端释放
#                               机器资源再跑 E2E（两栈不并行全量，
#                               qa/e2e/README 资源隔离口径），E2E 失败
#                               同样使本脚本非零退出。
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

# 后端启动环境（第 30 轮，见文件头注记）：调度仅开 warning-scan +
# webhook 假端点 truststore。数组逐项为 VAR=value，值含空格的 cron
# 表达式以单个元素承载，经 env 注入两次 dev-up 启动。
QA_SERVER_ENV=(
  "JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=${FLEEX_QA_WEBHOOK_STUB_DIR:-/tmp/fleex-qa-webhook-stub}/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djava.net.preferIPv4Stack=true -Dfleex.outbound.allowed-hosts=127.0.0.1,localhost"
  "FLEEX_SCHEDULING_ENABLED=true"
  "FLEEX_SCHEDULING_JOBS_CLAIMEXPIRY_ENABLED=false"
  "FLEEX_SCHEDULING_JOBS_PLANEXPIRY_ENABLED=false"
  "FLEEX_SCHEDULING_JOBS_CREDITEXPIRY_ENABLED=false"
  "FLEEX_SCHEDULING_JOBS_DAILYRENT_ENABLED=false"
    "FLEEX_SCHEDULING_JOBS_WARNINGSCAN_CRON=*/10 * * * * *"
  # 第 132 轮 bind-token 清理调度（backend §162）：cron 缩至每
  # 10 秒、保留期注入 0，故意不注入 cleanup-dry-run——调度审计
  # 行 dryRun=true/deleted=0 实证默认开只报不删（生产默认每日
  # 09:10、保留 30 天、dry-run 开、调度主开关关 D0020）。
  "FLEEX_SCHEDULING_JOBS_PDABINDTOKENCLEANUP_CRON=*/10 * * * * *"
  "FLEEX_PDA_BINDTOKEN_CLEANUPRETENTIONDAYS=0"
  # 第 63 轮 B4：公告附件病毒扫描自建 ClamAV（D0017），本机
  # clamd 127.0.0.1:3310（scripts/clamav-local.sh start）；
  # provider=clamav 时 require-scan 强制生效，附件不再以
  # NOT_SCANNED 形态上线。
  "FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav"
  # 第 71 轮库存自动回写（backend §108）：防抖窗口 QA 栈缩至
  # 5 秒（生产默认 60），到期失败重试腿可黑盒实证不拖全量。
  "FLEEX_PLATFORM_INVENTORY_PUSH_DEBOUNCE_SECONDS=5"
  # 第 80 轮附件容量（backend §114）：QA 栈阈值缩至 4MiB，
  # 水位 WARN/巡检去重/超限拒收可黑盒实证（生产默认 2GiB）。
  "FLEEX_ANNOUNCEMENT_ATTACHMENT_TENANT_CAPACITY_BYTES=4194304"
  # 第 64 轮平台层骨架（D0017 B2）：只注入测试用 Shopify
  # webhook secret，client-id/redirect-uri 保持未配置——
  # begin-authorization 仍明示 400 PLATFORM_NOT_CONFIGURED
  # （backend §93），webhook 验签只依赖 secret，好签名可实证
  # 进池幂等。此值仅 QA 夹具，非真实应用凭证。
  "FLEEX_SHOPIFY_CLIENT_SECRET=fleex-qa-shopify-webhook-secret"
  # 第 141 轮写面信封（backend §171）：Walmart api-host 指向
  # 本地假端点（webhook-stub 同端口，/v3/token 成功、写面
  # error 信封），生产默认 marketplace.walmartapis.com 不变。
  "FLEEX_WALMART_API_HOST=https://localhost:${FLEEX_QA_WEBHOOK_STUB_PORT:-18443}"
)

if [ "${SKIP_SERVER:-0}" != "1" ]; then
  echo "== 停可能在跑的 dev 服务（重置前置） =="
  "$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true
  echo "== 准备 webhook 假端点证书设施（预警模块卷） =="
  "$AUTO_DIR/webhook-stub-setup.sh" || exit 2
  echo "== 重置 dev 数据库 =="
  "$REPO_ROOT/scripts/dev-db.sh" reset || exit 2
  echo "== 启动后端 + 演示种子（legacy 过渡开态，仅供员工自举） =="
  env "${QA_SERVER_ENV[@]}" "$REPO_ROOT/scripts/dev-up.sh" --seed || exit 2
  trap '"$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true' EXIT
  echo "== 自举 QA 员工账号 =="
  node "$AUTO_DIR/bootstrap-employee.mjs" || exit 2
  echo "== 严格模式重启（legacy-header-mode=false） =="
  env "${QA_SERVER_ENV[@]}" FLEEX_SECURITY_LEGACY_HEADER_MODE=false "$REPO_ROOT/scripts/dev-up.sh" --restart --seed || exit 2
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

if [ "${WITH_E2E:-0}" = "1" ]; then
  echo "== 浏览器 E2E 套件（qa/e2e，WITH_E2E=1） =="
  # 两栈不并行全量：先停 dev 后端（全量模式下 trap 退出时重复停无害），
  # E2E 自管独立栈全量重建并自停。
  if [ "${SKIP_SERVER:-0}" != "1" ]; then
    "$REPO_ROOT/scripts/dev-up.sh" --stop >/dev/null 2>&1 || true
  fi
  "$AUTO_DIR/../e2e/run-e2e.sh" || FAIL=1
fi

echo "== 报告 =="
echo "  Playwright HTML: $AUTO_DIR/playwright-report/index.html"
echo "  Cucumber  HTML: $AUTO_DIR/regression/reports/cucumber.html"
if [ "${WITH_E2E:-0}" = "1" ]; then
  echo "  E2E       HTML: $AUTO_DIR/../e2e/playwright-report/index.html"
fi

if [ "$FAIL" = "0" ]; then
  echo "AUTOMATION ALL PASS"
else
  echo "AUTOMATION FAILED"
  exit 1
fi
