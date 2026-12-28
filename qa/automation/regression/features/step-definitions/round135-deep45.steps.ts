import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 135 轮 · 深挖四十五轮黑盒（backend §165）：① 公告确认并发
 * 幂等——acknowledge 先查后插无锁时 8 并发同账号确认撞
 * uq_platform_announcement_ack 整事务 500；修复后须全成功、
 * ack 只落一条、popup-pending 出清。② 建员工角色悬空引用——
 * roleId 不存在/他租户此前落库后权限装配无落点；修复后明示
 * 拒绝（getRole NOT_FOUND）且员工不落库，本租户角色放行对照。
 * 跨租户角色以直插夹具行摆位（黑盒不可达他租户建角色面，
 * 同既有先例），断言全走 REST + ack/员工落库计数核对。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

async function countRows(sql: string): Promise<number> {
  const rows = (await runSql(sql)) as string[];
  const nums = rows.map((s) => s.trim()).filter((s) => /^\d+$/.test(s));
  return Number(nums.pop() ?? -1);
}

Then('并发公告确认幂等语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  const created = await this.client.createAnnouncement({
    title: `R135并发确认公告-${RUN}-${seq}`,
    contentHtml: '<p>R135 ack</p>',
    audience: 'ALL',
    targetCustomerIds: [],
  });
  mustOk(created, '新建公告草稿');
  const id = Number(created.body.data.id);
  try {
    mustOk(await this.client.publishAnnouncement(id), '发布公告');
    const account = seed.OMS_ACCOUNT;
    const token = await omsToken(account);
    const ackPath = `/api/oms/announcements/${id}/ack?account=${encodeURIComponent(account)}`;
    const results = await Promise.all(
      Array.from({ length: 8 }, () => this.client.request('POST', ackPath, undefined, token)),
    );
    for (const [i, res] of results.entries()) {
      mustOk(res, `并发确认 #${i} 不得 500`);
      assert.equal(res.body.data.announcementId, id, `#${i} ack 公告 id`);
      assert.equal(res.body.data.account, account, `#${i} ack 账号`);
    }
    // 同一时刻两种精度表示（落库回读微秒 vs 内存纳秒）按毫秒归一比对
    const confirmedAts = new Set(
      results.map((r) => new Date(r.body.data.confirmedAt).getTime()),
    );
    assert.equal(confirmedAts.size, 1, `并发确认须同落一条 confirmedAt：${[...confirmedAts]}`);
    const ackCount = await countRows(
      `SELECT count(*) FROM platform_announcement_ack WHERE tenant_id=${seed.TENANT_ID} AND announcement_id=${id} AND account='${account}'`,
    );
    assert.equal(ackCount, 1, 'ack 只落一条');
    // 串行重复确认同样幂等
    mustOk(await this.client.request('POST', ackPath, undefined, token), '重复确认幂等');
    assert.equal(
      await countRows(
        `SELECT count(*) FROM platform_announcement_ack WHERE tenant_id=${seed.TENANT_ID} AND announcement_id=${id} AND account='${account}'`,
      ),
      1,
      '重复确认后仍只一条',
    );
    // popup 待确认集出清
    const pending = await this.client.request(
      'GET',
      `/api/oms/announcements/popup-pending?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
    mustOk(pending, 'popup-pending 回读');
    assert.ok(
      !(pending.body.data as any[]).some((a) => Number(a.id) === id),
      '确认后 popup 待确认集不得再含该公告',
    );
  } finally {
    await this.client.discardAnnouncement(id).catch(() => undefined);
  }
});

Then('幽灵跨租户角色拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  // 跨租户角色夹具行（tenant 999999 黑盒不可达面直插，用后删除）
  const crossName = `R135他租户角色-${RUN}-${seq}`;
  const inserted = (await runSql(
    `INSERT INTO platform_role (tenant_id, created_at, updated_at, name) VALUES (999999, now(), now(), '${crossName}') RETURNING id`,
  )) as string[];
  const crossRoleId = Number(inserted.map((s) => s.trim()).filter((s) => /^\d+$/.test(s)).pop());
  assert.ok(crossRoleId > 0, `跨租户角色夹具 id：${inserted}`);
  try {
    for (const [label, roleId] of [
      ['幽灵角色', 999_999_999],
      ['跨租户角色', crossRoleId],
    ] as const) {
      const account = `r135${label === '幽灵角色' ? 'ghost' : 'cross'}${RUN.toLowerCase()}${seq}`;
      const res = await emp(this, 'POST', '/api/omp/employees', {
        account, name: `R135${label}员工`, password: 'R135Emp!2345', roleId,
      });
      assert.equal(res.status, 404, `${label}建员工应 404：${JSON.stringify(res.body)}`);
      assert.equal(res.body.code, 'NOT_FOUND', `${label} 错误码`);
      assert.equal(
        await countRows(
          `SELECT count(*) FROM platform_employee WHERE tenant_id=${seed.TENANT_ID} AND account='${account}'`,
        ),
        0,
        `${label}员工不得落库`,
      );
    }
    // 对照：本租户角色正常放行
    const role = await emp(this, 'POST', '/api/omp/roles', {
      name: `R135本租户角色-${RUN}-${seq}`,
      ompPermissions: [],
      wmsPermissions: [],
    });
    mustOk(role, '建本租户角色');
    const okAccount = `r135ok${RUN.toLowerCase()}${seq}`;
    mustOk(await emp(this, 'POST', '/api/omp/employees', {
      account: okAccount, name: 'R135正常员工', password: 'R135Emp!2345',
      roleId: (role.body.data as any).id,
    }), '本租户角色建员工放行');
  } finally {
    await runSql(`DELETE FROM platform_role WHERE id=${crossRoleId} RETURNING id`).catch(
      () => undefined,
    );
  }
});
