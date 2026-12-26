import { expect, test, type Page } from '@playwright/test';
import { BACKEND_BASE, EMPLOYEE, SEED_TENANT_ID, SEED_WAREHOUSE_CODE } from '../lib/env';
import { employeeToken } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 102 轮 · 深挖十一轮黑盒（frontend/README §102）：
 * OMP 仓库库区/库位写面真浏览器腿——新建库区/库位落表、重码拦截弹窗保留、
 * 行删除确认后消失；系统虚拟库位删除按钮禁用 + REST 直删回
 * 400 SYSTEM_OBJECT_PROTECTED（绕过 UI 亦拦截，TC-WP02-009）。
 * 另探针：删「下有库位」的库区应被拦截（UI 确认文案「库区下库位须先清空」），
 * 不得孤儿化库位（异常必有落点）。
 */

async function empFetch(
  method: string,
  path: string,
  body?: unknown,
): Promise<{ status: number; body: { code: string; message?: string; data: any } }> {
  const token = await employeeToken();
  const resp = await fetch(`${BACKEND_BASE}${path}`, {
    method,
    headers: {
      'X-Tenant-Id': String(SEED_TENANT_ID),
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { status: resp.status, body: await resp.json().catch(() => ({ code: '', data: null })) };
}

async function gotoLocationsTab(page: Page): Promise<void> {
  await page.goto('/#/warehouse/list');
  // 同 hash 二次 goto 不重置页签（刷新回读腿已在库区/库位页签），只等页签容器
  await expect(page.getByTestId('omp-warehouse-tabs')).toBeVisible();
  await page.locator('.el-tabs__item', { hasText: '库区/库位' }).click();
  await expect(page.getByTestId('omp-warehouse-zones-table')).toBeVisible();
  // 选中种子仓（默认回落首仓不假设顺序，显式选 DEVWH01）
  await page.getByTestId('omp-warehouse-location-warehouse-select').click();
  await page
    .locator('.el-select-dropdown__item:visible', { hasText: `（${SEED_WAREHOUSE_CODE}）` })
    .first()
    .click();
  await expect(
    page.getByTestId(`omp-warehouse-zone-row-delete-${SEED_WAREHOUSE_CODE}-ZP`),
  ).toBeVisible();
}

test.describe('第 102 轮 · 深挖十一轮 OMP 库区/库位写面', () => {
  test('新建库区/库位落表、重码拦截、行删除消失、系统虚拟库位不可删', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await gotoLocationsTab(page);
    await expect(page.getByTestId('omp-warehouse-error')).toHaveCount(0);

    // 系统对象拦截（页面面）：种子 Virtual_Location 删除/启停禁用且明示标记
    const sysDelete = page.getByTestId('omp-warehouse-location-row-delete-Virtual_Location');
    await expect(sysDelete).toBeVisible();
    await expect(sysDelete).toBeDisabled();
    await expect(
      page.getByTestId('omp-warehouse-location-row-enabled-Virtual_Location'),
    ).toHaveClass(/is-disabled/);
    await expect(page.getByTestId('omp-warehouse-locations-table')).toContainText('系统虚拟库位');

    // 系统对象拦截（REST 面）：绕过 UI 直删回 400 SYSTEM_OBJECT_PROTECTED，对象仍在
    const warehouses = await empFetch('GET', '/api/omp/warehouses');
    const seedWh = (warehouses.body.data as any[]).find((w) => w.code === SEED_WAREHOUSE_CODE);
    expect(seedWh, '种子仓应在仓库列表').toBeTruthy();
    const zones = await empFetch('GET', `/api/omp/warehouses/${seedWh.id}/zones`);
    let virtualLoc: any;
    for (const z of zones.body.data as any[]) {
      const locs = await empFetch('GET', `/api/omp/zones/${z.id}/locations`);
      virtualLoc ??= (locs.body.data as any[]).find((l) => l.code === 'Virtual_Location');
    }
    expect(virtualLoc?.systemVirtual, '种子虚拟库位应带 systemVirtual 标记').toBe(true);
    const delSys = await empFetch('DELETE', `/api/omp/locations/${virtualLoc.id}`);
    expect(delSys.status, JSON.stringify(delSys.body)).toBe(400);
    expect(delSys.body.code).toBe('SYSTEM_OBJECT_PROTECTED');

    // 新建库区落表
    const zoneCode = `R102Z${Date.now().toString(36).toUpperCase()}`;
    await page.getByTestId('omp-warehouse-zone-create').click();
    await expect(page.getByTestId('omp-warehouse-zone-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-zone-code-input').fill(zoneCode);
    await page.getByTestId('omp-warehouse-zone-dialog-confirm').click();
    await expect(page.getByTestId('omp-warehouse-zone-dialog')).toBeHidden();
    await expect(page.getByTestId(`omp-warehouse-zone-row-delete-${zoneCode}`)).toBeVisible();
    await expect(page.getByTestId('omp-warehouse-zones-table')).toContainText(zoneCode);

    // 重码拦截：同仓同编码再建，错误明示且弹窗保留
    await page.getByTestId('omp-warehouse-zone-create').click();
    await expect(page.getByTestId('omp-warehouse-zone-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-zone-code-input').fill(zoneCode);
    await page.getByTestId('omp-warehouse-zone-dialog-confirm').click();
    await expect(page.locator('.el-message--error')).toContainText('已存在');
    await expect(page.getByTestId('omp-warehouse-zone-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-zone-dialog-cancel').click();
    // §118 P1 脏守卫：已填编码取消弹关闭确认，确认后关闭。
    await expect(page.getByTestId('omp-warehouse-zone-dirty-close-dialog')).toBeVisible();
    await page
      .getByTestId('omp-warehouse-zone-dirty-close-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(page.getByTestId('omp-warehouse-zone-dialog')).toBeHidden();

    // 新建库位落表（所属新库区）
    const locCode = `R102L${Date.now().toString(36).toUpperCase()}`;
    await page.getByTestId('omp-warehouse-location-create').click();
    await expect(page.getByTestId('omp-warehouse-location-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-location-zone-select').click();
    await page
      .locator('.el-select-dropdown__item:visible', { hasText: zoneCode })
      .first()
      .click();
    await page.getByTestId('omp-warehouse-location-code-input').fill(locCode);
    await page.getByTestId('omp-warehouse-location-dialog-confirm').click();
    await expect(page.getByTestId('omp-warehouse-location-dialog')).toBeHidden();
    await expect(page.getByTestId(`omp-warehouse-location-row-delete-${locCode}`)).toBeVisible();
    await expect(page.getByTestId('omp-warehouse-locations-table')).toContainText(locCode);

    // 行删除库位：确认框确认后消失
    await page.getByTestId(`omp-warehouse-location-row-delete-${locCode}`).click();
    await expect(page.getByTestId('omp-warehouse-location-delete-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-location-delete-dialog-confirm').click();
    await expect(page.getByTestId(`omp-warehouse-location-row-delete-${locCode}`)).toHaveCount(0);

    // 行删除库区（已清空）：确认后消失；刷新回读仍不在（真落服务端）
    await page.getByTestId(`omp-warehouse-zone-row-delete-${zoneCode}`).click();
    await expect(page.getByTestId('omp-warehouse-zone-delete-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-zone-delete-dialog-confirm').click();
    await expect(page.getByTestId(`omp-warehouse-zone-row-delete-${zoneCode}`)).toHaveCount(0);
    await gotoLocationsTab(page);
    await expect(page.getByTestId(`omp-warehouse-zone-row-delete-${zoneCode}`)).toHaveCount(0);
    await expect(page.getByTestId('omp-warehouse-location-row-delete-Virtual_Location')).toBeVisible();
  });

  // D-102-01（第 102 轮实锤隔离）：DELETE /api/omp/zones/{id} 对下有库位的
  // 库区回 HTTP 200 直接删除，库位孤儿化（md_location 无 FK、UI 按区回读
  // 不再呈现），与 UI 确认文案「库区下库位须先清空」口径相悖。
  // Backend 修复（删库区前校验下有库位拦截）后第 103 轮去 fixme 原断言复跑。
  test('删下有库位的库区应被拦截，不得孤儿化库位（D-102-01）', async () => {
    const warehouses = await empFetch('GET', '/api/omp/warehouses');
    const seedWh = (warehouses.body.data as any[]).find((w) => w.code === SEED_WAREHOUSE_CODE);
    const zoneCode = `R102PZ${Date.now().toString(36).toUpperCase()}`;
    const zone = await empFetch('POST', `/api/omp/warehouses/${seedWh.id}/zones`, {
      code: zoneCode,
      type: 'POSITIVE',
    });
    expect(zone.status, JSON.stringify(zone.body)).toBe(200);
    const loc = await empFetch('POST', `/api/omp/zones/${zone.body.data.id}/locations`, {
      code: `R102PL${Date.now().toString(36).toUpperCase()}`,
      systemVirtual: false,
    });
    expect(loc.status, JSON.stringify(loc.body)).toBe(200);
    try {
      const del = await empFetch('DELETE', `/api/omp/zones/${zone.body.data.id}`);
      expect(
        del.status,
        `下有库位的库区删除应被拦截（UI 口径「库区下库位须先清空」），实际 HTTP ${del.status} ${JSON.stringify(del.body)}`,
      ).toBeGreaterThanOrEqual(400);
      expect(del.status).toBeLessThan(500);
      // 库区与库位均仍在
      const zonesAfter = await empFetch('GET', `/api/omp/warehouses/${seedWh.id}/zones`);
      expect((zonesAfter.body.data as any[]).some((z) => z.id === zone.body.data.id)).toBe(true);
    } finally {
      // 收尾清理（顺序：先位后区；区若已被删则删位即可）
      await empFetch('DELETE', `/api/omp/locations/${loc.body.data.id}`);
      await empFetch('DELETE', `/api/omp/zones/${zone.body.data.id}`);
    }
  });
});
