import { expect, test } from '@playwright/test';
import { employeeFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 81 轮 · 清扫腿页面核验（backend §115 / frontend
 * §87/§88）：入库试算面（只算入库操作费、运费 0 明示）、
 * OMP/WMS 首页无权限呈现（403 明示非供数错误）、高危
 * 按钮门扩围（客户删除无功能面节点不呈现）。REST 数据面
 * 归 Cucumber wp10-round81 卷。各例独立登录（同页二次
 * 登录会话残留，拆例隔离）。
 */
test.describe('第 81 轮 · 清扫腿页面', () => {
  test('入库试算面：构成表 + 运费 0 明示 + 总计', async ({ page }) => {
    const admin = await employeeFixture('r81trial', ['OMP-15.1.1']);
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/tools/trial');
    await page.getByTestId('omp-trial-inbound-submit').click();
    const result = page.getByTestId('omp-trial-inbound-result');
    await expect(result).toBeVisible();
    await expect(result).toContainText('只算入库操作费');
    await expect(result).toContainText('入库无尾程物流费');
    await expect(result).toContainText('入库试算总计');
    await expect(page.getByTestId('omp-trial-inbound-table')).toBeVisible();
  });

  test('OMP 首页无权限呈现：403 明示无首页看板权限', async ({ page }) => {
    const noHome = await employeeFixture('r81nohome', ['OMP-11.7']);
    await loginAsEmployee(page, 'omp', noHome.account, noHome.password);
    await page.goto('/#/home');
    const forbidden = page.getByTestId('omp-home-forbidden');
    await expect(forbidden).toBeVisible();
    await expect(forbidden).toContainText('无首页看板权限');
    await expect(page.getByTestId('omp-home-summary-error')).toHaveCount(0);
    await expect(page.getByTestId('omp-home-customer-card')).toContainText('—');
  });

  test('按钮门扩围：客户删除无节点不呈现', async ({ page }) => {
    const noNode = await employeeFixture('r81btn', ['OMP-11.7']);
    await loginAsEmployee(page, 'omp', noNode.account, noNode.password);
    await page.goto('/#/customer/list');
    await expect(
      page.locator('[data-testid^="omp-customer-row-delete-"]'),
    ).toHaveCount(0);
  });

  test('按钮门扩围：客户删除持节点呈现', async ({ page }) => {
    const withNode = await employeeFixture('r81btnfull', ['OMP-1.1']);
    await loginAsEmployee(page, 'omp', withNode.account, withNode.password);
    await page.goto('/#/customer/list');
    await expect(
      page.locator('[data-testid^="omp-customer-row-delete-"]').first(),
    ).toBeVisible();
  });
});
