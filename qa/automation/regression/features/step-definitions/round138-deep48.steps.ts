import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 138 轮 · 深挖四十八轮黑盒（backend §168）：① 入站字段长度
 * 毒单——推单/预报字段超列长此前落库撞 varchar 整事务 500、
 * ERP 重推反复毒单；修复后结构校验明示 REJECTED 回执（errors
 * 点名字段），且不影响后续正常单。② 计价配置审计缺口——分区
 * 方案保存/段表导入/物流费分区行替换/模板同步四处整表替换
 * 此前零审计；修复后四动作各落一条审计，detail 不落价格原文。
 * 连接登记/开通/签名推单同第 77 轮口径。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R138Emp!2345';

let seq = 0;
let intTok: string | undefined;
const connIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R138对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R138 角色');
  const account = `r138int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R138对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R138 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R138 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of connIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
      .catch(() => undefined);
  }
});

interface Cred {
  id: number;
  appKey: string;
  secret: string;
}

async function openConnection(world: FleexWorld): Promise<Cred> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `R138ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(res, '登记 R138 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const issued = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(issued, '开通 R138 连接');
  const d = issued.body.data as any;
  return { id, appKey: d.appKey, secret: d.secret };
}

async function signedPush(world: FleexWorld, cred: Cred, path: string, bodyObj: unknown) {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}${path}`, {
    method: 'POST',
    headers: {
      'X-App-Key': cred.appKey,
      'X-Timestamp': ts,
      'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json()) as any;
  return { status: resp.status, parsed };
}

function orderBody(externalOrderNo: string, extra: Record<string, unknown> = {}) {
  return {
    externalOrderNo,
    businessIdentityKey: `PLAT-${RUN}-${seq}-${externalOrderNo.slice(0, 40)}`,
    platformOrderNo: `PLAT-${RUN}-${seq}`,
    externalWarehouseCode: 'DEVWH01',
    externalChannelCode: 'USPS',
    recipientName: 'Buyer',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1 Main St',
    recipientZip: '90210',
    declaredAmount: 19.99,
    declaredCurrency: 'USD',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
    ...extra,
  };
}

Then('超长入站字段拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const cred = await openConnection(this);

  // externalOrderNo 200 字符超列长 128：REJECTED 回执而非 500
  seq += 1;
  const longNo = await signedPush(this, cred, '/openapi/v1/orders',
    orderBody('X'.repeat(200)));
  assert.equal(longNo.status, 200,
    `超长单号推单应 200 回执不 500，实际 ${longNo.status} ${JSON.stringify(longNo.parsed)}`);
  assert.equal(longNo.parsed.data.outcome, 'REJECTED',
    `超长单号应 REJECTED，实际 ${JSON.stringify(longNo.parsed.data)}`);
  assert.ok((longNo.parsed.data.errors as string[]).some((e) => e.includes('externalOrderNo')),
    `errors 应点名 externalOrderNo，实际 ${JSON.stringify(longNo.parsed.data.errors)}`);

  // recipientAddress 300 字符超列长 256：同口径明示拒绝
  seq += 1;
  const longAddr = await signedPush(this, cred, '/openapi/v1/orders',
    orderBody(`R138-ADDR-${RUN}-${seq}`, { recipientAddress: 'A'.repeat(300) }));
  assert.equal(longAddr.status, 200,
    `超长地址推单应 200 回执不 500，实际 ${longAddr.status}`);
  assert.equal(longAddr.parsed.data.outcome, 'REJECTED',
    `超长地址应 REJECTED，实际 ${JSON.stringify(longAddr.parsed.data)}`);
  assert.ok((longAddr.parsed.data.errors as string[]).some((e) => e.includes('recipientAddress')),
    `errors 应点名 recipientAddress，实际 ${JSON.stringify(longAddr.parsed.data.errors)}`);

  // 预报 trackingNo 100 字符超列长 64：REJECTED 不 500
  seq += 1;
  const longTrk = await signedPush(this, cred, '/openapi/v1/inbound-forecasts', {
    externalForecastNo: `R138-FC-${RUN}-${seq}`,
    businessIdentityKey: `FC-R138-${RUN}-${seq}`,
    externalWarehouseCode: 'DEVWH01',
    trackingNo: 'T'.repeat(100),
    arrivalType: 'CARTON',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
  });
  assert.equal(longTrk.status, 200,
    `超长跟踪号预报应 200 回执不 500，实际 ${longTrk.status} ${JSON.stringify(longTrk.parsed)}`);
  assert.equal(longTrk.parsed.data.outcome, 'REJECTED',
    `超长跟踪号预报应 REJECTED，实际 ${JSON.stringify(longTrk.parsed.data)}`);
  assert.ok((longTrk.parsed.data.errors as string[]).some((e) => e.includes('trackingNo')),
    `errors 应点名 trackingNo，实际 ${JSON.stringify(longTrk.parsed.data.errors)}`);

  // 毒单不堵后续：正常单照常 ACCEPTED 进池
  seq += 1;
  const okNo = `R138-OK-${RUN}-${seq}`;
  const ok = await signedPush(this, cred, '/openapi/v1/orders', orderBody(okNo));
  assert.equal(ok.status, 200, `正常推单 HTTP ${ok.status}`);
  assert.equal(ok.parsed.data.outcome, 'ACCEPTED',
    `毒单后正常单应 ACCEPTED，实际 ${JSON.stringify(ok.parsed.data)}`);
});

Then('计价配置审计语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  const tag = `${RUN}-${seq}`;
  const auditOf = async (action: string, targetId: number) => {
    const res = await this.client.listAuditLogs({ action, targetId, size: 50 });
    mustOk(res, `审计查询 ${action}`);
    return ((res.body.data as any).items ?? []) as any[];
  };

  // ① 分区方案保存 → ZONE_SCHEME_SAVED
  const scheme = await this.client.saveZoneScheme({
    name: `R138分区-${tag}`,
    country: 'US',
    rows: [{ zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' }],
  });
  mustOk(scheme, '建 R138 分区方案');
  const schemeId = (scheme.body.data as any).scheme.id as number;
  assert.ok((await auditOf('ZONE_SCHEME_SAVED', schemeId)).length >= 1,
    '分区方案保存应落 ZONE_SCHEME_SAVED 审计');

  // ② 模板段表导入 → FREIGHT_BANDS_IMPORTED（detail 不落价格原文）
  const tpl = await this.client.saveFreightTemplate({
    name: `R138模板-${tag}`,
    zoneSchemeId: schemeId,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(tpl, '建 R138 模板');
  const templateId = (tpl.body.data as any).id as number;
  mustOk(await this.client.importTemplateBands(templateId, {
    targetUnit: 'KG',
    overwriteConfirmed: false,
    rows: [{ rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z2: 7.77 } }],
  }), '导入 R138 模板段表');
  const bandAudits = await auditOf('FREIGHT_BANDS_IMPORTED', templateId);
  assert.ok(bandAudits.length >= 1, '段表导入应落 FREIGHT_BANDS_IMPORTED 审计');
  for (const it of bandAudits) {
    assert.ok(!JSON.stringify(it.detail ?? it).includes('7.77'),
      `段表导入审计 detail 不得落价格原文，实际 ${JSON.stringify(it.detail ?? it)}`);
  }

  // ③ 物流费分区行替换 → FREIGHT_ZONE_ROWS_REPLACED
  const freight = await this.client.createFreightFromTemplate({
    templateId,
    name: `R138物流费-${tag}`,
    channelCode: `R138CH-${tag}`,
  });
  mustOk(freight, '由模板生成 R138 物流费');
  const freightId = (freight.body.data as any).id as number;
  mustOk(await this.client.replaceFreightZoneRows(freightId, [
    { zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' },
  ]), '替换 R138 分区行');
  assert.ok((await auditOf('FREIGHT_ZONE_ROWS_REPLACED', freightId)).length >= 1,
    '分区行替换应落 FREIGHT_ZONE_ROWS_REPLACED 审计');

  // ④ 模板同步 → FREIGHT_SYNCED_FROM_TEMPLATE
  mustOk(await this.client.syncFreightFromTemplate(freightId), 'R138 模板同步');
  assert.ok((await auditOf('FREIGHT_SYNCED_FROM_TEMPLATE', freightId)).length >= 1,
    '模板同步应落 FREIGHT_SYNCED_FROM_TEMPLATE 审计');
});
