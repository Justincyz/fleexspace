import { expect, test } from '@playwright/test';
import {
  createBoxStockFixture,
  createRoleFixture,
  employeeRoleIdByAccount,
  responsibleAccountByCustomerName,
} from '../lib/api';
import { EMPLOYEE, OMS_CUSTOMER, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 62 轮 · OMP 页面腿（盘点 A14/A15/A17/A19/A20，
 * frontend/README §70/§71）：确认框 testid 定位、方案缩短
 * 有效期确认（TC-WP07-017）、分区行增删、箱/退货库存页、
 * 新建客户选负责员工与新建员工选角色。数据经 REST 夹具
 * 预置（lib/api 第 62 轮组），断言走页面 + REST 真源对照；
 * 定位一律 data-testid（确认框不再走 .el-message-box+文案）。
 */
test.describe('第 62 轮 · OMP A14/A15/A17/A19/A20 页面腿', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('A14+A15 确认框 testid 定位与缩短有效期取消不保存确认落库', async ({ page }) => {
    // 方案页签为 mock 方案面（MOCK_PRICING_PLANS，frontend §70
    // 组件单测同底本）；real 方案有效期端点由 Cucumber wp07 卷
    // TC-WP07-017 核验，本例只验页面确认流与 testid 定位。
    const code = 'QS26112100';
    await page.goto('/#/pricing/plans');
    await expect(page.getByTestId('omp-pricing-plans-table')).toBeVisible();
    const row = page
      .getByTestId('omp-pricing-plans-table')
      .locator('tr', { hasText: code })
      .first();
    await expect(row).toBeVisible();
    await expect(row).toContainText('2026-12-31');

    // A14：废弃确认框本体与取消按钮按 testid 定位，取消后方案不变。
    await page.getByTestId(`omp-pricing-plan-row-discard-${code}`).click();
    await expect(page.getByTestId('omp-pricing-discard-plan-dialog')).toBeVisible();
    await expect(page.getByTestId('omp-pricing-discard-plan-dialog-confirm')).toBeVisible();
    await page.getByTestId('omp-pricing-discard-plan-dialog-cancel').click();
    await expect(page.getByTestId('omp-pricing-discard-plan-dialog')).toBeHidden();
    await expect(row).not.toContainText('已废弃');

    // A15：缩短止日保存先弹确认；取消停留编辑弹窗且列表止日不变。
    await page.getByTestId(`omp-pricing-plan-row-edit-${code}`).click();
    await expect(page.getByTestId('omp-pricing-plan-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-pricing-plan-valid-to-picker', '2026-12-01');
    await page.keyboard.press('Enter');
    await page.getByTestId('omp-pricing-plan-dialog-confirm').click();
    const box = page.getByTestId('omp-pricing-shorten-validity-dialog');
    await expect(box).toBeVisible();
    await expect(box).toContainText('未计费业务费用将按最新内容计费');
    await page.getByTestId('omp-pricing-shorten-validity-dialog-cancel').click();
    await expect(box).toBeHidden();
    await expect(page.getByTestId('omp-pricing-plan-dialog')).toBeVisible();
    await expect(row).toContainText('2026-12-31');

    // 再次保存并确认：止日落库（页面态）、列表回显新止日。
    await page.getByTestId('omp-pricing-plan-dialog-confirm').click();
    await expect(page.getByTestId('omp-pricing-shorten-validity-dialog')).toBeVisible();
    await page.getByTestId('omp-pricing-shorten-validity-dialog-confirm').click();
    await expect(row).toContainText('2026-12-01');
  });

  test('A17 分区行添加行内补齐与删除', async ({ page }) => {
    await page.goto('/#/freight/zones');
    await expect(page.getByTestId('omp-freight-setup-zones-table')).toBeVisible();
    const zoneInputs = page.locator('[data-testid^="omp-freight-setup-zone-row-zone-"]');
    const before = await zoneInputs.count();
    expect(before).toBeGreaterThan(0);

    await page.getByTestId('omp-freight-setup-zone-row-add').click();
    await expect(zoneInputs).toHaveCount(before + 1);
    const idx = before;
    await fillByTestId(page, `omp-freight-setup-zone-row-zone-${idx}`, 'Z9');
    await fillByTestId(page, `omp-freight-setup-zone-row-country-${idx}`, 'US');
    await fillByTestId(page, `omp-freight-setup-zone-row-from-${idx}`, '10000');
    await fillByTestId(page, `omp-freight-setup-zone-row-to-${idx}`, '19999');
    await expect(page.getByTestId(`omp-freight-setup-zone-row-zone-${idx}`)).toHaveValue('Z9');

    await page.getByTestId(`omp-freight-setup-zone-row-delete-${idx}`).click();
    await expect(zoneInputs).toHaveCount(before);
  });

  test('A19 箱库存与退货库存页查询呈现', async ({ page }) => {
    const box = await createBoxStockFixture();

    await page.goto('/#/inventory/boxes');
    await expect(page.getByTestId('omp-inventory-boxes-table')).toBeVisible();
    await selectOptionByTestId(page, 'omp-inventory-boxes-customer-select', SEED_CUSTOMER_CODE);
    await selectOptionByTestId(page, 'omp-inventory-boxes-product-select', 'DEV-SKU-001');
    await page.getByTestId('omp-inventory-boxes-query').click();
    const boxRow = page
      .getByTestId('omp-inventory-boxes-table')
      .locator('tr', { hasText: box.boxBarcode })
      .first();
    await expect(boxRow).toBeVisible();
    await expect(boxRow).toContainText(String(box.qtyPerBox));

    await page.goto('/#/inventory/returns');
    await expect(page.getByTestId('omp-inventory-returns-table')).toBeVisible();
    await selectOptionByTestId(page, 'omp-inventory-returns-customer-select', SEED_CUSTOMER_CODE);
    await selectOptionByTestId(page, 'omp-inventory-returns-product-select', 'DEV-SKU-DEFECT');
    await page.getByTestId('omp-inventory-returns-query').click();
    const returnRow = page
      .getByTestId('omp-inventory-returns-table')
      .locator('tr', { hasText: 'DEV-SKU-DEFECT' })
      .first();
    await expect(returnRow).toBeVisible();
  });

  test('A20 新建客户选负责员工与新建员工选角色', async ({ page }) => {
    const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`;
    const customerName = `R62客户-${suffix}`;
    const adminAccount = `r62c${suffix}`.slice(0, 32);

    await page.goto('/#/customer/list');
    await expect(page.getByTestId('omp-customer-table')).toBeVisible();
    await page.getByTestId('omp-customer-create').click();
    await expect(page.getByTestId('omp-customer-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-customer-name-input', customerName);
    await fillByTestId(page, 'omp-customer-admin-account-input', adminAccount);
    await fillByTestId(page, 'omp-customer-admin-password-input', OMS_CUSTOMER.password);
    await selectOptionByTestId(page, 'omp-customer-responsible-select', EMPLOYEE.account);
    await page.getByTestId('omp-customer-dialog-confirm').click();
    await expect(page.getByTestId('omp-customer-dialog')).toBeHidden();
    await expect
      .poll(async () => responsibleAccountByCustomerName(customerName), {
        message: '新建客户负责员工应落库绑定',
      })
      .toBe(EMPLOYEE.account);

    const role = await createRoleFixture();
    const empAccount = `r62e${suffix}`.slice(0, 32);
    await page.goto('/#/accounts/employees');
    await expect(page.getByTestId('omp-employees-real-table')).toBeVisible();
    await page.getByTestId('omp-employees-real-create').click();
    await expect(page.getByTestId('omp-employees-real-create-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-employees-real-create-account-input', empAccount);
    await fillByTestId(page, 'omp-employees-real-create-name-input', `R62员工-${suffix}`);
    await fillByTestId(page, 'omp-employees-real-create-password-input', EMPLOYEE.password);
    await selectOptionByTestId(page, 'omp-employees-real-create-role-select', role.name);
    await page.getByTestId('omp-employees-real-create-dialog-confirm').click();
    await expect(page.getByTestId('omp-employees-real-create-dialog')).toBeHidden();
    await expect
      .poll(async () => employeeRoleIdByAccount(empAccount), {
        message: '新建员工角色应落库',
      })
      .toBe(role.id);
  });
});
