import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 91 轮 · 深挖四轮黑盒腿（backend/README §123 + frontend/README §95）。
 * ① 账单审计：通用费用记录生成账单后走审核→他客户确认 404→本客户
 *    确认→全额核销，另单废弃；四动作审计按 action+targetId 回读断言
 *    actorType 与 detail（docNo/核销金额）。
 * ② 跨客户确认：客户二令牌确认演示客户账单 404、状态仍对账中。
 * ③ 凭证引用：充值带 voucherRef 落单列表回读一致；同键同凭证重试
 *    回原单、同键异凭证 409（凭证参与幂等指纹，backend §122）。
 * 造景：财务员工经 REST 建角色（OMP-10.1.7/10.1.1）+ 员工后本人令牌
 * 记通用费用（同第 51 轮口径）；账单动作走 QA 员工令牌（同 wp09 卷）。
 * 金额均为 0.01 dummy；充值单收尾 OMP 驳回清理不入账。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const FIN_PW = 'R91Fin!2345';

let finTok: string | undefined;

async function financeToken(world: FleexWorld): Promise<string> {
  if (finTok) return finTok;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R91财务角色-${RUN}`,
      ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R91 财务角色');
  const account = `r91fin${RUN.toLowerCase()}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    {
      account,
      name: 'R91财务员工',
      password: FIN_PW,
      roleId: (roleRes.body.data as any).id,
    },
    admin,
  );
  mustOk(empRes, '建 R91 财务员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: FIN_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R91 财务员工登录 HTTP ${login.status}`);
  finTok = body.data.token as string;
  return finTok;
}

/** 记一笔 0.01 通用费用并生成账单，回账单本体。 */
async function makeBill(world: FleexWorld, remark: string): Promise<any> {
  const rec = await world.client.request(
    'POST',
    '/api/omp/generic-fee-records',
    { customerId: CID, amount: 0.01, currency: 'USD', remark },
    await financeToken(world),
  );
  mustOk(rec, '记通用费用（账单造景）');
  const bill = await world.client.request(
    'POST',
    '/api/omp/bills',
    {
      customerId: CID,
      feeDocIds: [],
      genericFeeRecordIds: [(rec.body.data as any).id],
    },
    await employeeToken(),
  );
  mustOk(bill, '生成账单（审计造景）');
  return bill.body.data;
}

async function auditRows(
  world: FleexWorld,
  action: string,
  billId: number,
): Promise<any[]> {
  const res = await world.client.listAuditLogs({
    action,
    targetType: 'Bill',
    targetId: billId,
    size: 50,
  });
  mustOk(res, `审计回读 ${action}`);
  return (res.body.data as any).items as any[];
}

Then(
  '账单审计留痕与跨客户确认语义正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const bill = await makeBill(this, `R91-AUDIT-${RUN}`);
    const billId = bill.id as number;
    const docNo = String(bill.docNo);
    assert.ok(docNo, '账单应回 docNo');

    // 审核 → 对账中，BILL_AUDITED 留痕（EMPLOYEE + docNo）
    mustOk(await this.client.auditBill(billId), '审核账单');
    const audited = await auditRows(this, 'BILL_AUDITED', billId);
    assert.equal(audited.length, 1, `BILL_AUDITED 应恰一条：${audited.length}`);
    assert.equal(audited[0].actorType, 'EMPLOYEE');
    assert.ok(String(audited[0].detail).includes(`docNo=${docNo}`),
      `BILL_AUDITED detail 应含 docNo：${audited[0].detail}`);

    // 他客户确认：404 不泄露存在性，账单仍对账中、无确认留痕
    const cross = await this.client.omsConfirmBill(A2, billId);
    assert.equal(cross.status, 404,
      `他客户确认账单应 404，实际 ${cross.status}：${JSON.stringify(cross.body)}`);
    const afterCross = await this.client.getBill(billId);
    mustOk(afterCross, '跨客户确认后回读账单');
    assert.equal((afterCross.body.data as any).status, 'RECONCILING',
      '他客户确认不得改变账单状态');
    assert.equal((await auditRows(this, 'BILL_CONFIRMED', billId)).length, 0,
      '他客户确认不得落 BILL_CONFIRMED 留痕');

    // 本客户确认 → 已对账，BILL_CONFIRMED 留痕（CUSTOMER + 本人账号）
    mustOk(await this.client.omsConfirmBill(A, billId), '本客户确认账单');
    const confirmed = await auditRows(this, 'BILL_CONFIRMED', billId);
    assert.equal(confirmed.length, 1, `BILL_CONFIRMED 应恰一条：${confirmed.length}`);
    assert.equal(confirmed[0].actorType, 'CUSTOMER');
    assert.equal(confirmed[0].actorAccount, A);
    assert.ok(String(confirmed[0].detail).includes(`docNo=${docNo}`));

    // 全额核销 → BILL_WRITTEN_OFF 留痕含核销金额
    const detail = await this.client.getBill(billId);
    mustOk(detail, '核销前账单详情');
    const total = Number((detail.body.data as any).totalAmount);
    assert.ok(total > 0, `账单总额应为正：${total}`);
    mustOk(await this.client.writeOffBill(billId, total), '全额核销账单');
    const writtenOff = await auditRows(this, 'BILL_WRITTEN_OFF', billId);
    assert.equal(writtenOff.length, 1, `BILL_WRITTEN_OFF 应恰一条：${writtenOff.length}`);
    assert.equal(writtenOff[0].actorType, 'EMPLOYEE');
    assert.ok(String(writtenOff[0].detail).includes('amount='),
      `BILL_WRITTEN_OFF detail 应含核销金额：${writtenOff[0].detail}`);

    // 另单废弃 → BILL_DISCARDED 留痕
    const bill2 = await makeBill(this, `R91-DISCARD-${RUN}`);
    mustOk(await this.client.discardBill(bill2.id), '废弃账单');
    const discarded = await auditRows(this, 'BILL_DISCARDED', bill2.id);
    assert.equal(discarded.length, 1, `BILL_DISCARDED 应恰一条：${discarded.length}`);
    assert.equal(discarded[0].actorType, 'EMPLOYEE');
    assert.ok(String(discarded[0].detail).includes(`docNo=${bill2.docNo}`));
  },
);

Then(
  '充值凭证引用语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const serialNo = `R91-VOUCHER-${RUN}`;
    const voucherRef = `voucher/r91-${RUN.toLowerCase()}.png`;
    const key = `r91-voucher-${RUN.toLowerCase()}`;
    const payload = { currency: 'USD', amount: 0.01, serialNo, voucherRef };
    const ids: number[] = [];
    try {
      const first = await this.client.submitRechargeIdempotent(A, CID, payload, key);
      mustOk(first, '带凭证引用充值');
      const firstId = (first.body.data as any).id as number;
      ids.push(firstId);
      assert.equal((first.body.data as any).voucherRef, voucherRef,
        '充值响应应回读凭证引用');

      // 列表回读凭证引用一致、按流水号恰一单
      const list = await this.client.get(
        `/api/oms/billing/recharges?customerId=${CID}`, await omsToken(A));
      mustOk(list, 'OMS 充值列表回查');
      const rows = (list.body.data as any[]).filter((r) => r.serialNo === serialNo);
      assert.equal(rows.length, 1, '带凭证充值按流水号应恰一单');
      assert.equal(rows[0].voucherRef, voucherRef, '列表凭证引用应与提交一致');

      // 同键同凭证重试回原单；同键异凭证 409（凭证参与幂等指纹）
      const retry = await this.client.submitRechargeIdempotent(A, CID, payload, key);
      mustOk(retry, '同键同凭证重试充值');
      assert.equal((retry.body.data as any).id, firstId, '重试应回原单 id');
      const conflict = await this.client.submitRechargeIdempotent(
        A, CID, { ...payload, voucherRef: `voucher/r91-other-${RUN.toLowerCase()}.png` }, key);
      assert.equal(conflict.status, 409,
        `同键异凭证应 409，实际 ${conflict.status}：${JSON.stringify(conflict.body)}`);
      assert.equal(conflict.body.code, 'DUPLICATE_CODE');
    } finally {
      for (const id of [...new Set(ids)]) {
        await this.client.rejectRecharge(id).catch(() => undefined);
      }
    }
  },
);
