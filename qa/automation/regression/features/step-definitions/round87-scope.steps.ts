import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 87 轮 · OMS 跨客户 customerId 自报守卫 step 定义
 * （backend/README §121，TokenAuthFilter OMS 面）。
 * ① query：演示客户令牌自报客户二 id 读流水 403 FORBIDDEN，
 *    反向同理；各自本客户 id 200 分页视图正常。
 * ② body：数值型他客户 id 建入库单 403 且他客户列表按专属
 *    跟踪号查无落单；本客户 id 建单 200（body 回放完整），
 *    随后 OMS 取消清理。
 * ③ 变形探针：body 数字串他客户 id 应 403；浮点形态
 *    （<id>.0，JS 序列化会丢 .0 故原文拼 JSON）不得绕过——
 *    拒绝（403/400 均可，下游类型校验亦为合法拒绝）且不落单，
 *    若建单成功即守卫绕过缺陷。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_ID = seed.PRODUCT_ID_SKU;

function assertForbidden(res: { status: number; body: any }, label: string): void {
  assert.equal(res.status, 403,
    `${label} 应 403，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'FORBIDDEN', `${label} 错误码应 FORBIDDEN`);
  assert.ok(String(res.body.message ?? '').includes('customerId'),
    `${label} 文案应明示 customerId，实际「${res.body.message}」`);
}

/** 他客户 OMS 入库列表按专属跟踪号应查无落单（守卫拦截不落单实证）。 */
async function assertNoInbound(world: FleexWorld, trackingNo: string): Promise<void> {
  const list = await world.client.omsInboundList(A2, { keyword: trackingNo, size: 50 });
  mustOk(list, '他客户入库列表回查');
  assert.equal((list.body.data as any).total, 0,
    `跟踪号 ${trackingNo} 不得在他客户名下落单，total 实际 ${(list.body.data as any).total}`);
}

/** 原文 JSON body 建入库单（变形探针用，绕开 JS 数字序列化归一）。 */
async function createInboundRaw(
  world: FleexWorld, customerIdJson: string, trackingNo: string,
): Promise<{ status: number; body: any }> {
  const token = await omsToken(A);
  const raw = `{"customerId":${customerIdJson},"warehouseId":${WH},`
    + `"arrivalType":"CARTON","trackingNo":"${trackingNo}",`
    + `"lines":[{"productId":${SKU_ID},"forecastQty":1}]}`;
  const resp = await fetch(
    `${world.client.base}/api/oms/inbound-orders?account=${encodeURIComponent(A)}`,
    {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: raw,
    },
  );
  const text = await resp.text();
  let body: any;
  try { body = JSON.parse(text); } catch { body = { message: text }; }
  return { status: resp.status, body };
}

Then('OMS query 跨客户守卫正确', async function (this: FleexWorld) {
  assert.notEqual(CID, CID2, '种子两客户 id 应不同，跨客户探针才可判别');

  // 演示客户令牌自报客户二 id 读流水 → 403（修复前 200 泄漏他客户流水）
  assertForbidden(await this.client.omsFlowsPage(A, CID2), '演示客户 query 自报他客户流水');
  // 反向：客户二令牌自报演示客户 id → 403
  assertForbidden(await this.client.omsFlowsPage(A2, CID), '客户二 query 自报他客户流水');

  // 本客户 id 不受影响：双向各自 200 分页视图
  const own = await this.client.omsFlowsPage(A, CID);
  mustOk(own, '演示客户 query 本客户流水');
  assert.ok(Array.isArray((own.body.data as any).items), '本客户流水应为分页视图');
  const own2 = await this.client.omsFlowsPage(A2, CID2);
  mustOk(own2, '客户二 query 本客户流水');
  assert.ok(Array.isArray((own2.body.data as any).items), '客户二本客户流水应为分页视图');
});

Then('OMS body 跨客户守卫正确', async function (this: FleexWorld) {
  const crossTracking = `R87-BODY-CROSS-${RUN}`;
  const cross = await this.client.createInboundOrder(A, {
    customerId: CID2,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: crossTracking,
    lines: [{ productId: SKU_ID, forecastQty: 1 }],
  });
  assertForbidden(cross, '演示客户 body 自报他客户建入库单');
  await assertNoInbound(this, crossTracking);

  // 本客户 body 建单正常（守卫读 body 后回放，下游字节完整）
  const ownTracking = `R87-BODY-OWN-${RUN}`;
  const own = await this.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: ownTracking,
    lines: [{ productId: SKU_ID, forecastQty: 1 }],
  });
  mustOk(own, '演示客户 body 本客户建入库单');
  const ownId = (own.body.data as any).id as number;
  assert.ok(ownId > 0, '本客户建单应回单据 id');
  mustOk(await this.client.cancelInboundOrderOms(A, ownId), '清理本客户 R87 入库单');
});

Then('OMS body 变形跨客户不得绕过', async function (this: FleexWorld) {
  // 数字串形态："<他客户 id>" 守卫解析后仍 403
  const strTracking = `R87-BODY-STR-${RUN}`;
  assertForbidden(
    await createInboundRaw(this, `"${CID2}"`, strTracking),
    '演示客户 body 数字串他客户建入库单',
  );
  await assertNoInbound(this, strTracking);

  // 浮点形态：<他客户 id>.0 不得绕过（拒绝且不落单；成功即缺陷）
  const floatTracking = `R87-BODY-FLOAT-${RUN}`;
  const floatRes = await createInboundRaw(this, `${CID2}.0`, floatTracking);
  assert.notEqual(floatRes.status, 200,
    `浮点形态他客户 id 不得建单成功，实际 ${floatRes.status}：${JSON.stringify(floatRes.body)}`);
  assert.ok([400, 403].includes(floatRes.status),
    `浮点形态应被拒绝（400/403），实际 ${floatRes.status}：${JSON.stringify(floatRes.body)}`);
  await assertNoInbound(this, floatTracking);
});
