import { test, expect, type APIRequestContext } from '@playwright/test';
import { loadSeedEnv } from '../lib/seed-env';
import { employeeToken, omsToken, bearerHeaders } from '../lib/auth';

/**
 * WMS 列表与队列分工：第 18 轮联合实跑场景（契约 WMS v1.0.5）。
 * 入库单列表含种子入库单；出库「处理队列 = 在途工作集」与「已出库列表」
 * 语义分工——刚提交（未出库）的单只进处理队列、不进已出库列表。
 * 鉴权：WMS 侧用员工令牌；造单/提交走 OMS 账号令牌（account 与令牌一致）。
 */
const seed = loadSeedEnv();
let headers: Record<string, string>;
let omsHeaders: Record<string, string>;

test.beforeAll(async () => {
  headers = bearerHeaders(await employeeToken());
  omsHeaders = bearerHeaders(await omsToken(seed.OMS_ACCOUNT));
});

async function getJson(request: APIRequestContext, path: string) {
  const resp = await request.get(path, { headers });
  expect(resp.status(), `GET ${path}`).toBe(200);
  return resp.json();
}

test.describe('WMS 入库单列表', () => {
  test('按仓列表含种子入库单，状态筛选命中', async ({ request }) => {
    const list = await getJson(request, `/api/wms/inbound-orders?warehouseId=${seed.WAREHOUSE_ID}`);
    expect((list.data as any[]).some((o) => o.id === seed.INBOUND_ID)).toBe(true);

    const filtered = await getJson(
      request,
      `/api/wms/inbound-orders?warehouseId=${seed.WAREHOUSE_ID}&status=PENDING_REVIEW`,
    );
    expect((filtered.data as any[]).some((o) => o.id === seed.INBOUND_ID)).toBe(true);
  });
});

test.describe('WMS 出库队列与已出库列表分工', () => {
  test('刚提交的单进处理队列、不进已出库列表（status=SHIPPED）', async ({ request }) => {
    // 造一张已提交单（试算 6.5，必过提交门）
    const create = await request.post(`/api/oms/outbound-orders?account=${seed.OMS_ACCOUNT}`, {
      headers: omsHeaders,
      data: {
        customerId: seed.CUSTOMER_ID,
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
        lines: [{ productId: seed.PRODUCT_ID_SKU, qty: 1 }],
      },
    });
    expect(create.status()).toBe(200);
    const orderId = (await create.json()).data.id as number;
    const submit = await request.post(
      `/api/oms/outbound-orders/${orderId}/submit?account=${seed.OMS_ACCOUNT}`,
      { headers: omsHeaders },
    );
    expect(submit.status()).toBe(200);

    const queue = await getJson(
      request,
      `/api/wms/outbound-orders/processing-queue?warehouseId=${seed.WAREHOUSE_ID}`,
    );
    expect(
      (queue.data as any[]).some((row) => row.order?.id === orderId || row.id === orderId),
      '处理队列应含刚提交单',
    ).toBe(true);

    const shipped = await getJson(
      request,
      `/api/wms/outbound-orders?warehouseId=${seed.WAREHOUSE_ID}&status=SHIPPED`,
    );
    expect(
      (shipped.data as any[]).some((row) => row.order?.id === orderId || row.id === orderId),
      '未出库的单不得出现在已出库列表',
    ).toBe(false);
  });
});
