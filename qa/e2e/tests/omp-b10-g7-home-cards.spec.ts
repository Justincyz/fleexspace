import { expect, test, type Locator } from '@playwright/test';
import { ompHomeSummary } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * B10 收尾 · G7 首页统计卡页面腿（QA 第 53 轮，2026-12-13；
 * 第 58 轮随 WP-10 盘点 #2/#3/#4 扩真实数据断言）。
 *
 * TC-WP10-004/006/007 的 OMP 腿：四张统计卡（客户拆分/仓库
 * 层级启用拆分/待审核产品/员工启用）数值与 GET /api/omp/home/
 * summary REST 真源逐值一致；统计范围标注全租户（scope=
 * ALL_TENANT）；库存两值卡呈现服务端下发口径名（有可用库存的
 * SKU 数（全租户）/ 在库总数（不含在途，全租户））与数值，
 * 与 OMS 同名不同义分开命名。自定义区间单量、费用卡及人效/
 * 出库效率口径面（盘点 C 类 #6–#8）现行首页未呈现，登记未转，
 * 不以现有卡冒充。
 */

async function expectCardValue(card: Locator, label: string, value: number): Promise<void> {
  await expect
    .poll(async () => ((await card.textContent()) ?? '').replace(/\s+/g, ' ').trim())
    .toMatch(new RegExp(`${label.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\s*${value}(?!\\d)`));
}

test.describe('B10 G7 首页卡 · TC-WP10-004/006/007 OMP 范围腿', () => {
  test('TC-WP10-004/006/007 OMP 全租户标注、四卡真实数与两值口径名一致', async ({ page }) => {
    const summary = await ompHomeSummary();
    expect(summary.scope).toBe('ALL_TENANT');
    expect(summary.customerTotal).toBe(
      summary.customerActive + summary.customerPending + summary.customerDisabled,
    );

    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');

    await expect(page.getByTestId('omp-home-summary-error')).toHaveCount(0);
    await expect(page.getByTestId('omp-home-scope-note')).toContainText(
      '统计范围：全租户（OMP 无仓库切换壳，仓库为筛选维度）',
    );

    const customer = page.getByTestId('omp-home-customer-card');
    const warehouse = page.getByTestId('omp-home-warehouse-card');
    const pendingReview = page.getByTestId('omp-home-pending-review-card');
    const employee = page.getByTestId('omp-home-employee-card');

    await expect(customer).toBeVisible();
    await expect(customer).toContainText('客户总数');
    await expectCardValue(customer, '客户总数', summary.customerTotal);
    await expect(customer).toContainText(`可用 ${summary.customerActive}`);
    await expect(customer).toContainText(`待激活 ${summary.customerPending}`);
    await expect(customer).toContainText(`停用 ${summary.customerDisabled}`);

    await expect(warehouse).toBeVisible();
    await expect(warehouse).toContainText('仓库 / 库区 / 库位');
    await expectCardValue(warehouse, '仓库 / 库区 / 库位', summary.warehouseTotal);
    await expect(warehouse).toContainText(`启用仓库 ${summary.warehouseEnabled}`);
    await expect(warehouse).toContainText(
      `库区 ${summary.zoneTotal}（启用 ${summary.zoneEnabled}）`,
    );
    await expect(warehouse).toContainText(
      `库位 ${summary.locationTotal}（启用 ${summary.locationEnabled}）`,
    );

    await expect(pendingReview).toBeVisible();
    await expect(pendingReview).toContainText('待审核产品');
    await expectCardValue(pendingReview, '待审核产品', summary.pendingReviewProductCount);
    await expect(pendingReview).toContainText('免审客户产品直接生效，不入此数');

    await expect(employee).toBeVisible();
    await expect(employee).toContainText('员工账号');
    await expectCardValue(employee, '员工账号', summary.employeeTotal);
    await expect(employee).toContainText(`启用 ${summary.employeeEnabled}`);
    await expect(employee).toContainText('OMP/WMS 共用账号体系');

    const availableSku = page.getByTestId('omp-home-available-sku-card');
    await expect(availableSku).toBeVisible();
    await expect(availableSku).toContainText(summary.availableSkuCaliber);
    await expectCardValue(availableSku, summary.availableSkuCaliber, summary.availableSkuCount);
    await expect(availableSku).toContainText(
      '与 OMS「可用 SKU = 已审核在册产品数」同名不同义',
    );

    const stockTotal = page.getByTestId('omp-home-stock-total-card');
    await expect(stockTotal).toBeVisible();
    await expect(stockTotal).toContainText(summary.stockInWarehouseCaliber);
    await expectCardValue(stockTotal, summary.stockInWarehouseCaliber, summary.stockInWarehouseTotal);
    await expect(stockTotal).toContainText('可用 + 锁定（含次品）；与 OMS 含在途口径不同');
  });
});
