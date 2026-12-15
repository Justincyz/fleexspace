import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { resolve } from 'node:path';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, loginEmployee, omsToken } from '../../../lib/auth';
import { mustOk } from './wp07.steps';

/**
 * 第 63 轮 · B4 ClamAV + B5 看板字段目录 step 定义。
 * 口径：D0017 B4/B5 + database/README ClamAV 节（provider=
 * clamav 时 require-scan 强制、FOUND→QUARANTINED、clamd
 * 不可达 fail-closed 拒收不留行）+ backend/README §91（47
 * 字段目录三端同源、勾选按归属保存、取值范围同首页、公式
 * 明示、人效 NOT_COLLECTED）。页面腿（B1/B3/B5/A16）归 E2E
 * omp/oms/wms-round63-b1b5，本文件只核 REST 数据面。
 * 造景：公告管理员员工 RUN 后缀隔离（同第 55 轮先例）；
 * 看板配置场景末 PUT 回默认可见集恢复；fail-closed 腿停
 * clamd 后必重启（finally），避免污染后续卷。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const B = seed.OMS_ACCOUNT2;
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R63Emp!2345';
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r63\n', 'utf8');
// EICAR 标准测试串（非真实病毒，ClamAV 官方测试签名）。
const EICAR =
  'X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*';

let seq = 0;
let annToken: string | undefined;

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

async function announcementAdmin(world: FleexWorld): Promise<string> {
  if (annToken) return annToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R63公告角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R63 公告角色');
  const account = `r63ann${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R63公告员工', password: EMP_PW, roleId: roleRes.body.data.id },
    admin,
  );
  mustOk(empRes, '建 R63 公告员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R63 公告员工登录 ${login.status} ${JSON.stringify(body)}`);
  annToken = body.data.token as string;
  return annToken;
}

async function createDraft(world: FleexWorld): Promise<number> {
  seq += 1;
  const res = await world.client.createAnnouncement({
    title: `R63扫描公告-${RUN}-${seq}`,
    contentHtml: '<p>R63 ClamAV</p>',
    audience: 'ALL',
  });
  mustOk(res, '新建 R63 公告草稿');
  return res.body.data.id as number;
}

Then('正常附件扫描通过且 EICAR 附件隔离不可发布', async function (this: FleexWorld) {
  const token = await announcementAdmin(this);
  const annId = await createDraft(this);
  try {
    const clean = await this.client.uploadAnnouncementAttachment(annId, 'clean.pdf', PDF, token);
    mustOk(clean, '上传正常附件');
    assert.equal(clean.body.data.status, 'READY', `正常附件状态 ${JSON.stringify(clean.body.data)}`);
    assert.equal(clean.body.data.scanStatus, 'PASSED', 'provider=clamav 时正常附件应 PASSED');
    assert.equal(clean.body.data.downloadable, true);

    const evil = await this.client.uploadAnnouncementAttachment(
      annId,
      'eicar.zip',
      storedZip([['eicar.txt', EICAR]]),
      token,
    );
    mustOk(evil, '上传 EICAR 附件（隔离落行非拒收）');
    assert.equal(evil.body.data.status, 'QUARANTINED', `EICAR 状态 ${JSON.stringify(evil.body.data)}`);
    assert.equal(evil.body.data.scanStatus, 'INFECTED');
    assert.equal(evil.body.data.downloadable, false, '隔离附件不可下载');

    const pub = await this.client.publishAnnouncement(annId);
    assert.equal(pub.status, 400, `含隔离附件发布应 400，实际 ${pub.status} ${JSON.stringify(pub.body)}`);
    assert.ok(
      String(pub.body.message ?? '').includes('附件扫描未通过，不可发布: eicar.zip'),
      `发布拦截文案实际 ${pub.body.message}`,
    );
  } finally {
    await this.client.discardAnnouncement(annId);
  }
});

Then('停扫描服务上传被拒收且重启后扫描恢复', { timeout: 180000 }, async function (this: FleexWorld) {
  const token = await announcementAdmin(this);
  const annId = await createDraft(this);
  const script = resolve(__dirname, '../../../../../scripts/clamav-local.sh');
  try {
    execFileSync('bash', [script, 'stop'], { stdio: 'pipe', timeout: 60000 });
    try {
      const res = await this.client.uploadAnnouncementAttachment(annId, 'clean.pdf', PDF, token);
      assert.notEqual(res.status, 200, `clamd 停机上传应拒收，实际 ${res.status}`);
      assert.ok(
        String(res.body.message ?? '').includes('病毒扫描未完成，附件拒收（fail-closed）'),
        `fail-closed 文案实际 ${res.body.message}`,
      );
      const detail = await this.client.getAnnouncement(annId);
      mustOk(detail, '回读公告');
      const atts = (detail.body.data.attachments ?? []) as any[];
      assert.equal(atts.length, 0, `拒收不留行，实际清单 ${JSON.stringify(atts)}`);
    } finally {
      execFileSync('bash', [script, 'start'], { stdio: 'pipe', timeout: 120000 });
    }
    const ok = await this.client.uploadAnnouncementAttachment(annId, 'clean.pdf', PDF, token);
    mustOk(ok, '重启 clamd 后上传恢复');
    assert.equal(ok.body.data.scanStatus, 'PASSED');
  } finally {
    await this.client.discardAnnouncement(annId);
  }
});

// ------------------------------------------------------------ B5 看板

async function fields(world: FleexWorld, end: 'omp' | 'oms' | 'wms') {
  const token =
    end === 'omp'
      ? await employeeToken()
      : end === 'oms'
        ? await omsToken(A)
        : (await loginEmployee('wms')).token;
  const qs = end === 'oms' ? `?account=${A}` : end === 'wms' ? `?warehouseId=${seed.WAREHOUSE_ID}` : '';
  const res = await world.client.request('GET', `/api/${end}/dashboard/fields${qs}`, undefined, token);
  mustOk(res, `${end} 看板目录`);
  return res.body.data.fields as any[];
}

Then('三端看板目录完整且公式人效口径明示', async function (this: FleexWorld) {
  const omp = await fields(this, 'omp');
  const oms = await fields(this, 'oms');
  const wms = await fields(this, 'wms');
  assert.equal(omp.length, 47, `OMP 目录应 47 字段，实际 ${omp.length}`);
  const ompKeys = new Set(omp.map((f) => f.key));
  assert.equal(ompKeys.size, 47, '目录 key 不得重复');
  for (const f of omp) {
    assert.ok(f.name && f.category && f.unit !== undefined, `字段 ${f.key} 元数据齐备`);
    assert.ok(f.formula, `字段 ${f.key} 公式口径明示`);
    assert.ok(Array.isArray(f.applicableEnds) && f.applicableEnds.length > 0, `字段 ${f.key} 适用端`);
  }
  // 端过滤：OMS 无主数据与人效，WMS 无在途与余额，子集同源。
  const omsKeys = new Set(oms.map((f) => f.key));
  const wmsKeys = new Set(wms.map((f) => f.key));
  for (const k of ['customer_total', 'employee_total', 'outbound_orders_per_operator', 'picked_qty_per_operator']) {
    assert.ok(!omsKeys.has(k), `OMS 目录不应含 ${k}`);
  }
  assert.ok(!wmsKeys.has('in_transit_qty'), 'WMS 目录不应含在途');
  assert.ok(!wmsKeys.has('customer_balance_by_currency'), 'WMS 目录不应含余额');
  for (const k of omsKeys) assert.ok(ompKeys.has(k), `OMS 字段 ${k} 应同源于全目录`);
  for (const k of wmsKeys) assert.ok(ompKeys.has(k), `WMS 字段 ${k} 应同源于全目录`);
  // 公式字段与可配参数、人效 NOT_COLLECTED。
  const byKey = new Map(omp.map((f) => [f.key, f]));
  for (const k of ['inventory_turnover_rate', 'turnover_days', 'stock_to_sales_ratio']) {
    assert.ok(byKey.get(k)?.formula?.includes('÷'), `${k} 公式应明示分子分母：${byKey.get(k)?.formula}`);
  }
  const aged = byKey.get('aged_stock_qty');
  assert.ok(
    (aged?.configurableParams ?? []).some((p: any) => p.name === 'agedDays'),
    '库龄字段应带 agedDays 可配参数',
  );
  for (const k of ['outbound_orders_per_operator', 'picked_qty_per_operator']) {
    assert.equal(byKey.get(k)?.valueStatus, 'NOT_COLLECTED', `${k} 应 NOT_COLLECTED`);
  }
});

Then('看板勾选保存排序参数与归属隔离正确', async function (this: FleexWorld) {
  const tokenA = await omsToken(A);
  const tokenB = await omsToken(B);
  const get = (account: string, token: string) =>
    this.client.request('GET', `/api/oms/dashboard/config?account=${account}`, undefined, token);
  const before = await get(A, tokenA);
  mustOk(before, '读 OMS 看板配置');
  const defaultItems = before.body.data.items as any[];
  try {
    const items = [
      { key: 'stock_total_qty', visible: true, sortOrder: 2 },
      { key: 'outbound_order_count', visible: true, sortOrder: 1 },
      { key: 'aged_stock_qty', visible: true, sortOrder: 3, params: { agedDays: 45 } },
      { key: 'in_transit_qty', visible: false, sortOrder: 4 },
    ];
    const put = await this.client.request(
      'PUT',
      `/api/oms/dashboard/config?account=${A}`,
      { items },
      tokenA,
    );
    mustOk(put, '保存 OMS 看板勾选');
    assert.equal(put.body.data.customized, true);
    assert.equal(put.body.data.ownerKey, A);
    const back = await get(A, tokenA);
    mustOk(back, '回读 OMS 看板配置');
    const backItems = [...back.body.data.items].sort((x: any, y: any) => x.sortOrder - y.sortOrder);
    assert.deepEqual(
      backItems.map((i: any) => i.key),
      ['outbound_order_count', 'stock_total_qty', 'aged_stock_qty', 'in_transit_qty'],
      '顺序按 sortOrder 持久',
    );
    assert.equal(backItems[2].params?.agedDays, 45, '可配参数持久');
    assert.equal(backItems[3].visible, false, '显隐持久');

    // 归属隔离：他账号配置不受影响（仍为其原形态，不含本场景参数）。
    const other = await get(B, tokenB);
    mustOk(other, '读他账号看板配置');
    const otherAged = (other.body.data.items as any[]).find((i) => i.key === 'aged_stock_qty');
    assert.notEqual(otherAged?.params?.agedDays, 45, '他账号不应被本账号勾选污染');

    // 三路 400：非法 key / 重复 / 不适用本端（主数据字段）。
    for (const [label, bad] of [
      ['非法', [{ key: 'no_such_field', visible: true, sortOrder: 1 }]],
      [
        '重复',
        [
          { key: 'stock_total_qty', visible: true, sortOrder: 1 },
          { key: 'stock_total_qty', visible: false, sortOrder: 2 },
        ],
      ],
      ['不适用', [{ key: 'customer_total', visible: true, sortOrder: 1 }]],
    ] as Array<[string, unknown]>) {
      const res = await this.client.request(
        'PUT',
        `/api/oms/dashboard/config?account=${A}`,
        { items: bad },
        tokenA,
      );
      assert.equal(res.status, 400, `${label} key 应 400，实际 ${res.status} ${JSON.stringify(res.body)}`);
    }
  } finally {
    // 恢复默认可见集形态，避免污染后续卷/页面腿。
    await this.client.request(
      'PUT',
      `/api/oms/dashboard/config?account=${A}`,
      { items: defaultItems },
      tokenA,
    );
  }
});

Then('三端看板取值范围与公式逐值正确', async function (this: FleexWorld) {
  const keys =
    'stock_total_qty,stock_defective_qty,outbound_deducted_qty,inventory_turnover_rate,turnover_days,' +
    'stock_to_sales_ratio,fee_incurred_by_currency,outbound_orders_per_operator';
  const ompRes = await this.client.request(
    'GET',
    `/api/omp/dashboard/values?keys=${keys}`,
    undefined,
    await employeeToken(),
  );
  mustOk(ompRes, 'OMP 看板取值');
  const omp = ompRes.body.data;
  assert.equal(omp.scope, 'ALL_TENANT');
  assert.equal(omp.dayAttribution, 'SERVER_DATE');
  const v = new Map((omp.values as any[]).map((x) => [x.key, x]));
  assert.deepEqual(
    (omp.values as any[]).map((x) => x.key),
    keys.split(','),
    '显式 keys 顺序回值',
  );
  const stock = (v.get('stock_total_qty').value as number) - (v.get('stock_defective_qty').value as number); // 周转分母=期末正品在库（总在库含次品）
  const deducted = v.get('outbound_deducted_qty').value as number;
  assert.ok(stock >= 0 && deducted >= 0, '在库/扣减非负');
  // 公式逐值：周转率 = 扣减 ÷ 期末在库（分母 0 时 null 明示）。
  const rate = v.get('inventory_turnover_rate');
  if (stock > 0) {
    assert.ok(
      Math.abs(rate.value - deducted / stock) < 0.0001,
      `周转率应 ${deducted}/${stock}，实际 ${rate.value} note=${rate.note}`,
    );
    if (rate.value > 0) {
      const days = v.get('turnover_days').value as number;
      assert.ok(Math.abs(days - 7 / rate.value) < 0.01, `周转天数应 7/周转率，实际 ${days}`);
      const ratio = v.get('stock_to_sales_ratio').value as number;
      assert.ok(
        Math.abs(ratio - stock / (deducted / 7)) < 0.01,
        `存销比应 在库/日均扣减，实际 ${ratio}`,
      );
    }
  } else {
    assert.equal(rate.value, null, '分母为 0 周转率 null 不臆造');
    assert.ok(rate.note, 'null 须 note 明示原因');
  }
  const fee = v.get('fee_incurred_by_currency');
  assert.equal(fee.value, null, '逐币种字段单值 null');
  assert.ok(Array.isArray(fee.valuesByCurrency), '逐币种单列不折算');
  const labor = v.get('outbound_orders_per_operator');
  assert.equal(labor.value, null, '人效恒 null');
  assert.equal(labor.valueStatus, 'NOT_COLLECTED');

  const omsRes = await this.client.request(
    'GET',
    `/api/oms/dashboard/values?account=${A}&keys=stock_total_qty`,
    undefined,
    await omsToken(A),
  );
  mustOk(omsRes, 'OMS 看板取值');
  assert.equal(omsRes.body.data.scope, 'CUSTOMER');
  assert.equal(omsRes.body.data.customerId, seed.CUSTOMER_ID);

  const wmsRes = await this.client.request(
    'GET',
    `/api/wms/dashboard/values?warehouseId=${seed.WAREHOUSE_ID}&keys=stock_total_qty,fee_incurred_by_currency`,
    undefined,
    (await loginEmployee('wms')).token,
  );
  mustOk(wmsRes, 'WMS 看板取值');
  assert.equal(wmsRes.body.data.scope, 'WAREHOUSE');
  assert.equal(wmsRes.body.data.warehouseId, seed.WAREHOUSE_ID);
});
