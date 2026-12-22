import { expect, test, type Page } from '@playwright/test';
import {
  BACKEND_BASE,
  OMS_CUSTOMER,
  SEED_CUSTOMER_ID,
  SEED_TENANT_ID,
  SEED_WAREHOUSE_ID,
} from '../lib/env';
import { employeeToken } from '../lib/api';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 102 轮 · 深挖十一轮黑盒（frontend/README §102）：
 * OMS 认领页 real 腿——此前纯 mock（real 呈现演示认领单、认领假成功），
 * 现 WMS 建认领单后 OMS 页面回读真单、页面认领落服务端、刷新状态保持；
 * 店铺 UI 建店真浏览器腿——QA97 登记「来源/代码填值被重置」现象复核：
 * 弹窗填值保留、确认建店落表、刷新仍在。
 */

async function dismissOmsPopups(page: Page): Promise<void> {
  const popup = page.getByTestId('oms-announcement-popup');
  try {
    await popup.waitFor({ state: 'visible', timeout: 5000 });
    const close = page.getByTestId('oms-announcement-popup-close');
    if (await close.isVisible().catch(() => false)) await close.click();
    await expect(popup).toBeHidden();
  } catch {
    // 无公告弹窗直行
  }
  const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
  try {
    await warnConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await warnConfirm.click();
    await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
  } catch {
    // 无预警弹窗直行
  }
  await expect(page.locator('.el-overlay:visible')).toHaveCount(0);
}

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

test.describe('第 102 轮 · 深挖十一轮 OMS 认领 real / 店铺建店', () => {
  test('OMS 认领页 real 回读真单、页面认领落服务端、刷新保持', async ({ page }) => {
    // WMS 造景：无预报包裹建认领单（归种子客户）
    const trackingNo = `R102-CLAIM-${Date.now().toString(36).toUpperCase()}`;
    const created = await empFetch('POST', '/api/wms/claims', {
      warehouseId: SEED_WAREHOUSE_ID,
      trackingNo,
      customerId: SEED_CUSTOMER_ID,
    });
    expect(created.status, JSON.stringify(created.body)).toBe(200);
    const claim = created.body.data;
    expect(claim.docNo, '认领单应有单号').toBeTruthy();
    expect(claim.status).toBe('PENDING_CLAIM');

    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);
    await page.goto('/#/service/claims');
    await expect(page.getByTestId('oms-claims-table')).toBeVisible();
    await expect(page.getByTestId('oms-claims-error')).toHaveCount(0);
    await expect(page.getByTestId('oms-claims-forbidden')).toHaveCount(0);
    // 真单回读：跟踪号与单号同行呈现、待认领
    const row = page.locator('.el-table__row', { hasText: trackingNo });
    await expect(row).toBeVisible();
    await expect(row).toContainText(claim.docNo);
    await expect(row).toContainText('待认领');

    // 页面认领落服务端
    await page.getByTestId(`oms-claims-row-claim-${claim.docNo}`).click();
    await expect(page.locator('.el-message--success')).toContainText('认领成功');
    await expect(row).toContainText('已认领');
    await expect(page.getByTestId(`oms-claims-row-claim-${claim.docNo}`)).toHaveCount(0);

    // REST 回读状态已推进（非前端假成功）
    const after = await empFetch('GET', `/api/wms/claims/${claim.id}`);
    expect(after.status, JSON.stringify(after.body)).toBe(200);
    expect(after.body.data.status).toBe('CLAIMED');

    // 刷新页面状态保持
    await page.reload();
    await expect(page.getByTestId('oms-claims-table')).toBeVisible();
    const rowAfter = page.locator('.el-table__row', { hasText: trackingNo });
    await expect(rowAfter).toBeVisible();
    await expect(rowAfter).toContainText('已认领');
  });

  test('店铺 UI 建店：填值保留、确认落表、刷新仍在（QA97 重置现象复核）', async ({ page }) => {
    // 运营先建来源平台（建店前置，OMP 来源维护面同口径）
    const sourceCode = `R102SRC${Date.now().toString(36).toUpperCase()}`;
    const src = await empFetch('POST', '/api/omp/source-platforms', {
      code: sourceCode,
      name: `R102来源-${sourceCode}`,
      sourceType: 'PLATFORM',
      authorizable: true,
    });
    expect(src.status, JSON.stringify(src.body)).toBe(200);

    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);
    await page.goto('/#/platform/stores');
    await expect(page.getByTestId('oms-stores-table')).toBeVisible();
    await expect(page.getByTestId('oms-stores-load-error')).toHaveCount(0);

    const shopCode = `r102shop${Date.now().toString(36)}`;
    const shopName = `R102店铺-${shopCode}`;
    await page.getByTestId('oms-stores-create').click();
    await expect(page.getByTestId('oms-stores-create-dialog')).toBeVisible();
    await page.getByTestId('oms-stores-source-input').fill(sourceCode);
    await page.getByTestId('oms-stores-shop-code-input').fill(shopCode);
    await page.getByTestId('oms-stores-name-input').fill(shopName);
    await page.getByTestId('oms-stores-site-input').fill('US');
    // QA97 现象复核：逐项填完后来源/代码/名称值仍逐字保留，未被重置
    await expect(page.getByTestId('oms-stores-source-input')).toHaveValue(sourceCode);
    await expect(page.getByTestId('oms-stores-shop-code-input')).toHaveValue(shopCode);
    await expect(page.getByTestId('oms-stores-name-input')).toHaveValue(shopName);
    await expect(page.getByTestId('oms-stores-site-input')).toHaveValue('US');

    await page.getByTestId('oms-stores-create-dialog-confirm').click();
    await expect(page.getByTestId('oms-stores-create-dialog')).toBeHidden();
    await expect(page.getByTestId(`oms-stores-row-edit-${shopCode}`)).toBeVisible();
    await expect(page.getByTestId('oms-stores-table')).toContainText(shopName);
    await expect(page.getByTestId('oms-stores-table')).toContainText(sourceCode);

    // 刷新回读仍在（真落服务端，非本地假成功）
    await page.reload();
    await expect(page.getByTestId('oms-stores-table')).toBeVisible();
    await expect(page.getByTestId(`oms-stores-row-edit-${shopCode}`)).toBeVisible();
    await expect(page.getByTestId('oms-stores-table')).toContainText(shopName);
  });
});
