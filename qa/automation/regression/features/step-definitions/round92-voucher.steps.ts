import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 92 轮 · 充值凭证文件体黑盒（backend/README §125）。
 * ① OMS 待审充值单上传 PDF：扫描 PASSED/READY/downloadable，
 *    OMS/OMP 清单一致，下载字节逐字一致 + nosniff/no-store，
 *    响应不含 storageKey。
 * ② 他客户（客户二令牌）上传/清单/下载一律 404；审核通过后
 *    上传 409 ILLEGAL_STATE_TRANSITION；传满 5 份第 6 份拒收。
 * ③ EICAR zip 上传落 QUARANTINED/INFECTED/downloadable=false，
 *    清单明示，OMS/OMP 下载 404（隔离不可下载）。
 * 造景：0.01 dummy 充值单，收尾 OMP 驳回（已通过单不驳回，
 * 0.01 入账同既有卷口径）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r92-voucher\n', 'utf8');
const EICAR =
  'X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*';

let seq = 0;

async function makeRecharge(world: FleexWorld): Promise<number> {
  seq += 1;
  const res = await world.client.submitRecharge(A, CID, {
    currency: 'USD',
    amount: 0.01,
    serialNo: `R92-${RUN}-${seq}`,
  });
  mustOk(res, '建 R92 待审充值单');
  return (res.body.data as any).id as number;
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

Then(
  '充值凭证上传清单下载语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const id = await makeRecharge(this);
    try {
      const up = await this.client.uploadRechargeVoucher(A, id, 'r92-voucher.pdf', PDF);
      mustOk(up, '上传充值凭证');
      const att = up.body.data as any;
      assert.equal(att.status, 'READY', `凭证状态 ${JSON.stringify(att)}`);
      assert.equal(att.scanStatus, 'PASSED', 'provider=clamav 时正常凭证应 PASSED');
      assert.equal(att.downloadable, true);
      assert.equal(att.fileName, 'r92-voucher.pdf');
      assert.equal(att.sizeBytes, PDF.length);
      assert.ok(!('storageKey' in att), 'storage_key 永不回前端');

      // OMS/OMP 双面清单一致
      const omsList = await this.client.listRechargeVouchersOms(A, id);
      mustOk(omsList, 'OMS 凭证清单');
      const ompList = await this.client.listRechargeVouchersOmp(id);
      mustOk(ompList, 'OMP 凭证清单');
      assert.equal((omsList.body.data as any[]).length, 1);
      assert.deepEqual(ompList.body.data, omsList.body.data, '双面清单应一致');

      // 双面下载字节逐字一致 + 安全头
      const omsDl = await this.client.downloadRechargeVoucherRaw(
        `/api/oms/billing/recharges/${id}/voucher/${att.id}/download?account=${encodeURIComponent(A)}`,
        await omsToken(A),
      );
      assert.equal(omsDl.status, 200, `OMS 下载 HTTP ${omsDl.status}`);
      assert.ok(omsDl.bytes.equals(PDF), 'OMS 下载字节应与上传逐字一致');
      assert.equal(omsDl.headers['x-content-type-options'], 'nosniff');
      assert.ok(String(omsDl.headers['cache-control']).includes('no-store'));
      const ompDl = await this.client.downloadRechargeVoucherRaw(
        `/api/omp/recharges/${id}/voucher/${att.id}/download`,
        await employeeToken(),
      );
      assert.equal(ompDl.status, 200, `OMP 下载 HTTP ${ompDl.status}`);
      assert.ok(ompDl.bytes.equals(PDF), 'OMP 下载字节应与上传逐字一致');
    } finally {
      await this.client.rejectRecharge(id).catch(() => undefined);
    }
  },
);

Then(
  '充值凭证定界与上限语义正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const id = await makeRecharge(this);
    try {
      const up = await this.client.uploadRechargeVoucher(A, id, 'r92-own.pdf', PDF);
      mustOk(up, '本客户上传凭证');
      const attId = (up.body.data as any).id as number;

      // 他客户上传/清单/下载一律 404 不泄露存在性
      const crossUp = await this.client.uploadRechargeVoucher(A2, id, 'r92-cross.pdf', PDF);
      assert.equal(crossUp.status, 404, `他客户上传应 404，实际 ${crossUp.status}`);
      const crossList = await this.client.listRechargeVouchersOms(A2, id);
      assert.equal(crossList.status, 404, `他客户清单应 404，实际 ${crossList.status}`);
      const crossDl = await this.client.downloadRechargeVoucherRaw(
        `/api/oms/billing/recharges/${id}/voucher/${attId}/download?account=${encodeURIComponent(A2)}`,
        await omsToken(A2),
      );
      assert.equal(crossDl.status, 404, `他客户下载应 404，实际 ${crossDl.status}`);

      // 传满 5 份（含首份）后第 6 份拒收
      for (let i = 2; i <= 5; i += 1) {
        mustOk(
          await this.client.uploadRechargeVoucher(A, id, `r92-${i}.pdf`, PDF),
          `上传第 ${i} 份凭证`,
        );
      }
      const sixth = await this.client.uploadRechargeVoucher(A, id, 'r92-6.pdf', PDF);
      assert.notEqual(sixth.status, 200, `第 6 份应拒收，实际 ${sixth.status}`);
      assert.ok(
        String(sixth.body.message ?? '').includes('最多 5'),
        `上限文案实际 ${sixth.body.message}`,
      );
      const list = await this.client.listRechargeVouchersOms(A, id);
      mustOk(list, '上限后清单回读');
      assert.equal((list.body.data as any[]).length, 5, '清单应恰 5 份');
    } finally {
      await this.client.rejectRecharge(id).catch(() => undefined);
    }

    // 仅待审：审核通过后上传 409
    const approvedId = await makeRecharge(this);
    mustOk(await this.client.approveRecharge(approvedId), '审核通过充值单（非待审造景）');
    const late = await this.client.uploadRechargeVoucher(A, approvedId, 'r92-late.pdf', PDF);
    assert.equal(late.status, 409, `非待审上传应 409，实际 ${late.status}：${JSON.stringify(late.body)}`);
    assert.equal(late.body.code, 'ILLEGAL_STATE_TRANSITION');
  },
);

Then(
  '充值凭证隔离不可下载语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const id = await makeRecharge(this);
    try {
      const evil = await this.client.uploadRechargeVoucher(
        A, id, 'r92-eicar.zip', storedZip([['eicar.txt', EICAR]]),
      );
      mustOk(evil, '上传 EICAR 凭证（隔离落行非拒收）');
      const att = evil.body.data as any;
      assert.equal(att.status, 'QUARANTINED', `EICAR 状态 ${JSON.stringify(att)}`);
      assert.equal(att.scanStatus, 'INFECTED');
      assert.equal(att.downloadable, false, '隔离凭证不可下载');

      // 清单明示隔离状态（双面）
      const omsList = await this.client.listRechargeVouchersOms(A, id);
      mustOk(omsList, 'OMS 隔离清单');
      assert.equal((omsList.body.data as any[])[0].status, 'QUARANTINED');
      const ompList = await this.client.listRechargeVouchersOmp(id);
      mustOk(ompList, 'OMP 隔离清单');
      assert.equal((ompList.body.data as any[])[0].downloadable, false);

      // 双面下载一律 404
      const omsDl = await this.client.downloadRechargeVoucherRaw(
        `/api/oms/billing/recharges/${id}/voucher/${att.id}/download?account=${encodeURIComponent(A)}`,
        await omsToken(A),
      );
      assert.equal(omsDl.status, 404, `OMS 隔离下载应 404，实际 ${omsDl.status}`);
      const ompDl = await this.client.downloadRechargeVoucherRaw(
        `/api/omp/recharges/${id}/voucher/${att.id}/download`,
        await employeeToken(),
      );
      assert.equal(ompDl.status, 404, `OMP 隔离下载应 404，实际 ${ompDl.status}`);
    } finally {
      await this.client.rejectRecharge(id).catch(() => undefined);
    }
  },
);
