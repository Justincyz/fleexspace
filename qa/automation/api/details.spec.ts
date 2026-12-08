import { test, expect, type APIRequestContext } from '@playwright/test';
import { loadSeedEnv } from '../lib/seed-env';
import { employeeToken, omsToken, bearerHeaders } from '../lib/auth';

/**
 * 行级详情端点联合复核（后端行级包 §20 + 前端接线后的真服务口径）：
 * 列表端点只回单头，行数据（预报/实收/已上架量、出库明细行/包裹行）
 * 经三详情端点取——本文件在真服务上验行数据与种子/造单实物一致，
 * 且 OMS 详情的跨客户守卫成立（403）。契约：WMS v1.0.5 / OMS v1.0.4。
 */
const seed = loadSeedEnv();
let empHeaders: Record<string, string>;
let omsHeaders: Record<string, string>;
let oms2Headers: Record<string, string>;

test.beforeAll(async () => {
  empHeaders = bearerHeaders(await employeeToken());
  omsHeaders = bearerHeaders(await omsToken(seed.OMS_ACCOUNT));
  oms2Headers = bearerHeaders(await omsToken(seed.OMS_ACCOUNT2));
});

/** 造一张已提交出库单（主客户 DEV-SKU-001 ×1，试算 6.5 必过提交门），回单 id。 */
async function createSubmittedOrder(request: APIRequestContext): Promise<number> {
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
  expect(create.status(), '建单应成功').toBe(200);
  const orderId = (await create.json()).data.id as number;
  const submit = await request.post(
    `/api/oms/outbound-orders/${orderId}/submit?account=${seed.OMS_ACCOUNT}`,
    { headers: omsHeaders },
  );
  expect(submit.status(), '提交应成功').toBe(200);
  return orderId;
}

test.describe('行级详情端点', () => {
  test('WMS 入库详情回行：种子入库单明细行预报量与实物一致', async ({ request }) => {
    const resp = await request.get(
      `/api/wms/inbound-orders/${seed.INBOUND_ID}?warehouseId=${seed.WAREHOUSE_ID}`,
      { headers: empHeaders },
    );
    expect(resp.status()).toBe(200);
    const { data } = await resp.json();
    expect(data.order.id).toBe(seed.INBOUND_ID);
    expect(Array.isArray(data.lines)).toBe(true);
    expect(data.lines.length).toBeGreaterThanOrEqual(1);
    const line = (data.lines as any[]).find((l) => l.productId === seed.PRODUCT_ID_SKU);
    expect(line, '明细行应含种子产品 DEV-SKU-001').toBeTruthy();
    expect(line.forecastQty).toBe(5); // 种子口径：DEV-TRK-001 预报 ×5（dev-demo-dataset.md）
    expect(Array.isArray(data.discrepancies)).toBe(true);
  });

  test('OMS 出库详情回行，且跨客户账号查单 → 403 FORBIDDEN', async ({ request }) => {
    const orderId = await createSubmittedOrder(request);

    const resp = await request.get(
      `/api/oms/outbound-orders/${orderId}?account=${seed.OMS_ACCOUNT}`,
      { headers: omsHeaders },
    );
    expect(resp.status()).toBe(200);
    const { data } = await resp.json();
    expect(data.order.id).toBe(orderId);
    expect(data.lines.length).toBeGreaterThanOrEqual(1);
    expect(data.lines[0].sku).toBe('DEV-SKU-001');
    expect(data.lines[0].requestedQty).toBe(1);
    expect(Array.isArray(data.parcels)).toBe(true);

    const cross = await request.get(
      `/api/oms/outbound-orders/${orderId}?account=${seed.OMS_ACCOUNT2}`,
      { headers: oms2Headers },
    );
    expect(cross.status(), '客户二账号查主客户单据应被守卫拦截').toBe(403);
    expect((await cross.json()).code).toBe('FORBIDDEN');
  });

  test('WMS 出库详情回行：同一单在仓库侧可见明细行', async ({ request }) => {
    const orderId = await createSubmittedOrder(request);

    const resp = await request.get(
      `/api/wms/outbound-orders/${orderId}?warehouseId=${seed.WAREHOUSE_ID}`,
      { headers: empHeaders },
    );
    expect(resp.status()).toBe(200);
    const { data } = await resp.json();
    expect(data.order.id).toBe(orderId);
    expect(data.lines.length).toBeGreaterThanOrEqual(1);
    expect(data.lines[0].requestedQty).toBe(1);
    expect(Array.isArray(data.parcels)).toBe(true);
  });
});
