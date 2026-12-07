import { loadSeedEnv } from './seed-env';

/**
 * 共享 REST 调用层：Playwright API 套件（api/）与 Cucumber step 定义
 * （regression/）共用同一份调用口径，禁止两边各写一套（AGENTS.md §6.3 同理）。
 *
 * 基于 Node 原生 fetch；Playwright 侧另在 api/ 里用其 request 上下文做
 * 套件本体（满足「Playwright request 上下文打真后端」的工程要求），
 * 本层供 Cucumber 与 Playwright 套件的造单/断言辅助共用。
 * 服务地址：FLEEX_API_BASE，默认 http://localhost:8080。
 * 鉴权维持联调骨架口径：X-Tenant-Id 头 + OMS account 参数。
 */
export interface ApiResult<T = any> {
  status: number;
  /** 后端统一信封 { code, message, data } 解析后的整体 JSON */
  body: { code?: string; message?: string; data?: T };
}

export class FleexClient {
  readonly base: string;
  readonly tenantId: number;

  constructor(base = process.env.FLEEX_API_BASE ?? 'http://localhost:8080') {
    this.base = base.replace(/\/$/, '');
    this.tenantId = loadSeedEnv().TENANT_ID;
  }

  async request<T = any>(method: string, path: string, jsonBody?: unknown): Promise<ApiResult<T>> {
    const resp = await fetch(`${this.base}${path}`, {
      method,
      headers: {
        'X-Tenant-Id': String(this.tenantId),
        ...(jsonBody !== undefined ? { 'Content-Type': 'application/json' } : {}),
      },
      body: jsonBody !== undefined ? JSON.stringify(jsonBody) : undefined,
    });
    const text = await resp.text();
    let body: ApiResult<T>['body'];
    try {
      body = JSON.parse(text);
    } catch {
      body = { message: text };
    }
    return { status: resp.status, body };
  }

  get<T = any>(path: string) {
    return this.request<T>('GET', path);
  }
  post<T = any>(path: string, jsonBody?: unknown) {
    return this.request<T>('POST', path, jsonBody);
  }

  // ---------- 领域辅助（造单口径与 scripts/dev-smoke.sh 一致） ----------

  /** OMS 建单请求体：收件人固定洛杉矶 90210（落种子方案分区 Z1）。 */
  outboundOrderBody(customerId: number, productId: number, qty: number) {
    const seed = loadSeedEnv();
    return {
      customerId,
      warehouseId: seed.WAREHOUSE_ID,
      channelCode: 'USPS',
      channelType: 'WAREHOUSE_LABEL',
      recipientName: 'Tom',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'Los Angeles',
      recipientAddress: '1 Main St',
      recipientZip: '90210',
      currency: 'USD',
      lines: [{ productId, qty }],
    };
  }

  createOutboundOrder(account: string, customerId: number, productId: number, qty: number) {
    return this.post(
      `/api/oms/outbound-orders?account=${encodeURIComponent(account)}`,
      this.outboundOrderBody(customerId, productId, qty),
    );
  }

  submitOutboundOrder(account: string, orderId: number) {
    return this.post(`/api/oms/outbound-orders/${orderId}/submit?account=${encodeURIComponent(account)}`);
  }
}
