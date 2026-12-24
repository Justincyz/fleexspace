import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import { trustDeviceForAccountId, trustDeviceForAdminAccount } from '../../../lib/db';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loginOms } from '../../../lib/auth';
import { mustOk } from './wp07.steps';
import { ensureDefectiveStockState } from './wp04.steps';

/**
 * 第 111 轮 · 深挖十五轮黑盒 REST 面（backend/README §141）。
 * 造景全走 REST：隔离仓（正品/次品区位、无报价方案）+ 场景产品，
 * 断言均为场景内定量（非黄金值）：
 * ① 同请求同 lineId 两条各 10（预报 10）累计超收整单 400 且
 *    实收不落账；空 lines 收货 400 且单据不推进。
 * ② 散件 5 + 分箱 5 混收，结束收货后上架计划总量恰 10。
 * ③ 退件次品 5 申请销毁待审批期间，次品处置（次品入库）409
 *    互斥拦截；审批销毁后次品净额 0（报表/库存面回读）。
 * ④ 库存 15 申请 20 截断确认后，另一单锁走 10 使可用降至 5，
 *    原单重提须再次 TRUNCATION_CONFIRMATION_REQUIRED（可用 5
 *    明示）而非静默按 5 成单；再确认后成单量恰 5。
 * ⑤ 两隔离仓各上架 7，子账号范围仅仓 A：库存分析/库龄分析
 *    只回仓 A 行合计 7，指定仓 B 回空集。
 * ⑥ 无方案仓入库上架产生无币种 UNBILLED 费用单后，OMP/OMS
 *    看板 fee_unbilled_by_currency 200 且无 null 币种行；新建
 *    未审核账单后 OMS bill_unwritten_off 不变、OMP 按币种增额。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const TENANT = seed.TENANT_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';
const RUN = Date.now().toString(36).toUpperCase();
const SUB_PW = 'Sub#8wR3kPz9';
let seq = 0;

interface IsoCtx {
  warehouseId: number;
  posLoc: number;
  defLoc: number;
}

async function buildIso(world: FleexWorld, tag: string): Promise<IsoCtx> {
  seq += 1;
  const code = `R111${tag}${RUN}${seq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `R111 隔离仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R111 隔离仓');
  const warehouseId = w.body.data.id as number;
  const zp = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await world.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  const zd = await world.client.createZone(warehouseId, `${code}-ZD`, 'DEFECTIVE');
  mustOk(zd, '建次品区');
  const ld = await world.client.createLocation(zd.body.data.id, `${code}-KW02`);
  mustOk(ld, '建次品位');
  return { warehouseId, posLoc: lp.body.data.id, defLoc: ld.body.data.id };
}

async function buildProduct(world: FleexWorld, sku: string, acct = A, cid = CID): Promise<number> {
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const res = await world.client.createOmsProduct(acct, cid, { sku, name: `R111 产品 ${sku}`, ...dims });
  mustOk(res, `建产品 ${sku}`);
  const pid = res.body.data.id as number;
  mustOk(await world.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
  return pid;
}

async function approvedInbound(
  world: FleexWorld,
  ctx: IsoCtx,
  pid: number,
  forecastQty: number,
  acct = A,
  cid = CID,
): Promise<{ inboundId: number; lineId: number }> {
  const created = await world.client.createInboundOrder(acct, {
    customerId: cid,
    warehouseId: ctx.warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R111-IN-${RUN}-${++seq}`,
    lines: [{ productId: pid, forecastQty }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(acct, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  return { inboundId, lineId };
}

async function putawayAll(world: FleexWorld, ctx: IsoCtx, inboundId: number): Promise<number> {
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  let planned = 0;
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      planned += line.plannedQty;
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(await world.client.completePutawayLine(po.id, line.id, ctx.posLoc, rest), '完成上架');
      }
    }
  }
  return planned;
}

async function stockPutaway(world: FleexWorld, ctx: IsoCtx, pid: number, qty: number, acct = A, cid = CID) {
  const { inboundId, lineId } = await approvedInbound(world, ctx, pid, qty, acct, cid);
  mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  const planned = await putawayAll(world, ctx, inboundId);
  assert.equal(planned, qty, `上架计划应恰 ${qty}`);
}

Then('收货重复行与空收货语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'A');
  const pid = await buildProduct(this, `R111-SKU-A-${RUN}`);
  const { inboundId, lineId } = await approvedInbound(this, ctx, pid, 10);

  // 同一行两条各 10：累计 20 > 预报 10，超收开关默认关须整单拒绝
  const dup = await this.client.receiveInbound(inboundId, [
    { lineId, qty: 10 },
    { lineId, qty: 10 },
  ]);
  assert.equal(dup.status, 400, `重复行累计超收应 400，实际 ${dup.status}：${JSON.stringify(dup.body)}`);
  const detail = await this.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '拒收后入库详情');
  assert.equal((detail.body.data as any).lines[0].receivedQty, 0, '被拒收货不得部分落账');

  // 空 lines 收货拒绝，单据不推进到收货中
  const empty = await this.client.receiveInbound(inboundId, []);
  assert.equal(empty.status, 400, `空收货应 400，实际 ${empty.status}：${JSON.stringify(empty.body)}`);
  const detail2 = await this.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail2, '空收货后入库详情');
  assert.notEqual(
    (detail2.body.data as any).order?.status ?? (detail2.body.data as any).status,
    'RECEIVING',
    '空收货不得把单据推进到收货中',
  );

  // 正常收货仍放行（拦截不误伤）
  mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty: 10 }]), '正常收货放行');
  await putawayAll(this, ctx, inboundId);
});

Then('混收上架计划语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'B');
  const pid = await buildProduct(this, `R111-SKU-B-${RUN}`);
  const { inboundId, lineId } = await approvedInbound(this, ctx, pid, 10);

  mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty: 5 }]), '散件收货 5');
  mustOk(
    await this.client.receiveBox(inboundId, `R111-BOX-${RUN}`, pid, 5, {
      boxBarcode: `R111-BOXBC-${RUN}`,
    }),
    '分箱收货 5',
  );
  const planned = await putawayAll(this, ctx, inboundId);
  assert.equal(planned, 10, `散件 5 + 分箱 5 上架计划总量应恰 10，实际 ${planned}`);
});

Then('销毁互斥语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'C');
  const pid = await buildProduct(this, `R111-SKU-C-${RUN}`);
  const created = await this.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: ctx.warehouseId,
    trackingNo: `R111-RT-${RUN}-${++seq}`,
    fba: false,
    lines: [{ productId: pid, forecastQty: 5 }],
  });
  mustOk(created, '建退件单');
  const returnId = created.body.data.id as number;
  const lines = await this.client.omsReturnLines(A, returnId);
  mustOk(lines, '退件行');
  const lineId = (lines.body.data as any[])[0].id as number;
  mustOk(await this.client.registerReturnArrival(returnId), '登记到仓');
  mustOk(await this.client.countReturn(returnId, lineId, 0, 5), '清点次品 5');
  mustOk(await this.client.closeReturnCounting(returnId, true), '结束清点');

  const audit = await this.client.requestDestruction(returnId, lineId, ctx.defLoc, true);
  mustOk(audit, '申请销毁');
  const auditId = audit.body.data.id as number;

  // 待审批销毁期间次品处置须互斥拦截
  const code = await ensureDefectiveStockState(this);
  const blocked = await this.client.processReturnDefective(returnId, lineId, code, {
    locationId: ctx.defLoc,
  });
  assert.equal(
    blocked.status,
    409,
    `待审批销毁期间次品处置应 409，实际 ${blocked.status}：${JSON.stringify(blocked.body)}`,
  );

  // 审批销毁正常执行，不留 phantom 次品库存
  mustOk(await this.client.approveDestruction(auditId), '审批销毁');
  const age = await this.client.ompAgeAnalysis({
    customerId: CID,
    warehouseId: ctx.warehouseId,
    productId: pid,
  });
  mustOk(age, '销毁后库龄分析回读');
  assert.equal((age.body.data as any).totals.totalQty, 0, '销毁后该产品库存净额应 0');
});

Then('截断重确认语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'D');
  const pid = await buildProduct(this, `R111-SKU-D-${RUN}`);
  await stockPutaway(this, ctx, pid, 15);

  const created = await this.client.createOutboundOrderIn(A, CID, ctx.warehouseId, pid, 20);
  mustOk(created, '建出库单申请 20');
  const orderId = created.body.data.id as number;
  const first = await this.client.submitOutboundOrder(A, orderId);
  mustOk(first, '首次提交');
  assert.equal((first.body.data as any).outcome, 'TRUNCATION_CONFIRMATION_REQUIRED');
  assert.equal((first.body.data as any).truncations[0].availableQty, 15, '首次截断可用应 15');
  mustOk(await this.client.confirmTruncation(A, orderId), '确认截断（按可用 15）');

  // 另一单锁走 10，可用降至 5
  const other = await this.client.createOutboundOrderIn(A, CID, ctx.warehouseId, pid, 10);
  mustOk(other, '建第二单申请 10');
  const otherId = other.body.data.id as number;
  const otherSubmit = await this.client.submitOutboundOrder(A, otherId);
  mustOk(otherSubmit, '第二单提交');
  assert.equal((otherSubmit.body.data as any).outcome, 'SUBMITTED', '第二单应成单锁走 10');

  // 原单重提：可用 5 < 确认成单量 15，须重新确认而非静默按 5 成单
  const resubmit = await this.client.submitOutboundOrder(A, orderId);
  mustOk(resubmit, '原单重提');
  assert.equal(
    (resubmit.body.data as any).outcome,
    'TRUNCATION_CONFIRMATION_REQUIRED',
    `可用再降须重确认，实际 ${JSON.stringify(resubmit.body.data)}`,
  );
  assert.equal((resubmit.body.data as any).truncations[0].availableQty, 5, '重确认可用应明示 5');

  mustOk(await this.client.confirmTruncation(A, orderId), '再次确认截断（按可用 5）');
  const final = await this.client.submitOutboundOrder(A, orderId);
  mustOk(final, '再确认后提交');
  assert.equal((final.body.data as any).outcome, 'SUBMITTED');
  const view = await this.client.omsOrderView(A, orderId);
  mustOk(view, '出库单视图');
  assert.equal((view.body.data as any).lines[0].confirmedQty, 5, '成单量应恰 5');
  assert.equal((view.body.data as any).lines[0].requestedQty, 20, '申请量留痕 20');
});

Then('OMS 报表仓库收窄语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const ctxA = await buildIso(this, 'E');
  const ctxB = await buildIso(this, 'F');
  // 隔离客户可用仓含两仓（生效集合 = 子账号范围 ∩ 客户可用仓）
  const admin = `r111adm${RUN.toLowerCase()}`;
  const cust = await this.client.createCustomer({
    name: `R111隔离客户-${RUN}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [ctxA.warehouseId, ctxB.warehouseId],
  });
  mustOk(cust, '建 R111 隔离客户');
  const custId = (cust.body.data as any).id as number;
  mustOk(await this.client.setCustomerStatus(custId, 'ACTIVE'), '激活隔离客户');
  await trustDeviceForAdminAccount({ tenantId: TENANT, customerId: custId, deviceId: DEVICE });
  assert.equal((await loginOms(admin)).stage, 'SUCCESS', '隔离客户管理员登录');
  const pid = await buildProduct(this, `R111-SKU-E-${RUN}`, admin, custId);
  await stockPutaway(this, ctxA, pid, 7, admin, custId);
  await stockPutaway(this, ctxB, pid, 7, admin, custId);

  // 子账号：角色授予统计分析祖先节点（运行时经权限树解析编码）
  const tree = await this.client.omsPermissionTree(admin);
  mustOk(tree, 'OMS 权限树');
  const flat: any[] = [];
  const walk = (nodes: any[]) => {
    for (const n of nodes ?? []) {
      flat.push(n);
      walk(n.children ?? []);
    }
  };
  walk((tree.body.data as any).nodes ?? tree.body.data ?? []);
  const statNode = flat.find((n) => n.name === '统计分析');
  assert.ok(statNode?.code, `权限树应含统计分析节点，实际节点数 ${flat.length}`);
  const role = await this.client.omsCreateRole(admin, {
    name: `R111角色${RUN}`,
    menuPermissions: [statNode.code],
  });
  mustOk(role, '建子账号角色');
  const account = `r111sub${RUN.toLowerCase()}`;
  const acc = await this.client.omsCreateAccount(admin, {
    account,
    password: SUB_PW,
    omsRoleId: (role.body.data as any).id,
    email: `${account}@example.com`,
    warehouseScopeAll: false,
    warehouseIds: [ctxA.warehouseId],
  });
  mustOk(acc, '建子账号');
  mustOk(
    await this.client.omsSetAccountWarehouseScope(admin, account, {
      scopeAll: false,
      warehouseIds: [ctxA.warehouseId],
    }),
    '设子账号仓库范围仅仓 A',
  );
  await trustDeviceForAccountId({
    tenantId: TENANT,
    accountId: (acc.body.data as any).id as number,
    deviceId: DEVICE,
  });
  const login = await this.client.omsLoginWithPassword(account, SUB_PW, DEVICE);
  mustOk(login, '子账号登录');
  assert.equal((login.body.data as any)?.stage, 'SUCCESS');
  const token = (login.body.data as any).token as string;

  const from = new Date(Date.now() - 86400000).toISOString();
  const to = new Date(Date.now() + 86400000).toISOString();
  const period = await this.client.request(
    'GET',
    `/api/oms/report/inventory-analysis?account=${encodeURIComponent(account)}` +
      `&from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&productId=${pid}`,
    undefined,
    token,
  );
  mustOk(period, '子账号库存分析');
  const rows = (period.body.data as any).rows as any[];
  assert.equal(rows.length, 1, `库存分析应只回仓 A 一行，实际 ${JSON.stringify(rows)}`);
  assert.equal(rows[0].warehouseId, ctxA.warehouseId);
  assert.equal((period.body.data as any).totals.closingQty, 7, '库存分析合计应恰 7');

  const outOfScope = await this.client.request(
    'GET',
    `/api/oms/report/inventory-analysis?account=${encodeURIComponent(account)}` +
      `&from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&productId=${pid}` +
      `&warehouseId=${ctxB.warehouseId}`,
    undefined,
    token,
  );
  mustOk(outOfScope, '子账号指定范围外仓库存分析');
  assert.equal(((outOfScope.body.data as any).rows as any[]).length, 0, '指定范围外仓须回空集');

  const age = await this.client.request(
    'GET',
    `/api/oms/report/age-analysis?account=${encodeURIComponent(account)}&productId=${pid}`,
    undefined,
    token,
  );
  mustOk(age, '子账号库龄分析');
  const ageRows = (age.body.data as any).rows as any[];
  assert.equal(ageRows.length, 1, `库龄分析应只回仓 A 一行，实际 ${JSON.stringify(ageRows)}`);
  assert.equal(ageRows[0].warehouseId, ctxA.warehouseId);
  assert.equal((age.body.data as any).totals.totalQty, 7, '库龄合计应恰 7');
});

async function dashboardByCurrency(
  world: FleexWorld,
  end: 'omp' | 'oms',
  key: string,
): Promise<Map<string, number>> {
  const token = end === 'omp' ? await employeeToken() : await omsToken(A);
  const qs = end === 'oms' ? `?account=${A}&keys=${key}` : `?keys=${key}`;
  const res = await world.client.request('GET', `/api/${end}/dashboard/values${qs}`, undefined, token);
  mustOk(res, `${end} 看板 ${key}`);
  const value = ((res.body.data as any).values as any[]).find((v) => v.key === key);
  assert.ok(value, `${end} 看板应含 ${key}`);
  const rows = (value.valuesByCurrency ?? []) as any[];
  for (const r of rows) {
    assert.ok(r.currency, `${end} ${key} 不得有 null 币种行：${JSON.stringify(rows)}`);
  }
  return new Map(rows.map((r) => [r.currency as string, Number(r.amount)]));
}

Then('看板逐币种语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  // 无方案隔离仓入库上架 → 无币种 UNBILLED 费用单（§141 缺陷⑥造景）
  const ctx = await buildIso(this, 'G');
  const pid = await buildProduct(this, `R111-SKU-G-${RUN}`);
  await stockPutaway(this, ctx, pid, 3);

  await dashboardByCurrency(this, 'omp', 'fee_unbilled_by_currency');
  await dashboardByCurrency(this, 'oms', 'fee_unbilled_by_currency');

  // 未审核账单：OMS 未核销不变，OMP 按币种增额恰账单总额
  const omsBefore = await dashboardByCurrency(this, 'oms', 'bill_unwritten_off_by_currency');
  const ompBefore = await dashboardByCurrency(this, 'omp', 'bill_unwritten_off_by_currency');
  const billable = await this.client.billableDocuments(CID);
  mustOk(billable, '可出账费用单');
  const docs = ((billable.body.data as any).items ?? billable.body.data) as any[];
  assert.ok(docs.length > 0, '应有可出账费用单造景');
  const doc = docs.find((d) => Number(d.totalAmount) > 0) ?? docs[0];
  const bill = await this.client.createBill(CID, [doc.id]);
  mustOk(bill, '生成未审核账单');
  const billData = bill.body.data as any;
  assert.equal(billData.status, 'UNRECONCILED', `新账单应未审核，实际 ${billData.status}`);
  const currency = billData.currency as string;
  const total = Number(billData.totalAmount);

  const omsAfter = await dashboardByCurrency(this, 'oms', 'bill_unwritten_off_by_currency');
  assert.deepEqual(
    [...omsAfter.entries()].sort(),
    [...omsBefore.entries()].sort(),
    'OMS 看板未核销不得含未审核账单（前后不变）',
  );
  const ompAfter = await dashboardByCurrency(this, 'omp', 'bill_unwritten_off_by_currency');
  const delta = (ompAfter.get(currency) ?? 0) - (ompBefore.get(currency) ?? 0);
  assert.ok(
    Math.abs(delta - total) < 1e-9,
    `OMP 未核销 ${currency} 应增 ${total}，实际增 ${delta}`,
  );

  // 清理：废弃未审核账单，费用单回滚未出账
  mustOk(await this.client.discardBill(billData.id), '废弃 R111 账单清理');
});
