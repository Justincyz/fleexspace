#!/usr/bin/env bash
# ============================================================
# webhook-stub-setup.sh — QA 预警 webhook 假端点的本地证书设施
# （第 30 轮预警模块核验引入，2026-12-09）
#
# 为什么需要：预警规则的 webhook 地址校验只收 https://，后端发送器
# （HttpWecomWebhookTransport）走 JDK HttpClient 默认 SSL 上下文。
# 要在黑盒口径下实证 errcode 判定（0 成功 / 93000 等失败原文），假端点
# 必须是后端 JVM 信任的 HTTPS 端点——本脚本生成一套**仅供本机 QA** 的
# 本地 CA + localhost 服务器证书，并把 CA 并入一份 truststore
# （= JDK 自带 cacerts 的副本 + 本地 CA，信任集只增不减，不削弱任何
# 既有信任）。后端启动时经 JAVA_TOOL_OPTIONS 指向该 truststore 即可。
#
# 产物目录（默认 /tmp/fleex-qa-webhook-stub，可用 FLEEX_QA_WEBHOOK_STUB_DIR 覆盖）：
#   ca.pem / ca-key.pem         本地 CA（私钥只留本机 /tmp，不入仓库）
#   server.pem / server-key.pem 假端点服务器证书（SAN: localhost / 127.0.0.1）
#   truststore.p12              JDK cacerts 副本 + 本地 CA（口令 changeit，
#                               与 JDK cacerts 默认口令一致）
# 幂等：产物齐全时直接退出 0。run-all.sh 在启动后端前调用本脚本。
# ============================================================
set -euo pipefail

STUB_DIR="${FLEEX_QA_WEBHOOK_STUB_DIR:-/tmp/fleex-qa-webhook-stub}"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
KEYTOOL="$JAVA_HOME/bin/keytool"
STOREPASS="changeit"

if [ -f "$STUB_DIR/ca.pem" ] && [ -f "$STUB_DIR/server.pem" ] \
   && [ -f "$STUB_DIR/server-key.pem" ] && [ -f "$STUB_DIR/truststore.p12" ]; then
  echo "[webhook-stub] 证书设施已就绪（$STUB_DIR），跳过生成"
  exit 0
fi

mkdir -p "$STUB_DIR"
cd "$STUB_DIR"

echo "[webhook-stub] 生成本地 CA …"
openssl req -x509 -newkey rsa:2048 -keyout ca-key.pem -out ca.pem \
  -days 3650 -nodes -subj "/CN=FleexQA Webhook Stub CA" 2>/dev/null

echo "[webhook-stub] 生成 localhost 服务器证书 …"
openssl req -newkey rsa:2048 -keyout server-key.pem -out server.csr \
  -nodes -subj "/CN=localhost" 2>/dev/null
printf 'subjectAltName=DNS:localhost,IP:127.0.0.1\n' > server-ext.cnf
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial \
  -out server.pem -days 3650 -extensions v3_req -extfile server-ext.cnf 2>/dev/null \
  || openssl x509 -req -in server.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial \
  -out server.pem -days 3650 -extfile server-ext.cnf 2>/dev/null

echo "[webhook-stub] 构建 truststore（JDK cacerts 副本 + 本地 CA）…"
cp "$JAVA_HOME/lib/security/cacerts" truststore.p12
"$KEYTOOL" -importcert -noprompt -trustcacerts -alias fleex-qa-webhook-stub-ca \
  -file ca.pem -keystore truststore.p12 -storetype PKCS12 -storepass "$STOREPASS" >/dev/null 2>&1

rm -f server.csr server-ext.cnf ca.srl
echo "[webhook-stub] 就绪：$STUB_DIR"
