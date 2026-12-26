import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { createFreightGaps2Fixture } from '../lib/api';

/**
 * 第 106 轮 · 剩余契约面页面腿（backend §136 / frontend §105）：
 * OMP 运费设置模板段表/燃油费率段 real 回读呈现（分区/段序与
 * 费率段期间序），附加费编辑按 id 回读后改携带最低计费重
 * 原地保存，刷新后同行同值保持、无错误区。
 */

test.describe('第 106 轮 · 剩余契约面 OMP 段表燃油段与附加费编辑', () => {
  test('模板段表燃油段回读呈现与附加费编辑保存保持', async ({ page }) => {
    const fixture = await createFreightGaps2Fixture();
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);

    // 燃油规则：费率段回读呈现且按起始日升序（夹具乱序追加）
    await page.goto('/#/freight/fuel');
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-real-note')).toContainText(
      '燃油表/分区方案（含分区行）/运费模板列表与附加费均来自服务端回读',
    );
    const fuelRow = page
      .getByTestId('omp-freight-setup-fuel-table')
      .locator('tr', { hasText: fixture.fuelName });
    await expect(fuelRow).toBeVisible();
    const fuelText = (await fuelRow.innerText()).replace(/\s+/g, ' ');
    expect(fuelText).toContain('2026-01-01 ~ 2026-01-31：29.25%');
    expect(fuelText).toContain('2026-02-01 ~ 2026-02-28：31.5%');
    expect(fuelText.indexOf('2026-01-01')).toBeLessThan(fuelText.indexOf('2026-02-01'));
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    // 物流费模板：段表回读呈现，分区升序、组内段末重量升序
    await page.getByRole('tab', { name: '物流费模板' }).click();
    await expect(page.getByTestId('omp-freight-setup-template-select')).toBeVisible();
    await page.getByTestId('omp-freight-setup-template-select').click();
    await page
      .locator('.el-select-dropdown__item:visible', { hasText: fixture.templateName })
      .click();
    const templateTable = page.getByTestId('omp-freight-setup-template-table');
    await expect(templateTable).toBeVisible();
    const bandRows = templateTable.locator('tbody tr');
    await expect(bandRows).toHaveCount(4);
    const bandTexts = (await bandRows.allInnerTexts()).map((t) => t.replace(/\s+/g, ' ').trim());
    expect(bandTexts[0]).toContain('Z2');
    expect(bandTexts[0]).toContain('1 kg');
    expect(bandTexts[0]).toContain('5.2500');
    expect(bandTexts[1]).toContain('Z2');
    expect(bandTexts[1]).toContain('2 kg');
    expect(bandTexts[1]).toContain('7.2500');
    expect(bandTexts[2]).toContain('Z3');
    expect(bandTexts[2]).toContain('1 kg');
    expect(bandTexts[2]).toContain('6.5000');
    expect(bandTexts[3]).toContain('Z3');
    expect(bandTexts[3]).toContain('2 kg');
    expect(bandTexts[3]).toContain('8.5000');
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    // 附加费规则：选夹具物流费 → 编辑携带最低计费重 10 → 40 保存
    const selectFreightAndFindRow = async () => {
      await page.getByTestId('omp-freight-setup-freight-select').click();
      await page
        .locator('.el-select-dropdown__item:visible', { hasText: fixture.freightName })
        .click();
      const row = page
        .getByTestId('omp-freight-setup-surcharges-table')
        .locator('tr', { hasText: fixture.surchargeName });
      await expect(row).toHaveCount(1);
      await expect(row).toBeVisible();
      return row;
    };

    await page.getByRole('tab', { name: '附加费规则' }).click();
    await expect(page.getByTestId('omp-freight-setup-freight-select')).toBeVisible();
    const surchargeRow = await selectFreightAndFindRow();
    await expect(surchargeRow).toContainText('10');
    await page.getByTestId(`omp-freight-setup-surcharge-row-edit-${fixture.surchargeId}`).click();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeVisible();
    const minWeightInput = page
      .getByTestId('omp-freight-setup-surcharge-min-weight-input')
      .locator('input');
    await expect(minWeightInput).toHaveValue('10');
    await minWeightInput.fill('40');
    await page.getByTestId('omp-freight-setup-surcharge-dialog-confirm').click();
    await expect(page.locator('.el-message', { hasText: '附加费已保存' })).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeHidden();
    await expect(surchargeRow).toContainText('40');
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    // 刷新后重选同一物流费：同 id 行仍恰一条且新值保持（原地更新落服务端）
    await page.reload();
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await page.getByRole('tab', { name: '附加费规则' }).click();
    await expect(page.getByTestId('omp-freight-setup-freight-select')).toBeVisible();
    const rowAfter = await selectFreightAndFindRow();
    await expect(rowAfter).toContainText('40');
    await expect(
      page.getByTestId(`omp-freight-setup-surcharge-row-edit-${fixture.surchargeId}`),
    ).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);
  });
});
