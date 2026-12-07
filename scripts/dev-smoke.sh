#!/usr/bin/env bash
# ============================================================
# dev-smoke.sh — 联调 REST 冒烟（对真实运行中的服务发 curl，联调轮 2026-12-07）
#
# 前置：scripts/dev-up.sh --seed 已启动服务且种子装载完成（坐标在 /tmp/fleex-dev-seed.env）。
# 覆盖：健康检查 / OMP 客户列表+详情 / OMP 预警列表+处理 / OMS 建单→提交成功 /
#       D0007 两错误码（ORDER_LIMIT_EXCEEDED、ORDERABLE_INSUFFICIENT，金额明示）/
#       WMS 入库单列表（v1.0.2 新端点）/ WMS 出库处理队列。
# 任一项断言失败以非零码退出并打印响应原文。成功路径每跑一次新建一张出库单（幂等不追求，
# 冒烟单据在演示库内留痕，单号见输出）。
# ============================================================
set -uo pipefail

BASE="${BASE:-http://localhost:8080}"
ENV_FILE="${FLEEX_SEED_ENV_FILE:-/tmp/fleex-dev-seed.env}"
FAIL=0

if [ ! -f "$ENV_FILE" ]; then
  echo "缺少种子坐标文件 $ENV_FILE（先跑 scripts/dev-up.sh --seed）" >&2
  exit 2
fi
# shellcheck disable=SC1090
. "$ENV_FILE"

req() { # method path [json-body] -> prints "HTTP_CODE<newline>BODY"
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    curl -s -w $'\n%{http_code}' -X "$method" -H "X-Tenant-Id: $TENANT_ID" \
      -H 'Content-Type: application/json' -d "$body" "$BASE$path"
  else
    curl -s -w $'\n%{http_code}' -X "$method" -H "X-Tenant-Id: $TENANT_ID" "$BASE$path"
  fi
}

check() { # name expected-code actual-response assertions-as-jq-filter expected-jq-value
  local name="$1" want_code="$2" resp="$3" jqf="$4" want_val="$5"
  local code body val
  code="$(echo "$resp" | tail -1)"
  body="$(echo "$resp" | sed '$d')"
  val="$(echo "$body" | jq -r "$jqf" 2>/dev/null)"
  if [ "$code" = "$want_code" ] && [ "$val" = "$want_val" ]; then
    echo "PASS $name"
  else
    echo "FAIL $name （期望 HTTP $want_code 且 $jqf=$want_val；实际 HTTP $code, $jqf=$val）"
    echo "  响应原文: $body"
    FAIL=1
  fi
}

echo "== health =="
resp="$(curl -s -w $'\n%{http_code}' "$BASE/actuator/health")"
check "GET /actuator/health" 200 "$resp" '.status' "UP"

echo "== OMP 客户 =="
resp="$(req GET "/api/omp/customers")"
check "GET /api/omp/customers 含演示客户" 200 "$resp" \
  "[.data[] | select(.id==$CUSTOMER_ID)] | length" "1"
resp="$(req GET "/api/omp/customers/$CUSTOMER_ID")"
check "GET /api/omp/customers/{id} code" 200 "$resp" '.data.code' "$CUSTOMER_CODE"

echo "== OMP 预警 =="
resp="$(req GET "/api/omp/warnings?customerId=$CUSTOMER_ID&handled=false")"
warn_id="$(echo "$resp" | sed '$d' | jq -r '.data[0].id // empty')"
check "GET /api/omp/warnings 有未处理 BALANCE 预警" 200 "$resp" '.data[0].warningType' "BALANCE"
if [ -n "$warn_id" ]; then
  resp="$(req POST "/api/omp/warnings/$warn_id/handle")"
  check "POST /api/omp/warnings/{id}/handle" 200 "$resp" '.data.handled' "true"
else
  echo "SKIP handle（无未处理预警，可能已被处理；重种后可再验）"
fi

echo "== OMS 出库：成功路径 =="
order_body="$(jq -n --argjson cid "$CUSTOMER_ID" --argjson wid "$WAREHOUSE_ID" --argjson pid "$PRODUCT_ID_SKU" '{
  customerId:$cid, warehouseId:$wid, channelCode:"USPS", channelType:"WAREHOUSE_LABEL",
  recipientName:"Tom", recipientCountry:"US", recipientState:"CA", recipientCity:"Los Angeles",
  recipientAddress:"1 Main St", recipientZip:"90210", currency:"USD",
  lines:[{productId:$pid, qty:1}]}')"
resp="$(req POST "/api/oms/outbound-orders?account=$OMS_ACCOUNT" "$order_body")"
order_id="$(echo "$resp" | sed '$d' | jq -r '.data.id // empty')"
check "POST /api/oms/outbound-orders 建单" 200 "$resp" '.code' "0"
resp="$(req POST "/api/oms/outbound-orders/$order_id/submit?account=$OMS_ACCOUNT")"
check "POST submit 成功（试算 6.5 ≤ 限制 100）" 200 "$resp" '.data.outcome' "SUBMITTED"
echo "  冒烟出库单 id=$order_id"

echo "== D0007：ORDER_LIMIT_EXCEEDED（HEAVY×2 试算 112 > 限制 100） =="
order_body="$(jq -n --argjson cid "$CUSTOMER_ID" --argjson wid "$WAREHOUSE_ID" --argjson pid "$PRODUCT_ID_HEAVY" '{
  customerId:$cid, warehouseId:$wid, channelCode:"USPS", channelType:"WAREHOUSE_LABEL",
  recipientName:"Tom", recipientCountry:"US", recipientState:"CA", recipientCity:"Los Angeles",
  recipientAddress:"1 Main St", recipientZip:"90210", currency:"USD",
  lines:[{productId:$pid, qty:2}]}')"
resp="$(req POST "/api/oms/outbound-orders?account=$OMS_ACCOUNT" "$order_body")"
o2="$(echo "$resp" | sed '$d' | jq -r '.data.id')"
resp="$(req POST "/api/oms/outbound-orders/$o2/submit?account=$OMS_ACCOUNT")"
check "submit 被拦截" 400 "$resp" '.code' "ORDER_LIMIT_EXCEEDED"
echo "$resp" | sed '$d' | jq -r '"  明示文案: " + .message'

echo "== D0007：ORDERABLE_INSUFFICIENT（客户二 HEAVY×1 试算 34 > 可下单 10） =="
order_body="$(jq -n --argjson cid "$CUSTOMER2_ID" --argjson wid "$WAREHOUSE_ID" --argjson pid "$PRODUCT_ID_HEAVY2" '{
  customerId:$cid, warehouseId:$wid, channelCode:"USPS", channelType:"WAREHOUSE_LABEL",
  recipientName:"Tom", recipientCountry:"US", recipientState:"CA", recipientCity:"Los Angeles",
  recipientAddress:"1 Main St", recipientZip:"90210", currency:"USD",
  lines:[{productId:$pid, qty:1}]}')"
resp="$(req POST "/api/oms/outbound-orders?account=$OMS_ACCOUNT2" "$order_body")"
o3="$(echo "$resp" | sed '$d' | jq -r '.data.id')"
resp="$(req POST "/api/oms/outbound-orders/$o3/submit?account=$OMS_ACCOUNT2")"
check "submit 被拦截" 400 "$resp" '.code' "ORDERABLE_INSUFFICIENT"
echo "$resp" | sed '$d' | jq -r '"  明示文案: " + .message'

echo "== WMS 列表 =="
resp="$(req GET "/api/wms/inbound-orders?warehouseId=$WAREHOUSE_ID")"
check "GET /api/wms/inbound-orders 含种子入库单" 200 "$resp" \
  "[.data[] | select(.id==$INBOUND_ID)] | length" "1"
resp="$(req GET "/api/wms/outbound-orders/processing-queue?warehouseId=$WAREHOUSE_ID")"
check "GET /api/wms/outbound-orders/processing-queue 含刚提交单" 200 "$resp" \
  "[.data[] | select(.order.id==$order_id)] | length" "1"

if [ "$FAIL" = "0" ]; then
  echo "SMOKE ALL PASS"
else
  echo "SMOKE FAILED"
  exit 1
fi
