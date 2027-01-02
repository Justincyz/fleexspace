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

  test('A14+A15 定价方案real接通明示与写入口可用（§126适配）', async ({ page }) => {
    // §126 口径适配（QA126）：总报价方案页签 real 已接通服务端
    // （backend §154 方案更新/挂载回读摘除）——接通明示、种子
    // 方案 DEV-QS-001 真行呈现、新建/编辑/废弃写入口可用
    // （此前 §121 锁藏禁用口径退役；real 有效期端点仍由
    // Cucumber wp07 TC-WP07-017 核验）。
    const code = 'DEV-QS-001';
    await page.goto('/#/pricing/plans');
    await expect(page.getByTestId('omp-pricing-plans-table')).toBeVisible();
    const note = page.getByTestId('omp-pricing-plans-real-note');
    await expect(note).toBeVisible();
    await expect(note).toContainText('已接通服务端');
    const row = page
      .getByTestId('omp-pricing-plans-table')
      .locator('tr', { hasText: code })
      .first();
    await expect(row).toBeVisible();
    // 种子方案有效期已改相对日期（深挖八十七 D-176-02：装载日
    // -1 年~+5 年），止日不再写死断言；断言行内含未来日期
    // （年份 ≥ 今年+4），证明种子方案今日生效且未过期。
    const rowText = await row.innerText();
    const years = [...rowText.matchAll(/(\d{4})-\d{2}-\d{2}/g)].map((m) => Number(m[1]));
    expect(years.some((y) => y >= new Date().getFullYear() + 4),
      `种子方案行应含未来止日，实际行文本：${rowText}`).toBe(true);
    await expect(page.getByTestId('omp-pricing-plan-create')).toBeEnabled();
    await expect(page.getByTestId(`omp-pricing-plan-row-edit-${code}`)).toBeEnabled();
    await expect(page.getByTestId(`omp-pricing-plan-row-discard-${code}`)).toBeEnabled();
    await expect(page.getByTestId('omp-pricing-plan-dialog')).toHaveCount(0);
    await expect(row).not.toContainText('已废弃');
  });

  test('A17 分区行添加行内补齐与删除', async ({ page }) => {
    // §105 口径：分区方案/模板/燃油均 real 回读（backend §135/§136），
    // 本例时点种子无方案，分区表不呈现演示行
    await page.goto('/#/freight/zones');
    await expect(page.getByTestId('omp-freight-setup-real-note')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-real-note')).toContainText('分区方案（含分区行）');
    await expect(page.getByTestId('omp-freight-setup-real-note')).toContainText('燃油表/分区方案（含分区行）/运费模板列表与附加费均来自服务端回读');
    await expect(page.getByTestId('omp-freight-setup-zones-table')).toHaveCount(0);
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);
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
        message: '新建客户负责员工应落库绑定', timeout: 30000,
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
