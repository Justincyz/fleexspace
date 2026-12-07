import { test, expect } from '@playwright/test';

/** 健康检查：第 18 轮联合实跑场景 1（dev 服务存活口径）。 */
test.describe('健康检查', () => {
  test('GET /actuator/health → 200 且 status=UP', async ({ request }) => {
    const resp = await request.get('/actuator/health');
    expect(resp.status()).toBe(200);
    const body = await resp.json();
    expect(body.status).toBe('UP');
  });
});
