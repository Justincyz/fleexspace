import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { createFreightSetupFixture } from '../lib/api';

/**
 * 第 105 轮 · 契约缺口三面页面腿（backend §135 / frontend §104）：
 * OMP 角色管理选中回读权限集+保存全量替换（新建唯一角色→点选
 * 回读→保存成功无错误）；运费设置燃油/分区/模板三页签列表
 * real 回读呈现（real-note 明示三列表来自服务端、无错误区）。
 */

test.describe('第 105 轮 · 契约缺口 OMP 角色改权与运费三列表', () => {
  test('角色回读保存与运费三页签列表 real 呈现', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);

    // 角色管理：新建唯一角色 → 点选回读权限集 → 保存成功
    await page.goto('/#/accounts/roles');
    await expect(page.getByTestId('omp-roles-table')).toBeVisible();
    await expect(page.getByTestId('omp-roles-real-note')).toContainText('保存全量替换权限集');
    const roleName = `R105角色${Date.now().toString(36)}`;
    await page.getByTestId('omp-roles-create-name').fill(roleName);
    await page.getByTestId('omp-roles-create').click();
    const row = page.getByTestId('omp-roles-table').locator('tr', { hasText: roleName });
    await expect(row).toBeVisible();
    await row.click();
    await expect(page.getByTestId('omp-roles-omp-tree')).toBeVisible();
    await expect(page.getByTestId('omp-roles-wms-tree')).toBeVisible();
    await expect(page.getByTestId('omp-roles-error')).toHaveCount(0);
    await page.getByTestId('omp-roles-save').click();
    await expect(page.locator('.el-message', { hasText: '权限已保存' })).toBeVisible();
    await expect(page.getByTestId('omp-roles-error')).toHaveCount(0);

    // 刷新后点选同一角色：回读计数呈现（OMP n · WMS n），无错误
    await page.reload();
    await expect(page.getByTestId('omp-roles-table')).toBeVisible();
    const rowAfter = page.getByTestId('omp-roles-table').locator('tr', { hasText: roleName });
    await expect(rowAfter).toBeVisible();
    await rowAfter.click();
    await expect(rowAfter).toContainText(/OMP \d+ · WMS \d+/);
    await expect(page.getByTestId('omp-roles-error')).toHaveCount(0);

    // 运费设置三页签：燃油表/分区方案/运费模板列表 real 回读
    // （夹具先建唯一三件，列表呈现以其名称为锚）
    const fixture = await createFreightSetupFixture();
    await page.goto('/#/freight/fuel');
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-real-note')).toContainText(
      '燃油表/分区方案（含分区行）/运费模板列表',
    );
    await expect(page.getByTestId('omp-freight-setup-fuel-table')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-fuel-table')).toContainText(fixture.fuelName);
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    await page.getByRole('tab', { name: '分区规则' }).click();
    await expect(page.getByTestId('omp-freight-setup-zone-scheme-select')).toBeVisible();
    await page.getByTestId('omp-freight-setup-zone-scheme-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: fixture.schemeName }).click();
    await expect(page.getByTestId('omp-freight-setup-zones-table')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-zone-row-zone-0')).toHaveValue('Z2');
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    await page.getByRole('tab', { name: '物流费模板' }).click();
    await expect(page.getByTestId('omp-freight-setup-template-select')).toBeVisible();
    await page.getByTestId('omp-freight-setup-template-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: fixture.templateName }).click();
    await expect(page.getByTestId('omp-freight-setup-template-table')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);
  });
});
