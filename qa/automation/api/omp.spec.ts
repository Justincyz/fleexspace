import { test, expect, type APIRequestContext } from '@playwright/test';
import { loadSeedEnv } from '../lib/seed-env';
import { employeeToken, bearerHeaders } from '../lib/auth';

/**
 * OMP 客户与预警：第 18 轮联合实跑场景（契约 OMP v1.0.5）。
 * 客户列表/详情、服务端分页（page/size/total 口径、无参全量兼容）、
 * 预警列表（种子装载即落 1 条 BALANCE 未处理预警）+ handle 回显。
 * 鉴权：员工令牌（安全轮口径，lib/auth.ts 登录拿令牌），不再自报租户头。
 */
const seed = loadSeedEnv();
let headers: Record<string, string>;

test.beforeAll(async () => {
  headers = bearerHeaders(await employeeToken());
});

async function getJson(request: APIRequestContext, path: string) {
  const resp = await request.get(path, { headers });
  expect(resp.status(), `GET ${path}`).toBe(200);
  return resp.json();
}

test.describe('OMP 客户', () => {
  test('列表含演示客户且详情 code 一致', async ({ request }) => {
    const list = await getJson(request, '/api/omp/customers');
    const hit = (list.data as any[]).find((c) => c.id === seed.CUSTOMER_ID);
    expect(hit, '列表应含种子客户').toBeTruthy();
    expect(hit.code).toBe(seed.CUSTOMER_CODE);

    const detail = await getJson(request, `/api/omp/customers/${seed.CUSTOMER_ID}`);
    expect(detail.data.code).toBe(seed.CUSTOMER_CODE);
  });

  test('服务端分页：size=1 两页不重样且 total 与全量同口径', async ({ request }) => {
    const full = await getJson(request, '/api/omp/customers');
    const total = (full.data as any[]).length;
    expect(total).toBeGreaterThanOrEqual(2); // 种子含主客户 + 客户二

    const p0 = await getJson(request, '/api/omp/customers?page=0&size=1');
    expect(p0.data.total).toBe(total);
    expect(p0.data.page).toBe(0);
    expect(p0.data.size).toBe(1);
    expect(p0.data.items).toHaveLength(1);

    const p1 = await getJson(request, '/api/omp/customers?page=1&size=1');
    expect(p1.data.items).toHaveLength(1);
    expect(p1.data.items[0].id).not.toBe(p0.data.items[0].id);
  });

  test('分页参数非法 → 400 VALIDATION_FAILED 且文案明示（不静默钳制）', async ({ request }) => {
    const resp = await request.get('/api/omp/customers?page=0&size=0', { headers });
    expect(resp.status()).toBe(400);
    const body = await resp.json();
    expect(body.code).toBe('VALIDATION_FAILED');
    expect(body.message).toBeTruthy();
  });
});

test.describe('OMP 预警', () => {
  test('种子客户有未处理 BALANCE 预警，handle 后 handled=true 且未处理列表不再含它', async ({ request }) => {
    const list = await getJson(
      request,
      `/api/omp/warnings?customerId=${seed.CUSTOMER_ID}&handled=false`,
    );
    expect((list.data as any[]).length).toBeGreaterThanOrEqual(1);
    const warning = (list.data as any[]).find((w) => w.warningType === 'BALANCE');
    expect(warning, '应有 BALANCE 预警（预警余额 200 > 可下单 150）').toBeTruthy();

    const handled = await request.post(`/api/omp/warnings/${warning.id}/handle`, { headers });
    expect(handled.status()).toBe(200);
    const handledBody = await handled.json();
    expect(handledBody.data.handled).toBe(true);

    const after = await getJson(
      request,
      `/api/omp/warnings?customerId=${seed.CUSTOMER_ID}&handled=false`,
    );
    expect((after.data as any[]).some((w) => w.id === warning.id)).toBe(false);
  });
});
