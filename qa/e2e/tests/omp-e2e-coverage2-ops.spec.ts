import { expect, test } from '@playwright/test';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐第二轮（OMP）：预警消息队列/预警消息、运维处置、来源平台、
 * 库存/库龄分析、个人中心此前零 E2E 覆盖。全部真实后端栈页面点击：
 * 页签/筛选/查询/重置、运维触发按钮、来源平台新建落表、分析筛选查询。
 * 登记：运维仓租结算会生成费用单，本卷只断言日期面呈现不触发；
 * 预警处理动作不在本卷改种子预警状态（避免影响 OMS 弹窗腿）。
 */

test.describe('E2E覆盖二 · OMP 预警/运维/来源/分析/个人中心真实点击流', () => {
  test('预警队列页签筛选查询重置 + 预警消息筛选', async ({ page }) => {
    test.setTimeout(120_000);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/system/warning-messages');
    const table = page.getByTestId('omp-warning-queue-table');
    await expect(table).toBeVisible();
    await expect(page.getByTestId('omp-warning-queue-error')).toHaveCount(0);
    // 页签：全部 → 已处理 → 待处理
    await page.locator('#tab-ALL').click();
    await expect(table).toBeVisible();
    await page.locator('#tab-HANDLED').click();
    await expect(table).toBeVisible();
    await page.locator('#tab-PENDING').click();
    await expect(table).toBeVisible();
    // 单据号筛选不存在单号 → 空表；重置恢复
    await fillByTestId(page, 'omp-warning-queue-docno-input', 'NO-SUCH-DOC-E2E2');
    await page.getByTestId('omp-warning-queue-query').click();
    await expect(table).toContainText('暂无符合条件的数据');
    await page.getByTestId('omp-warning-queue-reset').click();
    await expect(table).toBeVisible();
    // 客户筛选点选种子客户后查询无错误
    await selectOptionByTestId(page, 'omp-warning-queue-customer-select', SEED_CUSTOMER_CODE);
    await page.getByTestId('omp-warning-queue-query').click();
    await expect(page.getByTestId('omp-warning-queue-error')).toHaveCount(0);
    // 经页内入口进预警消息（事件只读面）
    await page.getByTestId('omp-warning-queue-events-link').click();
    await expect(page).toHaveURL(/#\/system\/alert-messages/);
    const msgTable = page.getByTestId('omp-warnings-table');
    await expect(msgTable).toBeVisible();
    await expect(page.getByTestId('omp-warnings-error')).toHaveCount(0);
    // 种子余额预警回显：类型筛余额预警 + 未处理后应用
    await selectOptionByTestId(page, 'omp-warnings-type-select', '余额预警');
    await selectOptionByTestId(page, 'omp-warnings-handled-select', '未处理');
    await page.getByTestId('omp-warnings-filter-apply').click();
    await expect(msgTable).toContainText(SEED_CUSTOMER_CODE);
  });

  test('运维处置触发认领到期/授信到期 + 取消台账刷新', async ({ page }) => {
    test.setTimeout(120_000);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/ops');
    await expect(page.getByTestId('omp-ops-cancel-table')).toBeVisible();
    await expect(page.getByTestId('omp-ops-cancel-total')).toBeVisible();
    await page.getByTestId('omp-ops-cancel-refresh').click();
    await expect(page.getByTestId('omp-ops-cancel-table')).toBeVisible();
    await expect(page.getByTestId('omp-ops-cancel-error')).toHaveCount(0);
    // 认领到期触发（无到期单亦回结果明示）
    await page.getByTestId('omp-ops-claim-expiry-run').click();
    await expect(page.getByTestId('omp-ops-claim-expiry-result')).toBeVisible();
    await expect(page.getByTestId('omp-ops-claim-expiry-error')).toHaveCount(0);
    // 授信到期触发
    await page.getByTestId('omp-ops-credit-expiry-run').click();
    await expect(page.getByTestId('omp-ops-credit-expiry-result')).toBeVisible();
    await expect(page.getByTestId('omp-ops-credit-expiry-error')).toHaveCount(0);
    // 仓租结算面呈现（不触发，避免生成费用单污染计费腿）
    await expect(page.getByTestId('omp-ops-rent-date-picker')).toBeVisible();
    await expect(page.getByTestId('omp-ops-rent-run')).toBeVisible();
  });

  test('来源平台新建落表与类型筛选', async ({ page }) => {
    test.setTimeout(120_000);
    const code = `E2E2SRC${Date.now().toString().slice(-8)}`;
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/source-platforms');
    const table = page.getByTestId('omp-source-platforms-table');
    await expect(table).toBeVisible();
    await expect(page.getByTestId('omp-source-platforms-load-error')).toHaveCount(0);
    await page.getByTestId('omp-source-platforms-create').click();
    await expect(page.getByTestId('omp-source-platforms-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-source-platforms-code-input', code);
    await fillByTestId(page, 'omp-source-platforms-name-input', `E2E2来源${code}`);
    await selectOptionByTestId(page, 'omp-source-platforms-form-type-select', 'ERP');
    await page.getByTestId('omp-source-platforms-dialog-confirm').click();
    await expect(table).toContainText(code);
    // 类型筛选 ERP 仍回显；平台不回显
    await selectOptionByTestId(page, 'omp-source-platforms-type-select', 'ERP');
    await expect(table).toContainText(code);
    await selectOptionByTestId(page, 'omp-source-platforms-type-select', '平台');
    await expect(table).not.toContainText(code);
    await page.reload();
    await expect(table).toContainText(code);
  });

  test('库存分析与库龄分析筛选查询重置', async ({ page }) => {
    test.setTimeout(120_000);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/statistics/inventory');
    const invTable = page.getByTestId('omp-statistics-inventory-table');
    await expect(invTable).toBeVisible();
    await expect(page.getByTestId('omp-statistics-inventory-error')).toHaveCount(0);
    await expect(invTable).toContainText('DEV-SKU-001');
    await selectOptionByTestId(page, 'omp-statistics-inventory-filter-customer', SEED_CUSTOMER_CODE);
    await page.getByTestId('omp-statistics-inventory-query').click();
    await expect(invTable).toContainText('DEV-SKU-001');
    await page.getByTestId('omp-statistics-inventory-reset').click();
    await expect(invTable).toBeVisible();
    await expect(page.getByTestId('omp-statistics-inventory-error')).toHaveCount(0);

    await page.goto('/#/statistics/aging');
    const ageTable = page.getByTestId('omp-statistics-aging-table');
    await expect(ageTable).toBeVisible();
    await expect(page.getByTestId('omp-statistics-aging-error')).toHaveCount(0);
    await expect(ageTable).toContainText('DEV-SKU-001');
    await selectOptionByTestId(page, 'omp-statistics-aging-filter-customer', SEED_CUSTOMER_CODE);
    await page.getByTestId('omp-statistics-aging-query').click();
    await expect(ageTable).toContainText('DEV-SKU-001');
    await page.getByTestId('omp-statistics-aging-reset').click();
    await expect(ageTable).toBeVisible();
    await expect(page.getByTestId('omp-statistics-aging-error')).toHaveCount(0);
  });

  test('个人中心回显登录账号', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/profile');
    const card = page.getByTestId('omp-profile-card');
    await expect(card).toBeVisible();
    await expect(card).toContainText(EMPLOYEE.account);
    await page.reload();
    await expect(card).toContainText(EMPLOYEE.account);
  });
});
