import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import {
  runSql,
  insertOmsRoleFixture,
  insertOmsSubAccountFixture,
  deleteOmsSubAccountFixture,
} from '../../../lib/db';
import type { FleexWorld } from '../support/world';

/**
 * 第 139 轮 · 深挖四十九轮黑盒（backend §169）：① 处置状态懒种子
 * 并发——ensureSeeded 先查后插无锁时新租户并发首访撞唯一约束整
 * 事务 500；修复后 advisory 锁串行化，只种子一份。黑盒造景：
 * JSON 快照种子租户全部处置行→清空→8 并发首访→断言全成功且
 * 恰 7 内置态→还原快照（原 id/自定义态不丢）。② OMS 账号变更
 * 行锁——停用与重置密码并发各读旧行整行回写丢更新；修复后两
 * 变更都生效：enabled=false 且 mustChangePassword=true。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();

Then('并发首访处置种子语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  const tid = seed.TENANT_ID;
  const snapLines = await runSql(
    `SELECT row_to_json(t) FROM in_disposition_state t WHERE tenant_id=${tid}`,
  );
  const snapshot = snapLines.map((l) => JSON.parse(l));
  try {
    await runSql(`DELETE FROM in_disposition_state WHERE tenant_id=${tid} RETURNING id`);
    const tok = await employeeToken();
    const results = await Promise.all(
      Array.from({ length: 8 }, () =>
        this.client.request('GET', '/api/wms/disposition-states', undefined, tok),
      ),
    );
    for (const [i, r] of results.entries()) {
      assert.equal(r.status, 200, `并发首访 #${i} HTTP ${r.status} ${JSON.stringify(r.body)}`);
      assert.equal(String(r.body.code), '0', `并发首访 #${i} code ${r.body.code}`);
      assert.equal((r.body.data as any[]).length, 7, `并发首访 #${i} 应恰 7 内置态`);
    }
    const codes = (results[0].body.data as any[]).map((s) => `${s.scope}:${s.code}`);
    assert.equal(new Set(codes).size, 7, `处置代码不得重复：${codes.join(',')}`);
    const again = await this.client.request(
      'GET',
      '/api/wms/disposition-states',
      undefined,
      tok,
    );
    assert.equal((again.body.data as any[]).length, 7, '复访仍恰 7 态不重复种子');
  } finally {
    await runSql(`DELETE FROM in_disposition_state WHERE tenant_id=${tid} RETURNING id`);
    if (snapshot.length > 0) {
      const json = JSON.stringify(snapshot).replace(/'/g, "''");
      await runSql(
        `INSERT INTO in_disposition_state SELECT * FROM jsonb_populate_recordset(null::in_disposition_state, '${json}'::jsonb) RETURNING id`,
      );
    }
  }
});

Then('并发停用重置语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  const roleId = await insertOmsRoleFixture({
    tenantId: seed.TENANT_ID,
    customerId: seed.CUSTOMER_ID,
    name: `R139角色-${RUN}`,
    permissions: [],
  });
  const account = `r139sub${RUN.toLowerCase()}`;
  const accountId = await insertOmsSubAccountFixture({
    tenantId: seed.TENANT_ID,
    customerId: seed.CUSTOMER_ID,
    account,
    roleId,
    email: 'r139@example.com',
    phone: '13800000139',
    warehouseScopeAll: true,
    warehouseIds: [],
    deviceId: seed.OMS_DEVICE_ID ?? 'qa-device',
  });
  try {
    const adminTok = await omsToken(seed.OMS_ACCOUNT);
    const q = `?account=${encodeURIComponent(seed.OMS_ACCOUNT)}`;
    const [disable, reset] = await Promise.all([
      this.client.request(
        'POST',
        `/api/oms/accounts/${account}/status${q}`,
        { enabled: false },
        adminTok,
      ),
      this.client.request(
        'POST',
        `/api/oms/accounts/${account}/reset-password${q}`,
        { newPassword: 'R139Reset!2345' },
        adminTok,
      ),
    ]);
    assert.equal(disable.status, 200, `停用 HTTP ${disable.status} ${JSON.stringify(disable.body)}`);
    assert.equal(reset.status, 200, `重置 HTTP ${reset.status} ${JSON.stringify(reset.body)}`);
    const view = await this.client.request(
      'GET',
      `/api/oms/accounts/${account}${q}`,
      undefined,
      adminTok,
    );
    assert.equal(view.status, 200, `回读 HTTP ${view.status}`);
    assert.equal(view.body.data.enabled, false, '停用不得被并发重置丢更新复活');
    assert.equal(
      view.body.data.mustChangePassword,
      true,
      '重置强制改密标记不得被并发停用回滚',
    );
  } finally {
    await deleteOmsSubAccountFixture({ accountId, roleId });
  }
});
