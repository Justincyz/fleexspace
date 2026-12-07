import { test, expect, type APIRequestContext } from '@playwright/test';
import { loadSeedEnv } from '../lib/seed-env';
import { D0007_SCENARIOS } from '../fixtures/scenarios';

/**
 * OMS 出库提交门（D0007）：第 18 轮联合实跑核心场景，QA 第 15 轮方案②。
 * 对应用例库 TC-WP06-003（可下单金额校验）/ TC-WP06-004（限制下单金额）。
 * 场景数值坐标出处：database/seed/dev-demo-dataset.md「D0007 演示坐标」表
 * （fixtures/scenarios.ts 集中引用）。提交被拦截时断言三件事缺一不可：
 * HTTP 400 + 错误码 + message 明示试算金额与门槛金额（不许只弹笼统失败）。
 */
const seed = loadSeedEnv();
const headers = { 'X-Tenant-Id': String(seed.TENANT_ID) };

function orderBody(customerId: number, productId: number, qty: number) {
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

async function createOrder(
  request: APIRequestContext,
  account: string,
  customerId: number,
  productId: number,
  qty: number,
): Promise<number> {
  const resp = await request.post(`/api/oms/outbound-orders?account=${account}`, {
    headers,
    data: orderBody(customerId, productId, qty),
  });
  expect(resp.status(), '建单应成功').toBe(200);
  const body = await resp.json();
  expect(body.code).toBe('0');
  return body.data.id as number;
}

test.describe('OMS 建单 → 提交（D0007 提交门）', () => {
  test('成功路径：SKU ×1 试算 6.5 ≤ 限制/可下单 → SUBMITTED', async ({ request }) => {
    const id = await createOrder(request, seed.OMS_ACCOUNT, seed.CUSTOMER_ID, seed.PRODUCT_ID_SKU, 1);
    const resp = await request.post(`/api/oms/outbound-orders/${id}/submit?account=${seed.OMS_ACCOUNT}`, {
      headers,
    });
    expect(resp.status()).toBe(200);
    const body = await resp.json();
    expect(body.data.outcome).toBe('SUBMITTED');
  });

  test('ORDER_LIMIT_EXCEEDED：HEAVY ×2 试算 112 > 限制 100 → 400 + 错误码 + 金额明示', async ({ request }) => {
    const id = await createOrder(request, seed.OMS_ACCOUNT, seed.CUSTOMER_ID, seed.PRODUCT_ID_HEAVY, 2);
    const resp = await request.post(`/api/oms/outbound-orders/${id}/submit?account=${seed.OMS_ACCOUNT}`, {
      headers,
    });
    expect(resp.status()).toBe(400);
    const body = await resp.json();
    expect(body.code).toBe(D0007_SCENARIOS.limitExceeded.code);
    expect(body.message).toContain(D0007_SCENARIOS.limitExceeded.trial);
    expect(body.message).toContain(D0007_SCENARIOS.limitExceeded.limit);
  });

  test('ORDERABLE_INSUFFICIENT：客户二 HEAVY ×1 试算 34 > 可下单 10 → 400 + 错误码 + 金额明示', async ({
    request,
  }) => {
    const id = await createOrder(request, seed.OMS_ACCOUNT2, seed.CUSTOMER2_ID, seed.PRODUCT_ID_HEAVY2, 1);
    const resp = await request.post(
      `/api/oms/outbound-orders/${id}/submit?account=${seed.OMS_ACCOUNT2}`,
      { headers },
    );
    expect(resp.status()).toBe(400);
    const body = await resp.json();
    expect(body.code).toBe(D0007_SCENARIOS.orderableInsufficient.code);
    expect(body.message).toContain(D0007_SCENARIOS.orderableInsufficient.trial);
    expect(body.message).toContain(D0007_SCENARIOS.orderableInsufficient.orderable);
  });

  test('OMS 出库列表按账号隔离：主客户列表含刚建的单、客户二列表不含', async ({ request }) => {
    const id = await createOrder(request, seed.OMS_ACCOUNT, seed.CUSTOMER_ID, seed.PRODUCT_ID_SKU, 1);
    const mine = await request.get(`/api/oms/outbound-orders?account=${seed.OMS_ACCOUNT}`, { headers });
    expect(mine.status()).toBe(200);
    const mineBody = await mine.json();
    expect((mineBody.data as any[]).some((o) => o.id === id)).toBe(true);

    const other = await request.get(`/api/oms/outbound-orders?account=${seed.OMS_ACCOUNT2}`, { headers });
    expect(other.status()).toBe(200);
    const otherBody = await other.json();
    expect((otherBody.data as any[]).some((o) => o.id === id)).toBe(false);
  });

  test('OMS 出库列表未知账号 → 404 ACCOUNT_NOT_FOUND', async ({ request }) => {
    const resp = await request.get('/api/oms/outbound-orders?account=no-such-account', { headers });
    expect(resp.status()).toBe(404);
    const body = await resp.json();
    expect(body.code).toBe('ACCOUNT_NOT_FOUND');
  });
});
