import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 128 轮 · 深挖三十七轮黑盒 step 定义。口径：
 * backend/README §157（工单附件三端定界/扫描隔离/终态禁传、
 * 满意度一次定版、SLA 超时预警条件，契约 OMP v1.0.62 /
 * OMS v1.0.43 / WMS v1.0.34，迁移 50）+ frontend §129。
 * SLA 时间流逝以 DbTool 回拨 updated_at 摆位（同预警卷先例），
 * 断言全走 REST；规则用后删除。前端腿见 qa/e2e round128。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r128\n', 'utf8');
// EICAR 标准测试串（非真实病毒，ClamAV 官方测试签名，同第 63 轮）。
const EICAR = 'X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*';
let seq = 0;
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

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

async function createTicket(world: FleexWorld, title: string) {
  const res = await oms(world, 'POST', '/api/oms/tickets', {
    warehouseId: WH,
    category: 'GENERAL',
    priority: 'NORMAL',
    title,
    description: 'R128 工单说明',
  });
  mustOk(res, 'OMS 建工单');
  return res.body.data as any;
}

function storedZip(entries: Array<[string, string]>): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (const [name, content] of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const data = Buffer.from(content, 'utf8');
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    locals.push(local, nameBuf, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, nameBuf);
    offset += 30 + nameBuf.length + data.length;
  }
  const centralSize = centrals.reduce((n, b) => n + b.length, 0);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralSize, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, ...centrals, eocd]);
}

/** 三端附件上传（multipart 单文件 file）。end 定界参数随端别。 */
async function uploadAtt(
  world: FleexWorld,
  end: 'oms' | 'omp' | 'wms',
  ticketId: number,
  fileName: string,
  bytes: Buffer,
  account = A,
  warehouseId: number = WH,
) {
  let path = `/api/${end}/tickets/${ticketId}/attachments`;
  let token: string;
  if (end === 'oms') {
    path += `?account=${encodeURIComponent(account)}`;
    token = await omsToken(account);
  } else {
    if (end === 'wms') path += `?warehouseId=${warehouseId}`;
    token = await employeeToken();
  }
  const form = new FormData();
  form.append('file', new Blob([new Uint8Array(bytes)]), fileName);
  const resp = await fetch(`${world.client.base}${path}`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    body: form,
  });
  const text = await resp.text();
  let body: any;
  try {
    body = JSON.parse(text);
  } catch {
    body = { message: text };
  }
  return { status: resp.status, body };
}

async function listAtt(
  world: FleexWorld,
  end: 'oms' | 'omp' | 'wms',
  ticketId: number,
  account = A,
  warehouseId: number = WH,
) {
  if (end === 'oms') return oms(world, 'GET', `/api/oms/tickets/${ticketId}/attachments`, undefined, account);
  if (end === 'wms') return emp(world, 'GET', `/api/wms/tickets/${ticketId}/attachments?warehouseId=${warehouseId}`);
  return emp(world, 'GET', `/api/omp/tickets/${ticketId}/attachments`);
}

async function downloadAtt(
  world: FleexWorld,
  end: 'oms' | 'omp' | 'wms',
  ticketId: number,
  attId: number,
  account = A,
  warehouseId: number = WH,
) {
  let path = `/api/${end}/tickets/${ticketId}/attachments/${attId}/download`;
  let token: string;
  if (end === 'oms') {
    path += `?account=${encodeURIComponent(account)}`;
    token = await omsToken(account);
  } else {
    if (end === 'wms') path += `?warehouseId=${warehouseId}`;
    token = await employeeToken();
  }
  const resp = await fetch(`${world.client.base}${path}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  const bytes = Buffer.from(await resp.arrayBuffer());
  return { status: resp.status, bytes };
}

// ---------------------------------------------------------- R128-01
Then('工单附件三端语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  const ticket = await createTicket(this, `R128 工单附件 ${RUN}-${seq}`);
  const id = Number(ticket.id);

  const clean = await uploadAtt(this, 'oms', id, 'evidence.pdf', PDF);
  mustOk(clean, 'OMS 上传正常附件');
  assert.equal(clean.body.data.status, 'READY');
  assert.equal(clean.body.data.scanStatus, 'PASSED', 'provider=clamav 时正常附件应 PASSED');
  assert.equal(clean.body.data.downloadable, true);
  assert.equal(clean.body.data.uploadedEnd, 'OMS');
  assert.ok(!('storageKey' in clean.body.data), 'storage_key 永不下发');
  const cleanId = Number(clean.body.data.id);

  const evil = await uploadAtt(this, 'oms', id, 'eicar.zip', storedZip([['eicar.txt', EICAR]]));
  mustOk(evil, 'OMS 上传 EICAR 附件（隔离落行非拒收）');
  assert.equal(evil.body.data.status, 'QUARANTINED');
  assert.equal(evil.body.data.scanStatus, 'INFECTED');
  assert.equal(evil.body.data.downloadable, false, '隔离附件不可下载');
  const evilId = Number(evil.body.data.id);

  const ompUp = await uploadAtt(this, 'omp', id, 'ops.pdf', PDF);
  mustOk(ompUp, 'OMP 上传附件');
  assert.equal(ompUp.body.data.uploadedEnd, 'OMP');
  const wmsUp = await uploadAtt(this, 'wms', id, 'wh.pdf', PDF);
  mustOk(wmsUp, 'WMS 本仓上传附件');
  assert.equal(wmsUp.body.data.uploadedEnd, 'WMS');

  // 三端清单同集：4 份、状态明示、无 storageKey
  for (const end of ['oms', 'omp', 'wms'] as const) {
    const list = await listAtt(this, end, id);
    mustOk(list, `${end} 附件清单`);
    const items = list.body.data as any[];
    assert.equal(items.length, 4, `${end} 清单应 4 份，实际 ${JSON.stringify(items)}`);
    assert.ok(items.every((a) => !('storageKey' in a)), `${end} 清单不得含 storageKey`);
    const evilRow = items.find((a) => Number(a.id) === evilId);
    assert.equal(evilRow.status, 'QUARANTINED', `${end} 清单隔离态明示`);
    assert.equal(evilRow.downloadable, false);
  }

  // READY 三端下载字节一致；QUARANTINED 三端统一 404
  for (const end of ['oms', 'omp', 'wms'] as const) {
    const dl = await downloadAtt(this, end, id, cleanId);
    assert.equal(dl.status, 200, `${end} 下载 READY 应 200，实际 ${dl.status}`);
    assert.ok(dl.bytes.equals(PDF), `${end} 下载字节应与上传一致`);
    const blocked = await downloadAtt(this, end, id, evilId);
    assert.equal(blocked.status, 404, `${end} 下载隔离附件应 404，实际 ${blocked.status}`);
  }
});

// ---------------------------------------------------------- R128-02
Then('工单附件越界终态语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  const ticket = await createTicket(this, `R128 附件越界 ${RUN}-${seq}`);
  const id = Number(ticket.id);
  const up = await uploadAtt(this, 'oms', id, 'mine.pdf', PDF);
  mustOk(up, 'OMS 上传附件');
  const attId = Number(up.body.data.id);

  // 他客户清单/上传/下载统一 404 不泄存在性
  assert.equal((await listAtt(this, 'oms', id, A2)).status, 404, '他客户清单应 404');
  assert.equal((await uploadAtt(this, 'oms', id, 'spy.pdf', PDF, A2)).status, 404, '他客户上传应 404');
  assert.equal((await downloadAtt(this, 'oms', id, attId, A2)).status, 404, '他客户下载应 404');
  // 他仓清单/上传/下载统一 404
  assert.equal((await listAtt(this, 'wms', id, A, 999999999)).status, 404, '他仓清单应 404');
  assert.equal((await uploadAtt(this, 'wms', id, 'spy.pdf', PDF, A, 999999999)).status, 404, '他仓上传应 404');
  assert.equal((await downloadAtt(this, 'wms', id, attId, A, 999999999)).status, 404, '他仓下载应 404');
  // 未知工单/未知附件/跨单附件 id 统一 404
  assert.equal((await listAtt(this, 'omp', 999999999)).status, 404, '未知工单清单应 404');
  assert.equal((await downloadAtt(this, 'omp', id, 999999999)).status, 404, '未知附件下载应 404');
  const other = await createTicket(this, `R128 附件跨单 ${RUN}-${seq}`);
  assert.equal(
    (await downloadAtt(this, 'omp', Number(other.id), attId)).status,
    404,
    '跨单附件 id 下载应 404',
  );

  // 终态禁传：取消后三端上传全拒，清单/存量下载仍可读
  mustOk(await emp(this, 'POST', `/api/omp/tickets/${id}/status`, { status: 'CANCELLED' }), '取消工单');
  assertRejected(await uploadAtt(this, 'oms', id, 'late.pdf', PDF), '终态 OMS 上传');
  assertRejected(await uploadAtt(this, 'omp', id, 'late.pdf', PDF), '终态 OMP 上传');
  assertRejected(await uploadAtt(this, 'wms', id, 'late.pdf', PDF), '终态 WMS 上传');
  const list = await listAtt(this, 'omp', id);
  mustOk(list, '终态清单仍可读');
  assert.equal((list.body.data as any[]).length, 1, '终态禁传不得落新行');
  const dl = await downloadAtt(this, 'oms', id, attId);
  assert.equal(dl.status, 200, '终态存量 READY 附件仍可下载');
});

// ---------------------------------------------------------- R128-03
Then('工单满意度语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const ticket = await createTicket(this, `R128 满意度 ${RUN}-${seq}`);
  const id = Number(ticket.id);

  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 5 }), '未解决评价');
  mustOk(await emp(this, 'POST', `/api/omp/tickets/${id}/status`, { status: 'IN_PROGRESS' }), '置处理中');
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 5 }), '处理中评价');
  mustOk(
    await emp(this, 'POST', `/api/omp/tickets/${id}/status`, {
      status: 'RESOLVED',
      resolution: 'R128 已处理',
    }),
    '解决工单',
  );

  const stranger = await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 5 }, A2);
  assert.equal(stranger.status, 404, `他人评价应 404，实际 ${stranger.status}`);
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 0 }), '评分 0 越界');
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 6 }), '评分 6 越界');

  const rated = await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, {
    score: 4,
    comment: '处理及时',
  });
  mustOk(rated, '客户评价');
  assert.equal(rated.body.data.satisfactionScore, 4);
  assert.equal(rated.body.data.satisfactionComment, '处理及时');
  assert.ok(rated.body.data.ratedAt, '评价应落 ratedAt');
  assert.equal(rated.body.data.ratedBy, A);

  assertRejected(
    await oms(this, 'POST', `/api/oms/tickets/${id}/rating`, { score: 1, comment: '改评' }),
    '重复评价改评',
  );

  // 三端回读评分定版不变
  for (const [end, res] of [
    ['oms', await oms(this, 'GET', `/api/oms/tickets/${id}`)],
    ['omp', await emp(this, 'GET', `/api/omp/tickets/${id}`)],
    ['wms', await emp(this, 'GET', `/api/wms/tickets/${id}?warehouseId=${WH}`)],
  ] as const) {
    mustOk(res, `${end} 工单详情`);
    assert.equal(res.body.data.ticket.satisfactionScore, 4, `${end} 回读分数`);
    assert.equal(res.body.data.ticket.satisfactionComment, '处理及时', `${end} 回读说明`);
  }

  // CLOSED 后评价同样一次：新单解决→关闭→评价→重复拒
  const t2 = await createTicket(this, `R128 满意度关闭 ${RUN}-${seq}`);
  const id2 = Number(t2.id);
  mustOk(await emp(this, 'POST', `/api/omp/tickets/${id2}/status`, { status: 'IN_PROGRESS' }), '二单处理中');
  mustOk(
    await emp(this, 'POST', `/api/omp/tickets/${id2}/status`, { status: 'RESOLVED', resolution: '好' }),
    '二单解决',
  );
  mustOk(await oms(this, 'POST', `/api/oms/tickets/${id2}/close`), '二单客户关闭');
  const rated2 = await oms(this, 'POST', `/api/oms/tickets/${id2}/rating`, { score: 5 });
  mustOk(rated2, '关闭后评价');
  assert.equal(rated2.body.data.satisfactionScore, 5);
  assertRejected(await oms(this, 'POST', `/api/oms/tickets/${id2}/rating`, { score: 3 }), '关闭后重复评价');
});

// ---------------------------------------------------------- R128-04
Then('工单SLA扫描语义正确', { timeout: 300000 }, async function (this: FleexWorld) {
  seq += 1;
  const ruleRes = await this.client.createWarningRule({
    name: `R128工单SLA规则-${RUN}-${seq}`,
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'WORK_TICKET_SLA_TIMEOUT', thresholdHours: 1 }],
  });
  mustOk(ruleRes, '建 SLA 预警规则');
  const ruleId = Number(ruleRes.body.data.id);
  try {
    const stale = await createTicket(this, `R128 SLA超时 ${RUN}-${seq}`);
    const waiting = await createTicket(this, `R128 SLA等客户 ${RUN}-${seq}`);
    const fresh = await createTicket(this, `R128 SLA新鲜 ${RUN}-${seq}`);
    mustOk(
      await emp(this, 'POST', `/api/omp/tickets/${stale.id}/status`, { status: 'IN_PROGRESS' }),
      '超时单置处理中',
    );
    mustOk(
      await emp(this, 'POST', `/api/omp/tickets/${waiting.id}/status`, { status: 'WAITING_CUSTOMER' }),
      '等客户单置待客户',
    );
    // 时间流逝摆位：超时/等客户两单回拨 72 小时（同预警卷先例）
    await runSql(
      `UPDATE md_work_ticket SET updated_at = now() - interval '72 hours' WHERE id IN (${stale.id}, ${waiting.id}) RETURNING id`,
    );

    const messages = async (docNo: string) => {
      const res = await this.client.listWarningMessages({
        docNo,
        warningType: 'WORK_TICKET_SLA_TIMEOUT',
        ruleId,
      });
      mustOk(res, '预警消息查询');
      return res.body.data as any[];
    };
    const deadline = Date.now() + 90_000;
    let staleMsgs: any[] = [];
    while (Date.now() < deadline) {
      staleMsgs = await messages(stale.docNo);
      if (staleMsgs.length >= 1) break;
      await sleep(2000);
    }
    assert.equal(staleMsgs.length, 1, `超时工单应恰 1 条 SLA 预警，实际 ${staleMsgs.length}`);
    assert.equal(Number(staleMsgs[0].customerId), CID, 'SLA 预警落点客户');
    assert.equal(Number(staleMsgs[0].warehouseId), WH, 'SLA 预警落点仓库');
    assert.equal((await messages(waiting.docNo)).length, 0, '等客户不计 SLA 不得预警');
    assert.equal((await messages(fresh.docNo)).length, 0, '未超时工单不得预警');

    // 去重：再等一个扫描周期（cron ≤10s）仍恰 1 条
    await sleep(13_000);
    assert.equal((await messages(stale.docNo)).length, 1, '重复扫描去重仍恰 1 条');
  } finally {
    await this.client.deleteWarningRule(ruleId).catch(() => undefined);
  }
});

// ---------------------------------------------------------- R128-05
Then('工单SLA条件校验语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  seq += 1;
  assertRejected(
    await this.client.createWarningRule({
      name: `R128SLA无阈值-${RUN}-${seq}`,
      remindType: 'SYSTEM_NOTICE',
      conditions: [{ code: 'WORK_TICKET_SLA_TIMEOUT' }],
    }),
    'SLA 条件无阈值',
  );
  assertRejected(
    await this.client.createWarningRule({
      name: `R128SLA零阈值-${RUN}-${seq}`,
      remindType: 'SYSTEM_NOTICE',
      conditions: [{ code: 'WORK_TICKET_SLA_TIMEOUT', thresholdHours: 0 }],
    }),
    'SLA 条件零阈值',
  );
  assertRejected(
    await this.client.createWarningRule({
      name: `R128SLA负阈值-${RUN}-${seq}`,
      remindType: 'SYSTEM_NOTICE',
      conditions: [{ code: 'WORK_TICKET_SLA_TIMEOUT', thresholdHours: -5 }],
    }),
    'SLA 条件负阈值',
  );
  const ok = await this.client.createWarningRule({
    name: `R128SLA合法-${RUN}-${seq}`,
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'WORK_TICKET_SLA_TIMEOUT', thresholdHours: 24 }],
  });
  try {
    mustOk(ok, 'SLA 合法阈值建规则');
    const detail = await this.client.getWarningRule(Number(ok.body.data.id));
    mustOk(detail, 'SLA 规则回读');
    const conds = detail.body.data.conditions as any[];
    assert.ok(
      conds.some((c) => c.code === 'WORK_TICKET_SLA_TIMEOUT' && Number(c.thresholdHours) === 24),
      `规则条件回读应含 SLA 24 小时，实际 ${JSON.stringify(conds)}`,
    );
  } finally {
    if (ok.body.data?.id) await this.client.deleteWarningRule(Number(ok.body.data.id)).catch(() => undefined);
  }
});
