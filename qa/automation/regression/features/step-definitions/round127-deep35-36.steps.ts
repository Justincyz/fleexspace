import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';
import { ensureDefectiveStockState } from './wp04.steps';

/**
 * 第 127 轮 · 深挖三十五/三十六轮黑盒 step 定义。口径：
 * backend/README §155（全局订单四类统一监管、退件逐行候选与正品
 * 批量原子，契约 OMP v1.0.60 / WMS v1.0.32）+ §156（工单实体
 * 三端、全局 TICKET、次品逐行批量原子，契约 OMP v1.0.61 /
 * OMS v1.0.42 / WMS v1.0.33，迁移 49）+ frontend §127/§128。
 * 跨租户行以 DbTool 他租户夹具摆位（令牌定租户不可伪造），断言
 * 全走 REST 并清理，同第 45 轮先例。前端腿见 qa/e2e round127。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

async function oms(
  world: FleexWorld,
  method: string,
  path: string,
  body?: unknown,
  account = A,
) {
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(
    method,
    `${path}${sep}account=${encodeURIComponent(account)}`,
    body,
    await omsToken(account),
  );
}

function assertRejected(res: any, what: string) {
  assert.ok(
    res.status >= 400 && res.status < 500,
    `${what} 应 4xx 明示拒绝，实际 ${res.status}：${JSON.stringify(res.body)}`,
  );
}

function pageOf(res: any, what: string) {
  mustOk(res, what);
  const data = res.body.data as any;
  assert.ok(Array.isArray(data.items), `${what} 应回分页 items：${JSON.stringify(data)}`);
  return data as { items: any[]; total: number; page: number; size: number };
}

async function globalList(world: FleexWorld, query: Record<string, string | number>) {
  const q = new URLSearchParams(
    Object.entries(query).map(([k, v]) => [k, String(v)]),
  ).toString();
  return emp(world, 'GET', `/api/omp/global-orders?${q}`);
}

async function createTicketOms(
  world: FleexWorld,
  title: string,
  extra: Record<string, unknown> = {},
) {
  const res = await oms(world, 'POST', '/api/oms/tickets', {
    warehouseId: WH,
    category: 'FEE',
    priority: 'HIGH',
    title,
    description: 'R127 工单说明',
    relatedDocNo: `R127-REL-${RUN}`,
    ...extra,
  });
  mustOk(res, 'OMS 建工单');
  return res.body.data as any;
}

async function createCountedReturn(
  world: FleexWorld,
  tag: string,
  counts: Array<{ good: number; defective: number }>,
) {
  seq += 1;
  const trackingNo = `R127-RT-${tag}-${RUN}-${seq}`;
  const products = [seed.PRODUCT_ID_SKU, seed.PRODUCT_ID_HEAVY];
  const created = await world.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: WH,
    trackingNo,
    fba: false,
    lines: counts.map((c, i) => ({
      productId: products[i],
      forecastQty: c.good + c.defective,
    })),
  });
  mustOk(created, `建 R127 退件单 ${tag}`);
  const returnId = (created.body.data as any).id as number;
  const detail0 = await emp(world, 'GET', `/api/wms/return-orders/${returnId}`);
  mustOk(detail0, '退件详情');
  const lines = (detail0.body.data as any).lines as any[];
  assert.equal(lines.length, counts.length, '退件行数应与造景一致');
  mustOk(await world.client.registerReturnArrival(returnId), '退件登记到仓');
  for (let i = 0; i < counts.length; i += 1) {
    mustOk(
      await world.client.countReturn(returnId, lines[i].id, counts[i].good, counts[i].defective),
      `退件清点行 ${i}`,
    );
  }
  mustOk(await world.client.closeReturnCounting(returnId, true), '退件关清点');
  const detail = await emp(world, 'GET', `/api/wms/return-orders/${returnId}`);
  mustOk(detail, '清点后退件详情');
  assert.equal((detail.body.data as any).order.status, 'COUNTED');
  return {
    returnId,
    trackingNo,
    docNo: (detail.body.data as any).order.docNo as string,
    lines: (detail.body.data as any).lines as any[],
  };
}

async function returnLines(world: FleexWorld, returnId: number) {
  const detail = await emp(world, 'GET', `/api/wms/return-orders/${returnId}`);
  mustOk(detail, '退件详情回读');
  return (detail.body.data as any).lines as any[];
}

async function candidates(
  world: FleexWorld,
  returnId: number,
  lineId: number,
  part: 'GOOD' | 'DEFECTIVE',
) {
  const res = await emp(
    world,
    'GET',
    `/api/wms/return-orders/${returnId}/lines/${lineId}/location-candidates?part=${part}`,
  );
  mustOk(res, `${part} 候选库位`);
  return res.body.data as any;
}

// ---------------------------------------------------------- R127-01
Then('全局订单四类语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  const mark = `R127G${RUN}${seq}`;
  const inboundTracking = `${mark}-IN-TRK`;
  const inbound2Tracking = `${mark}-IN2-TRK`;
  const returnTracking = `${mark}-RT-TRK`;

  const inbound = await this.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: inboundTracking,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 2 }],
  });
  mustOk(inbound, '建全局到货单');
  const inbound2 = await this.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: inbound2Tracking,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
  mustOk(inbound2, '建全局到货单二');
  const outbound = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, 1);
  mustOk(outbound, '建全局出库单');
  const stocking = await this.client.createTransshipmentOrder(A, {
    customerId: CID,
    warehouseId: WH,
    destinationType: 'OTHER',
    attachmentCount: 0,
    lines: [{ productId: seed.PRODUCT_ID_SKU, boxWeightsKg: [2] }],
  });
  mustOk(stocking, '建全局备货单');
  const returns = await this.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: WH,
    trackingNo: returnTracking,
    fba: false,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
  mustOk(returns, '建全局退件单');

  const docs = [
    { kind: 'ARRIVAL', created: inbound.body.data, keyword: inboundTracking.toLowerCase() },
    { kind: 'OUTBOUND', created: outbound.body.data, keyword: '' },
    { kind: 'STOCKING', created: stocking.body.data, keyword: '' },
    { kind: 'RETURNS', created: returns.body.data, keyword: returnTracking.toLowerCase() },
  ] as const;

  for (const doc of docs) {
    const id = Number(doc.created.id);
    const docNo = String(doc.created.docNo);
    assert.ok(id > 0 && docNo, `${doc.kind} 造景应回 id/docNo`);
    const keyword = doc.keyword || docNo.toLowerCase();
    const listed = pageOf(
      await globalList(this, {
        kind: doc.kind,
        customerId: CID,
        warehouseId: WH,
        keyword,
        page: 0,
        size: 20,
      }),
      `全局 ${doc.kind} 筛选`,
    );
    assert.equal(listed.total, 1, `${doc.kind} keyword+客户+仓库应恰命中本单`);
    const row = listed.items[0];
    assert.equal(row.kind, doc.kind);
    assert.equal(Number(row.id), id);
    assert.equal(row.docNo, docNo);
    assert.equal(Number(row.customerId), CID);
    assert.equal(row.customerCode, seed.CUSTOMER_CODE);
    assert.equal(Number(row.warehouseId), WH);
    assert.equal(row.warehouseCode, 'DEVWH01');
    assert.ok(row.status && row.createdAt, `${doc.kind} 行应带状态与创建时间`);

    const byStatus = pageOf(
      await globalList(this, { kind: doc.kind, status: row.status, keyword, page: 0, size: 20 }),
      `全局 ${doc.kind} 状态筛选`,
    );
    assert.equal(byStatus.total, 1, `${doc.kind} 本状态筛选应命中`);
    const wrongCustomer = pageOf(
      await globalList(this, { kind: doc.kind, customerId: CID2, keyword, page: 0, size: 20 }),
      `全局 ${doc.kind} 他客户筛选`,
    );
    assert.equal(wrongCustomer.total, 0, `${doc.kind} 他客户筛选不得命中`);
    const wrongWarehouse = pageOf(
      await globalList(this, { kind: doc.kind, warehouseId: 999999999, keyword, page: 0, size: 20 }),
      `全局 ${doc.kind} 他仓筛选`,
    );
    assert.equal(wrongWarehouse.total, 0, `${doc.kind} 他仓筛选不得命中`);

    const detail = await emp(this, 'GET', `/api/omp/global-orders/${doc.kind}/${id}`);
    mustOk(detail, `全局 ${doc.kind} 详情`);
    assert.equal(detail.body.data.docNo, docNo);
    assert.equal(detail.body.data.status, row.status);
    if (doc.kind === 'OUTBOUND') {
      assert.ok(detail.body.data.secondaryStatus, '出库详情应带仓内次状态');
    }
    if (doc.kind === 'ARRIVAL') assert.equal(detail.body.data.trackingNo, inboundTracking);
    if (doc.kind === 'RETURNS') assert.equal(detail.body.data.trackingNo, returnTracking);
  }

  // 到货两单同前缀分页：size=1 两页无重叠、total=2
  const page0 = pageOf(
    await globalList(this, { kind: 'ARRIVAL', keyword: mark, page: 0, size: 1 }),
    '全局到货分页一',
  );
  const page1 = pageOf(
    await globalList(this, { kind: 'ARRIVAL', keyword: mark, page: 1, size: 1 }),
    '全局到货分页二',
  );
  assert.equal(page0.total, 2);
  assert.equal(page1.total, 2);
  assert.equal(page0.items.length, 1);
  assert.equal(page1.items.length, 1);
  assert.notEqual(page0.items[0].id, page1.items[0].id, '分页两页不得重叠');

  // LIKE 通配转义：% 不得当通配命中本批
  const wildcard = pageOf(
    await globalList(this, { kind: 'ARRIVAL', keyword: `${mark}%`, page: 0, size: 20 }),
    '全局 keyword 通配转义',
  );
  assert.equal(wildcard.total, 0, 'keyword % 应按字面转义不命中');

  assertRejected(
    await globalList(this, { kind: 'ARRIVAL', status: 'NOPE_R127', page: 0, size: 20 }),
    '全局非法状态',
  );
  assertRejected(
    await globalList(this, { kind: 'ARRIVAL', page: -1, size: 20 }),
    '全局负页码',
  );
  assertRejected(
    await globalList(this, { kind: 'ARRIVAL', page: 0, size: 201 }),
    '全局超大页长',
  );
  const missing = await emp(this, 'GET', '/api/omp/global-orders/ARRIVAL/999999999');
  assert.equal(missing.status, 404, `未知全局详情应 404，实际 ${missing.status}`);

  // 跨租户：DbTool 他租户到货/工单夹具摆位，REST 列表不命中、详情 404
  const foreignTenant = seed.TENANT_ID + 900127;
  const foreignDoc = `${mark}-FOREIGN`;
  let foreignInboundId = 0;
  let foreignTicketId = 0;
  try {
    const inboundRows = await runSql(
      `INSERT INTO in_inbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, customer_id, warehouse_id, arrival_type, tracking_no, status, has_abnormal) ` +
        `VALUES (${foreignTenant}, now(), now(), 'qa127', 'qa127', '${foreignDoc}', ${CID}, ${WH}, 'CARTON', '${foreignDoc}-TRK', 'DRAFT', false) RETURNING id`,
    );
    foreignInboundId = Number(inboundRows[0]);
    const ticketRows = await runSql(
      `INSERT INTO md_work_ticket (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, customer_id, warehouse_id, category, priority, status, source, title, related_doc_no) ` +
        `VALUES (${foreignTenant}, now(), now(), 'qa127', 'qa127', 'WO${mark.slice(-8)}', ${CID}, ${WH}, 'GENERAL', 'NORMAL', 'OPEN', 'OMP', '${foreignDoc} 工单', '${foreignDoc}') RETURNING id`,
    );
    foreignTicketId = Number(ticketRows[0]);
    assert.ok(foreignInboundId > 0 && foreignTicketId > 0, '他租户夹具应落行');

    const foreignArrival = pageOf(
      await globalList(this, { kind: 'ARRIVAL', keyword: foreignDoc, page: 0, size: 20 }),
      '跨租户到货列表',
    );
    assert.equal(foreignArrival.total, 0, '他租户到货不得入本租户全局列表');
    const foreignTicket = pageOf(
      await globalList(this, { kind: 'TICKET', keyword: foreignDoc, page: 0, size: 20 }),
      '跨租户工单列表',
    );
    assert.equal(foreignTicket.total, 0, '他租户工单不得入本租户全局列表');
    const foreignDetail = await emp(
      this,
      'GET',
      `/api/omp/global-orders/ARRIVAL/${foreignInboundId}`,
    );
    assert.equal(foreignDetail.status, 404, '他租户到货详情应 404 不泄存在性');
    const foreignTicketDetail = await emp(this, 'GET', `/api/omp/tickets/${foreignTicketId}`);
    assert.equal(foreignTicketDetail.status, 404, '他租户工单详情应 404 不泄存在性');
  } finally {
    if (foreignTicketId) {
      await runSql(`DELETE FROM md_work_ticket WHERE id=${foreignTicketId} RETURNING id`);
    }
    if (foreignInboundId) {
      await runSql(`DELETE FROM in_inbound_order WHERE id=${foreignInboundId} RETURNING id`);
    }
  }
});

// ---------------------------------------------------------- R127-02
Then('工单筛选全局语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const title = `R127 工单筛选 ${RUN}-${seq}`;
  const related = `R127-REL-${RUN}-${seq}`;
  const ticket = await createTicketOms(this, title, { relatedDocNo: related });
  assert.ok(String(ticket.docNo).startsWith('WO'), '工单号应 WO 前缀');
  assert.equal(ticket.status, 'OPEN');
  assert.equal(Number(ticket.customerId), CID, 'OMS 建单归属应由账号定');
  assert.equal(Number(ticket.warehouseId), WH);
  assert.equal(ticket.source, 'OMS');

  for (const keyword of [title, related, String(ticket.docNo)]) {
    const listed = pageOf(
      await emp(
        this,
        'GET',
        `/api/omp/tickets?status=OPEN&customerId=${CID}&warehouseId=${WH}&keyword=${encodeURIComponent(keyword)}&page=0&size=20`,
      ),
      'OMP 工单筛选',
    );
    assert.equal(listed.total, 1, `OMP 工单 keyword=${keyword} 应恰命中`);
    assert.equal(Number(listed.items[0].id), Number(ticket.id));
  }
  const wrongStatus = pageOf(
    await emp(this, 'GET', `/api/omp/tickets?status=CLOSED&keyword=${encodeURIComponent(title)}`),
    'OMP 工单错状态筛选',
  );
  assert.equal(wrongStatus.total, 0);
  const wrongCustomer = pageOf(
    await emp(
      this,
      'GET',
      `/api/omp/tickets?customerId=${CID2}&keyword=${encodeURIComponent(title)}`,
    ),
    'OMP 工单他客户筛选',
  );
  assert.equal(wrongCustomer.total, 0);

  const global = pageOf(
    await globalList(this, {
      kind: 'TICKET',
      status: 'OPEN',
      customerId: CID,
      warehouseId: WH,
      keyword: title,
      page: 0,
      size: 20,
    }),
    '全局工单筛选',
  );
  assert.equal(global.total, 1);
  assert.equal(global.items[0].secondaryStatus, 'FEE', '全局工单次状态应为类别');
  assert.equal(global.items[0].trackingNo, related, '全局工单跟踪号位应为关联单号');
  assert.equal(global.items[0].routingTrace, title, '全局工单留痕位应为标题');
  const globalDetail = await emp(this, 'GET', `/api/omp/global-orders/TICKET/${ticket.id}`);
  mustOk(globalDetail, '全局工单详情');
  assert.equal(globalDetail.body.data.docNo, ticket.docNo);

  assertRejected(await oms(this, 'POST', '/api/oms/tickets', { title: '  ' }), 'OMS 空标题建工单');
  assertRejected(
    await oms(this, 'POST', '/api/oms/tickets', { title: '幽灵仓工单', warehouseId: 999999999 }),
    'OMS 幽灵仓建工单',
  );
  assertRejected(
    await emp(this, 'POST', '/api/omp/tickets', { title: '无客户代建' }),
    'OMP 代建无客户',
  );
  assertRejected(
    await emp(this, 'POST', '/api/omp/tickets', { customerId: 999999999, title: '幽灵客户代建' }),
    'OMP 代建幽灵客户',
  );
  assertRejected(
    await emp(this, 'GET', '/api/omp/tickets?status=NOPE_R127'),
    'OMP 工单非法状态筛选',
  );
  assertRejected(await emp(this, 'GET', '/api/omp/tickets?page=0&size=0'), 'OMP 工单非法分页');
});

// ---------------------------------------------------------- R127-03
Then('工单三端全链语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const ticket = await createTicketOms(this, `R127 工单全链 ${RUN}-${seq}`);
  const id = Number(ticket.id);

  // 归属：他客户列表不见、详情/回复/关闭 404；他仓同理
  const otherList = pageOf(await oms(this, 'GET', '/api/oms/tickets?page=0&size=50', undefined, A2), '他客户工单列表');
  assert.ok(!otherList.items.some((t) => Number(t.id) === id), '他客户列表不得见本单');
  for (const [method, path, body] of [
    ['GET', `/api/oms/tickets/${id}`, undefined],
    ['POST', `/api/oms/tickets/${id}/replies`, { content: '越权回复' }],
    ['POST', `/api/oms/tickets/${id}/close`, undefined],
  ] as const) {
    const res = await oms(this, method, path, body, A2);
    assert.equal(res.status, 404, `他客户 ${method} ${path} 应 404，实际 ${res.status}`);
  }
  const wrongWhList = pageOf(
    await emp(this, 'GET', '/api/wms/tickets?warehouseId=999999999&page=0&size=50'),
    '他仓工单列表',
  );
  assert.ok(!wrongWhList.items.some((t) => Number(t.id) === id), '他仓列表不得见本单');
  for (const [method, path, body] of [
    ['GET', `/api/wms/tickets/${id}?warehouseId=999999999`, undefined],
    ['POST', `/api/wms/tickets/${id}/replies?warehouseId=999999999`, { content: '越仓回复' }],
    ['POST', `/api/wms/tickets/${id}/status?warehouseId=999999999`, { status: 'IN_PROGRESS' }],
  ] as const) {
    const res = await emp(this, method, path, body);
    assert.equal(res.status, 404, `他仓 ${method} ${path} 应 404，实际 ${res.status}`);
  }

  // 非法流转与未解决关闭先行拒绝，状态不变
  assertRejected(
    await emp(this, 'POST', `/api/omp/tickets/${id}/status`, { status: 'RESOLVED', resolution: '跳步' }),
    'OPEN 直达 RESOLVED',
  );
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/close`), '未解决客户关闭');

  const assigned = await emp(this, 'POST', `/api/omp/tickets/${id}/assign`, {
    assignee: 'r127-handler',
  });
  mustOk(assigned, 'OMP 分派工单');
  assert.equal(assigned.body.data.assignee, 'r127-handler');
  assert.equal(assigned.body.data.status, 'OPEN', '分派不得改状态');

  const ompReply = await emp(this, 'POST', `/api/omp/tickets/${id}/replies`, {
    content: '运营已收到核查中',
  });
  mustOk(ompReply, 'OMP 回复工单');
  assert.equal(ompReply.body.data.status, 'IN_PROGRESS', '运营回复 OPEN 应自动处理中');

  const wmsList = pageOf(
    await emp(this, 'GET', `/api/wms/tickets?warehouseId=${WH}&status=IN_PROGRESS&page=0&size=50`),
    'WMS 本仓工单列表',
  );
  assert.ok(wmsList.items.some((t) => Number(t.id) === id), 'WMS 本仓应见本单');
  const wmsReply = await emp(this, 'POST', `/api/wms/tickets/${id}/replies?warehouseId=${WH}`, {
    content: '仓内已核实实物',
  });
  mustOk(wmsReply, 'WMS 回复工单');
  assert.equal(wmsReply.body.data.status, 'IN_PROGRESS');

  const waiting = await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
    status: 'WAITING_CUSTOMER',
  });
  mustOk(waiting, 'OMP 置待客户');
  assert.equal(waiting.body.data.status, 'WAITING_CUSTOMER');

  const custReply = await oms(this, 'POST', `/api/oms/tickets/${id}/replies`, {
    content: '客户补充说明',
  });
  mustOk(custReply, 'OMS 回复工单');
  assert.equal(custReply.body.data.status, 'IN_PROGRESS', '客户回复待客户应自动回处理中');

  assertRejected(
    await emp(this, 'POST', `/api/wms/tickets/${id}/status?warehouseId=${WH}`, { status: 'RESOLVED' }),
    'WMS 解决无结论',
  );
  const resolved = await emp(this, 'POST', `/api/wms/tickets/${id}/status?warehouseId=${WH}`, {
    status: 'RESOLVED',
    resolution: 'R127 已核实并处理',
  });
  mustOk(resolved, 'WMS 解决工单');
  assert.equal(resolved.body.data.status, 'RESOLVED');
  assert.equal(resolved.body.data.resolution, 'R127 已核实并处理');
  assert.ok(resolved.body.data.resolvedAt, '解决应落 resolvedAt');

  const closed = await oms(this, 'POST', `/api/oms/tickets/${id}/close`);
  mustOk(closed, 'OMS 确认关闭');
  assert.equal(closed.body.data.status, 'CLOSED');
  assert.ok(closed.body.data.closedAt, '关闭应落 closedAt');

  // 终态：三端回复/分派/流转/再关闭全拒
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/replies`, { content: '终态追问' }), '终态客户回复');
  assertRejected(await emp(this, 'POST', `/api/omp/tickets/${id}/replies`, { content: '终态运营回复' }), '终态运营回复');
  assertRejected(
    await emp(this, 'POST', `/api/wms/tickets/${id}/replies?warehouseId=${WH}`, { content: '终态仓内回复' }),
    '终态仓内回复',
  );
  assertRejected(await emp(this, 'POST', `/api/omp/tickets/${id}/assign`, { assignee: 'late' }), '终态分派');
  assertRejected(
    await emp(this, 'POST', `/api/omp/tickets/${id}/status`, { status: 'IN_PROGRESS' }),
    '终态流转',
  );
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/close`), '终态再关闭');

  const detail = await emp(this, 'GET', `/api/omp/tickets/${id}`);
  mustOk(detail, 'OMP 工单详情');
  const replies = detail.body.data.replies as any[];
  assert.deepEqual(
    replies.map((r) => r.authorEnd),
    ['OMP', 'WMS', 'OMS'],
    '回复线程应三端按序留痕',
  );
  assert.equal(replies[2].authorAccount, A);
  assert.equal(detail.body.data.ticket.status, 'CLOSED');
});

// ---------------------------------------------------------- R127-04
Then('工单取消终态语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const created = await emp(this, 'POST', '/api/omp/tickets', {
    customerId: CID,
    warehouseId: WH,
    category: 'INVENTORY',
    title: `R127 工单取消 ${RUN}-${seq}`,
  });
  mustOk(created, 'OMP 代建工单');
  assert.equal(created.body.data.source, 'OMP');
  const id = Number(created.body.data.id);

  const waiting = await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
    status: 'WAITING_CUSTOMER',
  });
  mustOk(waiting, 'OPEN 置待客户');
  const resolved = await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
    status: 'RESOLVED',
    resolution: '初版结论',
  });
  mustOk(resolved, '待客户解决');
  const reopened = await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
    status: 'IN_PROGRESS',
  });
  mustOk(reopened, '已解决重开');
  assert.equal(reopened.body.data.status, 'IN_PROGRESS');
  const cancelled = await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
    status: 'CANCELLED',
  });
  mustOk(cancelled, '运营取消工单');
  assert.equal(cancelled.body.data.status, 'CANCELLED');
  assert.ok(cancelled.body.data.closedAt, '取消终态应落 closedAt');

  assertRejected(await emp(this, 'POST', `/api/omp/tickets/${id}/replies`, { content: '取消后回复' }), '取消后回复');
  assertRejected(await emp(this, 'POST', `/api/omp/tickets/${id}/assign`, { assignee: 'late' }), '取消后分派');
  assertRejected(
    await emp(this, 'POST', `/api/omp/tickets/${id}/status`, { status: 'OPEN' }),
    '取消后流转',
  );
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/close`), '取消后客户关闭');
  const detail = await oms(this, 'GET', `/api/oms/tickets/${id}`);
  mustOk(detail, '客户回读取消工单');
  assert.equal(detail.body.data.ticket.status, 'CANCELLED');
});

// ---------------------------------------------------------- R127-05
Then('退件正品批量语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const { returnId, lines } = await createCountedReturn(this, 'GOOD', [
    { good: 2, defective: 0 },
    { good: 1, defective: 0 },
  ]);
  const [line1, line2] = lines;

  const goodCand = await candidates(this, returnId, line1.id, 'GOOD');
  assert.equal(goodCand.part, 'GOOD');
  assert.equal(Number(goodCand.countedQty), 2);
  assert.equal(goodCand.processed, false);
  assert.ok(goodCand.candidates.length >= 1, '正品候选不应为空');
  assert.ok(
    goodCand.candidates.every((c: any) => c.zoneType === 'POSITIVE'),
    '正品候选只能正品区',
  );
  const defectiveCand = await candidates(this, returnId, line1.id, 'DEFECTIVE');
  assert.ok(defectiveCand.candidates.length >= 1, '次品候选不应为空');
  assert.ok(
    defectiveCand.candidates.every((c: any) => c.zoneType === 'DEFECTIVE'),
    '次品候选只能次品区',
  );
  assert.ok(
    !goodCand.candidates.some((c: any) =>
      defectiveCand.candidates.some((d: any) => d.locationId === c.locationId),
    ),
    '正/次品候选不得重叠',
  );
  assertRejected(
    await emp(
      this,
      'GET',
      `/api/wms/return-orders/${returnId}/lines/${line1.id}/location-candidates?part=NOPE`,
    ),
    '候选非法 part',
  );
  const missingLine = await emp(
    this,
    'GET',
    `/api/wms/return-orders/${returnId}/lines/999999999/location-candidates?part=GOOD`,
  );
  assert.equal(missingLine.status, 404, '候选未知行应 404');

  const goodLoc1 = goodCand.candidates[0].locationId;
  const goodLoc2 = (goodCand.candidates[1] ?? goodCand.candidates[0]).locationId;
  const badLoc = defectiveCand.candidates[0].locationId;

  // 整批原子：第二行次品区库位 → 两行均未处置
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, {
      lines: [
        { lineId: line1.id, locationId: goodLoc1 },
        { lineId: line2.id, locationId: badLoc },
      ],
    }),
    '正品批量含次品区库位',
  );
  let after = await returnLines(this, returnId);
  assert.ok(after.every((l) => !l.goodProcessed), '原子拒绝后两行正品均不得处置');

  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, {
      lines: [
        { lineId: line1.id, locationId: goodLoc1 },
        { lineId: line1.id, locationId: goodLoc2 },
      ],
    }),
    '正品批量重复行',
  );
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, {
      lines: [{ lineId: 999999999, locationId: goodLoc1 }],
    }),
    '正品批量未知行',
  );
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, { lines: [] }),
    '正品批量空清单',
  );
  after = await returnLines(this, returnId);
  assert.ok(after.every((l) => !l.goodProcessed), '各类拒绝后仍不得半批处置');

  const done = await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, {
    lines: [
      { lineId: line1.id, locationId: goodLoc1 },
      { lineId: line2.id, locationId: goodLoc2 },
    ],
  });
  mustOk(done, '正品逐行批量上架');
  after = await returnLines(this, returnId);
  assert.ok(after.every((l) => l.goodProcessed), '批量成功后两行正品均应处置');
  const candAfter = await candidates(this, returnId, line1.id, 'GOOD');
  assert.equal(candAfter.processed, true, '候选面应回读已处置态');
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-good-lines`, {
      lines: [{ lineId: line1.id, locationId: goodLoc1 }],
    }),
    '正品批量重复处置',
  );
});

// ---------------------------------------------------------- R127-06
Then('退件次品批量语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const code = await ensureDefectiveStockState(this);
  const { returnId, lines } = await createCountedReturn(this, 'BAD', [
    { good: 0, defective: 2 },
    { good: 0, defective: 1 },
  ]);
  const [line1, line2] = lines;

  const defectiveCand = await candidates(this, returnId, line1.id, 'DEFECTIVE');
  assert.equal(Number(defectiveCand.countedQty), 2);
  assert.ok(defectiveCand.candidates.every((c: any) => c.zoneType === 'DEFECTIVE'));
  const goodCand = await candidates(this, returnId, line1.id, 'GOOD');
  const badLoc1 = defectiveCand.candidates[0].locationId;
  const badLoc2 = (defectiveCand.candidates[1] ?? defectiveCand.candidates[0]).locationId;
  const goodLoc = goodCand.candidates[0].locationId;

  // 单行次品入正品区守卫（§156 补齐）
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective`, {
      lineId: line1.id,
      dispositionCode: code,
      locationId: goodLoc,
    }),
    '单行次品入正品区',
  );
  let after = await returnLines(this, returnId);
  assert.ok(after.every((l) => !l.defectiveProcessed), '单行守卫拒绝后不得处置');

  // 整批原子一：第二行正品区库位
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
      lines: [
        { lineId: line1.id, dispositionCode: code, locationId: badLoc1 },
        { lineId: line2.id, dispositionCode: code, locationId: goodLoc },
      ],
    }),
    '次品批量含正品区库位',
  );
  // 整批原子二：第二行返修去向必填缺失
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
      lines: [
        { lineId: line1.id, dispositionCode: code, locationId: badLoc1 },
        { lineId: line2.id, dispositionCode: 'REPAIR_RETURN' },
      ],
    }),
    '次品批量返修无去向',
  );
  // 整批原子三：弃置直执拒绝（须销毁三段链）
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
      lines: [
        { lineId: line1.id, dispositionCode: code, locationId: badLoc1 },
        { lineId: line2.id, dispositionCode: 'DISPOSE', destination: '销毁场' },
      ],
    }),
    '次品批量弃置直执',
  );
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
      lines: [
        { lineId: line1.id, dispositionCode: code, locationId: badLoc1 },
        { lineId: line1.id, dispositionCode: code, locationId: badLoc2 },
      ],
    }),
    '次品批量重复行',
  );
  after = await returnLines(this, returnId);
  assert.ok(after.every((l) => !l.defectiveProcessed), '原子拒绝后两行次品均不得处置');

  const done = await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
    lines: [
      { lineId: line1.id, dispositionCode: code, locationId: badLoc1 },
      { lineId: line2.id, dispositionCode: code, locationId: badLoc2 },
    ],
  });
  mustOk(done, '次品逐行批量处置');
  after = await returnLines(this, returnId);
  assert.ok(after.every((l) => l.defectiveProcessed), '批量成功后两行次品均应处置');
  assert.ok(
    after.every((l) => l.defectiveDispositionCode === code),
    '处置状态代码应逐行回读',
  );
  assertRejected(
    await emp(this, 'POST', `/api/wms/return-orders/${returnId}/process-defective-lines`, {
      lines: [{ lineId: line1.id, dispositionCode: code, locationId: badLoc1 }],
    }),
    '次品批量重复处置',
  );
});
