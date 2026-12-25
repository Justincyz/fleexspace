import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 117 轮 · 深挖十九/二十轮 + 客户编辑/OMS 截单黑盒 REST 面
 * （frontend/README §114/§115、backend/README §145）。
 * 造景全走 REST，隔离客户/订单/设备带 RUN 唯一标记：
 * ① OMP 客户编辑 POST /api/omp/customers/{id}：改名+联系方式
 *    回读、null 维不改、空串清除可空维、名称空白 400、可用仓
 *    悬空引用 400、未知客户 404；CUSTOMER_UPDATED 审计 detail
 *    只落字段名不落联系方式原文。
 * ② OMS 发起截单：种子客户提交单后本账号发起成功落截单单、
 *    重复发起 409、他客户账号（种子二号）打本单 404 不泄露。
 *    收尾 WMS 确认截单闭环释放锁定，不留悬空。
 * ③ 审计 keyword 收窄：detail 独有子串（联系邮箱字段名）
 *    keyword 零命中，动作名 keyword 命中同一行。
 * ④ PDA 首注册 PDA_DEVICE_REGISTERED 审计行回读，detail 不含
 *    设备凭证明文；收尾停用设备。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

Then('客户编辑语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const admin = `r117adm${RUN.toLowerCase()}`;
  const created = await this.client.createCustomer({
    name: `R117客户-${RUN}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [seed.WAREHOUSE_ID],
  });
  mustOk(created, '建 R117 隔离客户');
  const custId = (created.body.data as any).id as number;

  const email = `r117-${RUN.toLowerCase()}@example.com`;
  const upd = await emp(this, 'POST', `/api/omp/customers/${custId}`, {
    name: `R117客户改-${RUN}`,
    company: 'R117 Company',
    contactEmail: email,
    contactPhone: '13700000000',
  });
  mustOk(upd, '客户编辑更新');
  const d = upd.body.data as any;
  assert.equal(d.name, `R117客户改-${RUN}`, '改名应回读');
  assert.equal(d.company, 'R117 Company');
  assert.equal(d.contactEmail, email, '联系邮箱应回读');
  assert.equal(d.contactPhone, '13700000000');

  // null 维不改：只改 country，其余保持
  const upd2 = await emp(this, 'POST', `/api/omp/customers/${custId}`, { country: 'US' });
  mustOk(upd2, '客户编辑仅改国家');
  assert.equal((upd2.body.data as any).name, `R117客户改-${RUN}`, 'null 维不得改名');
  assert.equal((upd2.body.data as any).contactEmail, email, 'null 维不得清联系邮箱');

  // 空串清除可空维
  const upd3 = await emp(this, 'POST', `/api/omp/customers/${custId}`, { company: '' });
  mustOk(upd3, '空串清除公司');
  assert.ok(!(upd3.body.data as any).company, `空串应清除 company：${JSON.stringify(upd3.body.data)}`);

  // 名称空白 400、可用仓悬空 400、未知客户 404
  const blank = await emp(this, 'POST', `/api/omp/customers/${custId}`, { name: '  ' });
  assert.equal(blank.status, 400, `名称空白应 400，实际 ${blank.status}：${JSON.stringify(blank.body)}`);
  const bogusWh = await emp(this, 'POST', `/api/omp/customers/${custId}`, {
    usableWarehouseIds: [999999999],
  });
  assert.equal(bogusWh.status, 400, `可用仓悬空应 400，实际 ${bogusWh.status}：${JSON.stringify(bogusWh.body)}`);
  const missing = await emp(this, 'POST', '/api/omp/customers/999999999', { name: 'x' });
  assert.equal(missing.status, 404, `未知客户应 404，实际 ${missing.status}`);

  // 审计：CUSTOMER_UPDATED 行 detail 只落字段名、不落联系方式原文
  const audit = await this.client.listAuditLogs({
    action: 'CUSTOMER_UPDATED',
    targetId: custId,
    size: 50,
  });
  mustOk(audit, 'CUSTOMER_UPDATED 审计回读');
  const rows = (audit.body.data as any).items as any[];
  assert.ok(rows.length >= 1, `客户编辑审计应有行：${JSON.stringify(rows)}`);
  for (const r of rows) {
    assert.ok(!String(r.detail ?? '').includes(email), `审计 detail 不得落联系邮箱原文：${JSON.stringify(r)}`);
    assert.ok(!String(r.detail ?? '').includes('13700000000'), '审计 detail 不得落联系电话原文');
  }
  assert.ok(
    rows.some((r) => String(r.detail ?? '').includes('contactEmail')),
    `审计 detail 应落字段名 contactEmail：${JSON.stringify(rows)}`,
  );
});

Then('OMS发起截单语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, 1);
  mustOk(created, '建 R117 出库单');
  const orderId = (created.body.data as any).id as number;
  mustOk(await this.client.submitOutboundOrder(A, orderId), '提交 R117 出库单');

  const token = await omsToken(A);
  const req = await this.client.request(
    'POST',
    `/api/oms/outbound-orders/${orderId}/request-interception?account=${encodeURIComponent(A)}&reason=${encodeURIComponent('R117 客户取消')}`,
    undefined,
    token,
  );
  mustOk(req, 'OMS 发起截单');
  const interception = req.body.data as any;
  assert.ok(interception.id, `截单单应回 id：${JSON.stringify(interception)}`);

  // 重复发起 409
  const again = await this.client.request(
    'POST',
    `/api/oms/outbound-orders/${orderId}/request-interception?account=${encodeURIComponent(A)}`,
    undefined,
    token,
  );
  assert.equal(again.status, 409, `重复发起截单应 409，实际 ${again.status}：${JSON.stringify(again.body)}`);

  // 他客户账号打本单 404（不泄露存在性）
  const token2 = await omsToken(A2);
  const foreign = await this.client.request(
    'POST',
    `/api/oms/outbound-orders/${orderId}/request-interception?account=${encodeURIComponent(A2)}`,
    undefined,
    token2,
  );
  assert.equal(foreign.status, 404, `他客户发起截单应 404，实际 ${foreign.status}：${JSON.stringify(foreign.body)}`);

  // 收尾：WMS 确认截单闭环（释放锁定、订单取消）
  mustOk(await this.client.confirmInterception(interception.id), 'WMS 确认截单收尾');
});

Then('审计keyword收窄语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  // detail 独有子串 contactEmail（字段名只在 detail）keyword 零命中
  const byDetail = await this.client.listAuditLogs({
    action: 'CUSTOMER_UPDATED',
    keyword: 'contactEmail',
    size: 50,
  });
  mustOk(byDetail, 'keyword=detail 子串查询');
  const detailRows = (byDetail.body.data as any).items as any[];
  assert.equal(
    detailRows.length,
    0,
    `keyword 不得搜 detail 原文，contactEmail 应零命中：${JSON.stringify(detailRows)}`,
  );

  // 动作名 keyword 命中
  const byAction = await this.client.listAuditLogs({
    action: 'CUSTOMER_UPDATED',
    keyword: 'CUSTOMER_UPDATED',
    size: 50,
  });
  mustOk(byAction, 'keyword=动作名查询');
  const actionRows = (byAction.body.data as any).items as any[];
  assert.ok(actionRows.length >= 1, 'keyword 搜动作名应命中 CUSTOMER_UPDATED 行');
  assert.ok(actionRows.every((r) => r.action === 'CUSTOMER_UPDATED'));
});

Then('PDA注册审计语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const issued = await this.client.issuePdaBindToken(seed.WAREHOUSE_ID);
  mustOk(issued, '签发 R117 绑定令牌');
  const bindToken = (issued.body.data as any).bindToken as string;
  const reg = await this.client.registerPdaDevice({
    bindToken,
    deviceSerial: `R117-${RUN}`,
    vendor: 'UROVO',
    model: 'DT50',
    appVersion: '1.0.0',
  });
  mustOk(reg, 'R117 设备注册');
  const deviceId = (reg.body.data as any).deviceId as number;
  const credential = (reg.body.data as any).deviceCredential as string;
  try {
    const audit = await this.client.listAuditLogs({
      action: 'PDA_DEVICE_REGISTERED',
      targetId: deviceId,
      size: 50,
    });
    mustOk(audit, 'PDA_DEVICE_REGISTERED 审计回读');
    const rows = (audit.body.data as any).items as any[];
    assert.equal(rows.length, 1, `PDA 首注册审计应恰一行：${JSON.stringify(rows)}`);
    assert.ok(
      !String(rows[0].detail ?? '').includes(credential),
      '审计 detail 不得落设备凭证明文',
    );
    assert.ok(
      !String(rows[0].detail ?? '').includes(bindToken),
      '审计 detail 不得落绑定令牌原文',
    );
  } finally {
    await this.client.disablePdaDevice(deviceId).catch(() => undefined);
  }
});
