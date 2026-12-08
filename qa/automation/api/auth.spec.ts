import { test, expect } from '@playwright/test';
import { loadSeedEnv } from '../lib/seed-env';
import {
  loginOms,
  loginEmployee,
  employeeToken,
  omsToken,
  logout,
  bearerHeaders,
} from '../lib/auth';

/**
 * 令牌鉴权严格模式复验（安全轮，2026-12-07）：本文件全部断言以
 * legacy-header-mode=false 的严格模式为前提（run-all.sh 全量模式默认
 * 严格模式起后端并有 401 探针把关；在 legacy 开态下第 1、2 例会红，
 * 属预期——它们就是严格口径的守卫）。
 *
 * 覆盖后端安全轮定案口径（backend/README §21.1/§21.4）：
 * 无令牌/伪造令牌 401 SESSION_INVALID、登出即失效、令牌与端不匹配 403、
 * 员工令牌跨 OMP/WMS 通用。OMS account 与令牌不一致 403 在
 * oms-submit-gate.spec.ts 覆盖，本文件不重复。
 */
const seed = loadSeedEnv();

test.describe('严格模式 · 无令牌与伪造令牌', () => {
  test('仅带 X-Tenant-Id 头（骨架期口径）→ 401 SESSION_INVALID', async ({ request }) => {
    const resp = await request.get('/api/omp/customers', {
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID) },
    });
    expect(resp.status()).toBe(401);
    const body = await resp.json();
    expect(body.code).toBe('SESSION_INVALID');
  });

  test('无任何身份头 → 401 SESSION_INVALID', async ({ request }) => {
    const resp = await request.get('/api/wms/inbound-orders?warehouseId=' + seed.WAREHOUSE_ID);
    expect(resp.status()).toBe(401);
    const body = await resp.json();
    expect(body.code).toBe('SESSION_INVALID');
  });

  test('伪造令牌 → 401 SESSION_INVALID', async ({ request }) => {
    const resp = await request.get('/api/omp/customers', {
      headers: { Authorization: 'Bearer qa-forged-token-not-issued' },
    });
    expect(resp.status()).toBe(401);
    const body = await resp.json();
    expect(body.code).toBe('SESSION_INVALID');
  });
});

test.describe('严格模式 · 令牌生命周期与端匹配', () => {
  test('登出后旧令牌立即失效：登出前 200、登出后 401', async ({ request }) => {
    // 独立新签令牌（不走缓存），避免影响其他用例的缓存令牌
    const { token } = await loginOms(seed.OMS_ACCOUNT);
    const headers = bearerHeaders(token);

    const before = await request.get(`/api/oms/outbound-orders?account=${seed.OMS_ACCOUNT}`, {
      headers,
    });
    expect(before.status()).toBe(200);

    expect(await logout('oms', token)).toBe(200);

    const after = await request.get(`/api/oms/outbound-orders?account=${seed.OMS_ACCOUNT}`, {
      headers,
    });
    expect(after.status()).toBe(401);
    expect((await after.json()).code).toBe('SESSION_INVALID');
  });

  test('OMS 令牌打 OMP 业务端点 → 403 FORBIDDEN（令牌与端不匹配）', async ({ request }) => {
    const token = await omsToken(seed.OMS_ACCOUNT);
    const resp = await request.get('/api/omp/customers', { headers: bearerHeaders(token) });
    expect(resp.status()).toBe(403);
    expect((await resp.json()).code).toBe('FORBIDDEN');
  });

  test('员工令牌跨 OMP/WMS 通用，且 WMS 登录端点可签发', async ({ request }) => {
    const ompIssued = await employeeToken();
    const headers = bearerHeaders(ompIssued);

    const omp = await request.get('/api/omp/customers', { headers });
    expect(omp.status(), 'OMP 签发的员工令牌应可打 OMP 业务端点').toBe(200);

    const wms = await request.get(
      `/api/wms/inbound-orders?warehouseId=${seed.WAREHOUSE_ID}`,
      { headers },
    );
    expect(wms.status(), '同一员工令牌应可打 WMS 业务端点（两端通用）').toBe(200);

    const { token: wmsIssued } = await loginEmployee('wms');
    const back = await request.get('/api/omp/customers', {
      headers: bearerHeaders(wmsIssued),
    });
    expect(back.status(), 'WMS 签发的员工令牌应可打 OMP 业务端点').toBe(200);
  });
});
