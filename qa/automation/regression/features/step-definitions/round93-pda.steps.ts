import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 93 轮 · PDA 设备与扫码面黑盒（backend/README §127/§128）。
 * ① OMP 签发一次性绑定令牌 → WMS 注册换设备凭证 → 心跳；
 *    令牌复用 400；未知仓签发 404；列表不回 credentialHash。
 * ② 无/错设备凭证 403、绑仓不一致 403；未知码 UNKNOWN；
 *    ARRIVAL_SCAN 未匹配 NEEDS_CONFIRM，同 clientActionId
 *    重发 duplicate=true；离线批量补传逐条同序；任务队列。
 * ③ 停用后心跳/解析 403，启用恢复；不存在设备启停 404。
 * 造景：种子仓签发注册 dummy 设备（序列号带 RUN 唯一），
 * 收尾停用（停用代删除口径，不留启用残留）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const WH = seed.WAREHOUSE_ID;

let seq = 0;

interface Device {
  deviceId: number;
  credential: string;
  serial: string;
}

async function registerDevice(world: FleexWorld): Promise<Device> {
  seq += 1;
  const serial = `R93-${RUN}-${seq}`;
  const issued = await world.client.issuePdaBindToken(WH);
  mustOk(issued, 'OMP 签发绑定令牌');
  const bindToken = (issued.body.data as any).bindToken as string;
  assert.ok(bindToken && bindToken.length >= 20, '绑定令牌明文应回一次');
  const reg = await world.client.registerPdaDevice({
    bindToken,
    deviceSerial: serial,
    vendor: 'UROVO',
    model: 'DT50',
    appVersion: '1.0.0',
  });
  mustOk(reg, 'WMS 设备注册');
  const data = reg.body.data as any;
  assert.equal(data.warehouseId, WH, '注册应绑签发仓库');
  assert.ok(data.deviceCredential, '设备凭证应仅此一次回明文');
  return { deviceId: data.deviceId, credential: data.deviceCredential, serial };
}

Then(
  'PDA 签发注册心跳语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    // 未知仓库签发 404
    const badIssue = await this.client.issuePdaBindToken(999999999);
    assert.equal(badIssue.status, 404, `未知仓签发应 404，实际 ${badIssue.status}`);

    const dev = await registerDevice(this);
    try {
      // 心跳：带双因子通过，回强制升级标记
      const hb = await this.client.pdaHeartbeat(dev, {
        appVersion: '1.0.0',
        batteryPercent: 88,
        pendingSyncCount: 0,
      });
      mustOk(hb, '设备心跳');
      assert.equal((hb.body.data as any).forceUpgrade, false);
      assert.ok('latestVersion' in (hb.body.data as any), '心跳应回最新版本');

      // 令牌一次性：新签令牌注册一台后复用回 400
      const issued = await this.client.issuePdaBindToken(WH);
      mustOk(issued, '签发一次性探针令牌');
      const token = (issued.body.data as any).bindToken as string;
      const body = {
        bindToken: token,
        deviceSerial: `R93-${RUN}-once`,
        vendor: 'PHONE',
        model: 'Pixel',
        appVersion: '1.0.0',
      };
      const first = await this.client.registerPdaDevice(body);
      mustOk(first, '令牌首用注册');
      const reuse = await this.client.registerPdaDevice(body);
      assert.equal(reuse.status, 400, `令牌复用应 400，实际 ${reuse.status}：${JSON.stringify(reuse.body)}`);
      await this.client.disablePdaDevice((first.body.data as any).deviceId).catch(() => undefined);

      // 设备列表回读：本设备在列、不回凭证哈希
      const list = await this.client.listPdaDevices({ warehouseId: WH, size: 200 });
      mustOk(list, 'OMP 设备列表');
      const items = (list.body.data as any).items as any[];
      const mine = items.find((d) => d.id === dev.deviceId);
      assert.ok(mine, `设备 ${dev.deviceId} 应在列表中`);
      assert.equal(mine.deviceSerial, dev.serial);
      assert.equal(mine.enabled, true);
      assert.ok(!('credentialHash' in mine), '列表永不回凭证哈希');
      assert.ok(!JSON.stringify(mine).includes(dev.credential), '列表不回凭证明文');
    } finally {
      await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
    }
  },
);

Then(
  'PDA 凭证守卫与幂等补传语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const dev = await registerDevice(this);
    try {
      // 无设备凭证 403
      const noCred = await this.client.pdaResolve({}, { warehouseId: WH, barcode: `R93-UNK-${RUN}` });
      assert.equal(noCred.status, 403, `无凭证解析应 403，实际 ${noCred.status}`);
      // 错凭证 403
      const wrong = await this.client.pdaResolve(
        { deviceId: dev.deviceId, credential: 'wrong-credential' },
        { warehouseId: WH, barcode: `R93-UNK-${RUN}` },
      );
      assert.equal(wrong.status, 403, `错凭证解析应 403，实际 ${wrong.status}`);
      // 绑仓不一致 403
      const wrongWh = await this.client.pdaResolve(dev, {
        warehouseId: WH + 999999,
        barcode: `R93-UNK-${RUN}`,
      });
      assert.equal(wrongWh.status, 403, `绑仓不一致应 403，实际 ${wrongWh.status}`);

      // 未知码解析 UNKNOWN 明示不报错
      const resolved = await this.client.pdaResolve(dev, {
        warehouseId: WH,
        barcode: `R93-UNK-${RUN}`,
        context: 'RECEIVING',
      });
      mustOk(resolved, '未知码解析');
      assert.equal((resolved.body.data as any).codeType, 'UNKNOWN');
      assert.equal((resolved.body.data as any).found, false);

      // 到仓未匹配 NEEDS_CONFIRM + 同 clientActionId 幂等
      const action = {
        clientActionId: `r93-${RUN}-act1`,
        action: 'ARRIVAL_SCAN',
        barcode: `R93-NOPE-${RUN}`,
      };
      const first = await this.client.pdaSubmitAction(dev, action);
      mustOk(first, '到仓扫描提交');
      assert.equal((first.body.data as any).result, 'NEEDS_CONFIRM');
      assert.equal((first.body.data as any).duplicate, false);
      const dup = await this.client.pdaSubmitAction(dev, action);
      mustOk(dup, '同 clientActionId 重发');
      assert.equal((dup.body.data as any).duplicate, true, '重发应回原回执 duplicate=true');
      assert.equal((dup.body.data as any).result, 'NEEDS_CONFIRM');

      // 离线批量补传：逐条同序，含一条重复
      const batch = await this.client.pdaBatchSync(dev, [
        action,
        { clientActionId: `r93-${RUN}-act2`, action: 'ARRIVAL_SCAN', barcode: `R93-NOPE2-${RUN}` },
      ]);
      mustOk(batch, '离线批量补传');
      const receipts = (batch.body.data as any).receipts as any[];
      assert.equal(receipts.length, 2, '补传回执应逐条');
      assert.equal(receipts[0].clientActionId, action.clientActionId, '回执同序①');
      assert.equal(receipts[0].duplicate, true);
      assert.equal(receipts[1].clientActionId, `r93-${RUN}-act2`, '回执同序②');
      assert.equal(receipts[1].duplicate, false);

      // 任务队列回数组
      const tasks = await this.client.pdaNextTasks(dev, WH, 10);
      mustOk(tasks, '任务队列');
      assert.ok(Array.isArray((tasks.body.data as any).tasks), 'tasks 应为数组');
    } finally {
      await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
    }
  },
);

Then(
  'PDA 停用启用语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const dev = await registerDevice(this);
    try {
      mustOk(
        await this.client.pdaHeartbeat(dev, { appVersion: '1.0.0' }),
        '停用前心跳',
      );
      const disabled = await this.client.disablePdaDevice(dev.deviceId);
      mustOk(disabled, '停用设备');
      assert.equal((disabled.body.data as any).enabled, false);

      // 停用即全扫码端点 403（心跳 + 解析抽验）
      const hb = await this.client.pdaHeartbeat(dev, { appVersion: '1.0.0' });
      assert.equal(hb.status, 403, `停用后心跳应 403，实际 ${hb.status}`);
      const resolved = await this.client.pdaResolve(dev, {
        warehouseId: WH,
        barcode: `R93-UNK-${RUN}`,
      });
      assert.equal(resolved.status, 403, `停用后解析应 403，实际 ${resolved.status}`);

      // 启用恢复
      const enabled = await this.client.enablePdaDevice(dev.deviceId);
      mustOk(enabled, '启用设备');
      assert.equal((enabled.body.data as any).enabled, true);
      mustOk(
        await this.client.pdaHeartbeat(dev, { appVersion: '1.0.0' }),
        '启用后心跳恢复',
      );

      // 不存在设备启停 404（他租户同口径不泄露）
      const ghostDisable = await this.client.disablePdaDevice(999999999);
      assert.equal(ghostDisable.status, 404, `不存在设备停用应 404，实际 ${ghostDisable.status}`);
      const ghostEnable = await this.client.enablePdaDevice(999999999);
      assert.equal(ghostEnable.status, 404, `不存在设备启用应 404，实际 ${ghostEnable.status}`);
    } finally {
      await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
    }
  },
);
