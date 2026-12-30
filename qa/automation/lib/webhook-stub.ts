import * as https from 'node:https';
import * as fs from 'node:fs';
import * as path from 'node:path';

/**
 * 企业微信群机器人 webhook 假端点（第 30 轮预警模块核验引入）。
 *
 * 为什么是 HTTPS 且要证书设施：预警规则地址校验只收 https://，后端发送器
 * （HttpWecomWebhookTransport）走 JDK HttpClient 默认 SSL 上下文——假端点
 * 必须是后端 JVM 信任的 HTTPS 端点。证书设施由 webhook-stub-setup.sh 生成
 * （本地 CA + localhost 证书 + 并入 cacerts 副本的 truststore，只留本机
 * /tmp、不入仓库），run-all.sh 启动后端时经 JAVA_TOOL_OPTIONS 注入
 * truststore；本模块只负责用同一套服务器证书起 HTTPS 接收器。
 *
 * 行为按路径分档（与企微真实网关同形成败语义：HTTP 恒 200、成败看响应体
 * errcode——本模块不伪造「企微本身」，只提供可控的对端响应供判定链核验）：
 *   /ok          → { errcode: 0, errmsg: 'ok' }
 *   /invalid-key → { errcode: 93000, errmsg: 'invalid webhook url' }
 *   /freq        → { errcode: 45009, errmsg: 'api freq out of limit' }
 * 全部请求（含原始 body）记录在内存中供断言（聚合条数、内容、字节长度）。
 */
export interface StubRequest {
  path: string;
  body: string;
  at: number;
}

const STUB_DIR = process.env.FLEEX_QA_WEBHOOK_STUB_DIR ?? '/tmp/fleex-qa-webhook-stub';
export const WEBHOOK_STUB_PORT = Number(process.env.FLEEX_QA_WEBHOOK_STUB_PORT ?? 18443);
export const webhookStubUrl = (p: string) => `https://localhost:${WEBHOOK_STUB_PORT}${p}?key=qa30-stub-key`;

let server: https.Server | undefined;
const requests: StubRequest[] = [];

export function stubRequestsTo(pathPrefix: string): StubRequest[] {
  return requests.filter((r) => r.path.startsWith(pathPrefix));
}

export function clearStubRequests(): void {
  requests.length = 0;
}

export async function startWebhookStub(): Promise<void> {
  if (server) return;
  const keyFile = path.join(STUB_DIR, 'server-key.pem');
  const certFile = path.join(STUB_DIR, 'server.pem');
  if (!fs.existsSync(keyFile) || !fs.existsSync(certFile)) {
    throw new Error(
      `webhook 假端点证书缺失（${STUB_DIR}）：先执行 qa/automation/webhook-stub-setup.sh 生成`,
    );
  }
  server = https.createServer(
    { key: fs.readFileSync(keyFile), cert: fs.readFileSync(certFile) },
    (req, res) => {
      let data = '';
      req.on('data', (c) => (data += c));
      req.on('end', () => {
        requests.push({ path: req.url ?? '', body: data, at: Date.now() });
        let payload: Record<string, unknown> = { errcode: 0, errmsg: 'ok' };
        if ((req.url ?? '').startsWith('/v3/token')) {
          // 第 141 轮 Walmart 假端点：换短令牌成功，写面（库存/
          // 发货确认）恒回 200 体内 error 信封，验写面不假成功。
          payload = { accessToken: 'r141-qa-stub-token', tokenType: 'Bearer', expiresIn: 900 };
        } else if ((req.url ?? '').startsWith('/v3/')) {
          payload = {
            error: [{ code: 'INVALID_REQUEST', description: 'r141 stub write rejected' }],
          } as unknown as Record<string, unknown>;
        } else if ((req.url ?? '').startsWith('/invalid-key')) {
          payload = { errcode: 93000, errmsg: 'invalid webhook url' };
        } else if ((req.url ?? '').startsWith('/freq')) {
          payload = { errcode: 45009, errmsg: 'api freq out of limit' };
        }
        // 第 146 轮慢端点：/slow-ok 延迟 8s 回成功，制造推送发送窗口，
        // 供陈旧回写黑盒腿在窗口内标记已处理/改规则。
        const delay = (req.url ?? '').startsWith('/slow-') ? 8000 : 0;
        setTimeout(() => {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(payload));
        }, delay);
      });
    },
  );
  await new Promise<void>((resolve, reject) => {
    server!.once('error', reject);
    server!.listen(WEBHOOK_STUB_PORT, () => resolve());
  });
}

export async function stopWebhookStub(): Promise<void> {
  if (!server) return;
  const s = server;
  server = undefined;
  await new Promise<void>((resolve) => s.close(() => resolve()));
}
