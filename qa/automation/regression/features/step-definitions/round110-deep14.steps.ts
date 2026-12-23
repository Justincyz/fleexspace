import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import { mustOk } from './wp07.steps';

/**
 * 第 110 轮 · 深挖十四轮黑盒 REST 面（backend §140）。
 * ① 浮点 customerId：原文 JSON {"customerId":<他客户>.0} 建入库单
 *    须 403 FORBIDDEN 且不落单（§140 前守卫回 null 放行、Jackson
 *    截断落他客户）；本客户浮点写法放行建单并取消清理；
 *    query 前导零本客户不误拦、非法数值 403。
 * ② 互斥组：同物流费同组先存 MAX_AMOUNT，再存 PRIORITY 须 400
 *    明示且不落库；同模式第二条放行；异组异模式放行。
 * ③ 认领分页：隔离仓 12 单，size=10 两页 10+2、total=12，
 *    size=5 第三页 2 条，页间无重叠。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_ID = seed.PRODUCT_ID_SKU;

async function createInboundRaw(
  world: FleexWorld,
  customerIdJson: string,
  trackingNo: string,
): Promise<{ status: number; body: any }> {
  const token = await omsToken(A);
  const raw =
    `{"customerId":${customerIdJson},"warehouseId":${WH},` +
    `"arrivalType":"CARTON","trackingNo":"${trackingNo}",` +
    `"lines":[{"productId":${SKU_ID},"forecastQty":1}]}`;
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
  try {
    body = JSON.parse(text);
  } catch {
    body = { message: text };
  }
  return { status: resp.status, body };
}

Then('浮点 customerId 守卫语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  assert.notEqual(CID, CID2, '种子两客户 id 应不同');
  // 他客户浮点写法：403 FORBIDDEN 精确口径（不再接受 400 含糊拒绝）
  const crossTracking = `R110-FLOAT-CROSS-${RUN}`;
  const cross = await createInboundRaw(this, `${CID2}.0`, crossTracking);
  assert.equal(cross.status, 403, `浮点他客户应 403，实际 ${cross.status}：${JSON.stringify(cross.body)}`);
  assert.equal(cross.body.code, 'FORBIDDEN');
  const list = await this.client.omsInboundList(A2, { keyword: crossTracking, size: 50 });
  mustOk(list, '他客户入库列表回查');
  assert.equal((list.body.data as any).total, 0, '浮点越权不得在他客户名下落单');

  // 本客户浮点写法：放行建单（守卫数值归一不误拦），取消清理
  const ownTracking = `R110-FLOAT-OWN-${RUN}`;
  const own = await createInboundRaw(this, `${CID}.0`, ownTracking);
  assert.equal(own.status, 200, `浮点本客户应放行，实际 ${own.status}：${JSON.stringify(own.body)}`);
  mustOk(await this.client.cancelInboundOrderOms(A, own.body.data.id), '清理 R110 入库单');

  // query 前导零本客户不误拦；非法数值同越权口径 403
  const token = await omsToken(A);
  const flows = async (cid: string) => {
    const resp = await fetch(
      `${this.client.base}/api/oms/billing/flows?customerId=${cid}`,
      { headers: { Authorization: `Bearer ${token}` } },
    );
    return { status: resp.status, body: (await resp.json().catch(() => ({}))) as any };
  };
  const padded = await flows(`0${CID}`);
  assert.equal(padded.status, 200, `前导零本客户 query 应放行，实际 ${padded.status}`);
  const illegal = await flows('abc');
  assert.equal(illegal.status, 403, `非法数值 query 应 403，实际 ${illegal.status}`);
  assert.equal(illegal.body.code, 'FORBIDDEN');
});

Then('互斥组模式一致性语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const freight = await this.client.createFreightDirect({
    name: `R110物流费-${RUN}`,
    channelCode: `R110-${RUN}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R110 物流费');
  const freightId = (freight.body.data as any).id as number;
  const group = `R110G-${RUN}`;
  const save = (name: string, mutexGroup: string, mutexMode: string, seq: number) =>
    this.client.saveSurcharge({
      freightId,
      name,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1.5,
      sortOrder: seq,
      mutexGroup,
      mutexSeq: seq,
      mutexMode,
    });

  mustOk(await save(`R110互斥甲-${RUN}`, group, 'MAX_AMOUNT', 1), '同组首条 MAX_AMOUNT');
  // 同组异模式：400 明示且不落库
  const bad = await save(`R110互斥乙-${RUN}`, group, 'PRIORITY', 2);
  assert.equal(bad.status, 400, `同组异模式应 400，实际 ${bad.status}：${JSON.stringify(bad.body)}`);
  assert.ok(
    String(bad.body?.message ?? '').includes('互斥'),
    `拦截文案应明示互斥，实际「${bad.body?.message}」`,
  );
  let views = (await this.client.listFreightSurcharges(freightId)).body.data as any[];
  assert.equal(views.length, 1, '异模式拦截后不得落库');
  // 同组同模式放行；异组异模式放行
  mustOk(await save(`R110互斥丙-${RUN}`, group, 'MAX_AMOUNT', 2), '同组同模式第二条');
  mustOk(await save(`R110互斥丁-${RUN}`, `${group}X`, 'PRIORITY', 1), '异组 PRIORITY');
  views = (await this.client.listFreightSurcharges(freightId)).body.data as any[];
  assert.equal(views.length, 3, '同模式与异组均应落库恰三条');
});

Then('认领台账分页语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const code = `R110C${RUN}`;
  const w = await this.client.createWarehouse({
    code,
    name: `R110 认领分页仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R110 隔离仓');
  const warehouseId = w.body.data.id as number;
  const zp = await this.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await this.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  const posLoc = lp.body.data.id as number;

  const tracks: string[] = [];
  for (let i = 1; i <= 12; i += 1) {
    const track = `R110-CLAIM-${RUN}-${String(i).padStart(2, '0')}`;
    tracks.push(track);
    mustOk(
      await this.client.createClaim({ warehouseId, trackingNo: track, stagingLocationId: posLoc }),
      `建认领单 ${i}`,
    );
  }

  const page0 = await this.client.listWmsClaims({ warehouseId, page: 0, size: 10 });
  mustOk(page0, '认领第一页');
  assert.equal((page0.body.data as any).total, 12, '总数应 12');
  const items0 = (page0.body.data as any).items as any[];
  assert.equal(items0.length, 10, '第一页应 10 条');
  const page1 = await this.client.listWmsClaims({ warehouseId, page: 1, size: 10 });
  mustOk(page1, '认领第二页');
  const items1 = (page1.body.data as any).items as any[];
  assert.equal(items1.length, 2, '第二页应 2 条');
  const seen = [...items0, ...items1].map((i) => i.trackingNo).sort();
  assert.deepEqual(seen, [...tracks].sort(), '两页并集应恰为 12 单无重叠无遗漏');

  const small = await this.client.listWmsClaims({ warehouseId, page: 2, size: 5 });
  mustOk(small, '认领 size=5 第三页');
  assert.equal(((small.body.data as any).items as any[]).length, 2, 'size=5 第三页应 2 条');
  assert.equal((small.body.data as any).total, 12, '改每页条数总数不变');
});
