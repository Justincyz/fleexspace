import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐（Justin 2026-12-29：前端完整自动化模拟用户点击）：
 * OMS 产品管理与箱型管理此前零 E2E 覆盖——本卷全程真实点击：
 * 登录 → 导航 → 新增弹窗填写提交 → 列表回显 → 关键词筛选 →
 * 编辑弹窗改名保存 → 刷新保持；箱型新增 → 编辑 → 删除确认。
 */

test.describe('E2E覆盖 · OMS 产品与箱型真实点击流', () => {
  test('产品新增/筛选/编辑全点击流', async ({ page }) => {
    const sku = `E2E-SKU-${Date.now().toString().slice(-8)}`;
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/products');
    await expect(page.getByTestId('oms-products-table')).toBeVisible();
    await page.getByTestId('oms-products-create').click();
    await expect(page.getByTestId('oms-products-dialog')).toBeVisible();
    await fillByTestId(page, 'oms-products-sku-input', sku);
    await fillByTestId(page, 'oms-products-name-input', 'E2E覆盖产品');
    await fillByTestId(page, 'oms-products-length-input', '10');
    await fillByTestId(page, 'oms-products-width-input', '10');
    await fillByTestId(page, 'oms-products-height-input', '10');
    await fillByTestId(page, 'oms-products-weight-input', '1');
    await fillByTestId(page, 'oms-products-declared-price-input', '9.9');
    await page.getByTestId('oms-products-dialog-confirm').click();
    await expect(page.getByTestId('oms-products-table')).toContainText(sku);
    // 关键词筛选：填 SKU 只剩本行，清掉恢复
    await fillByTestId(page, 'oms-products-keyword-input', sku);
    await expect(page.getByTestId(`oms-products-row-edit-${sku}`)).toBeVisible();
    await fillByTestId(page, 'oms-products-keyword-input', 'NO-SUCH-SKU-XYZ');
    await expect(page.getByTestId(`oms-products-row-edit-${sku}`)).toHaveCount(0);
    await fillByTestId(page, 'oms-products-keyword-input', sku);
    // 编辑改名保存，刷新保持
    await page.getByTestId(`oms-products-row-edit-${sku}`).click();
    await expect(page.getByTestId('oms-products-dialog')).toBeVisible();
    await fillByTestId(page, 'oms-products-name-input', 'E2E覆盖产品改名');
    await page.getByTestId('oms-products-dialog-confirm').click();
    await expect(page.getByTestId('oms-products-table')).toContainText('E2E覆盖产品改名');
    await page.reload();
    await fillByTestId(page, 'oms-products-keyword-input', sku);
    await expect(page.getByTestId('oms-products-table')).toContainText('E2E覆盖产品改名');
    await expect(page.getByTestId('oms-products-load-error')).toHaveCount(0);
  });

  test('箱型新增/编辑/删除全点击流', async ({ page }) => {
    const barcode = `E2E-BOX-${Date.now().toString().slice(-8)}`;
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/products/box-types');
    await expect(page.getByTestId('oms-box-types-table')).toBeVisible();
    await page.getByTestId('oms-box-types-create').click();
    await expect(page.getByTestId('oms-box-types-dialog')).toBeVisible();
    await fillByTestId(page, 'oms-box-types-barcode-input', barcode);
    await fillByTestId(page, 'oms-box-types-name-input', 'E2E箱型');
    await fillByTestId(page, 'oms-box-types-length-input', '30');
    await fillByTestId(page, 'oms-box-types-width-input', '20');
    await fillByTestId(page, 'oms-box-types-height-input', '10');
    await fillByTestId(page, 'oms-box-types-weight-input', '0.5');
    await page.getByTestId('oms-box-types-dialog-confirm').click();
    await expect(page.getByTestId('oms-box-types-table')).toContainText(barcode);
    await page.getByTestId(`oms-box-types-row-edit-${barcode}`).click();
    await fillByTestId(page, 'oms-box-types-name-input', 'E2E箱型改名');
    await page.getByTestId('oms-box-types-dialog-confirm').click();
    await expect(page.getByTestId('oms-box-types-table')).toContainText('E2E箱型改名');
    await page.getByTestId(`oms-box-types-row-delete-${barcode}`).click();
    // 删除二次确认弹窗（Element Plus confirmBox）
    await page.locator('.el-message-box:visible .el-button--primary').click();
    await expect(page.getByTestId('oms-box-types-table')).not.toContainText(barcode);
    await expect(page.getByTestId('oms-box-types-load-error')).toHaveCount(0);
  });
});
