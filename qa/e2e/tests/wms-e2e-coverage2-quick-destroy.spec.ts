import { expect, test } from '@playwright/test';
import { createSeedOutboundDraft, submitSeedOutboundOrder } from '../lib/api';
import { EMPLOYEE, SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId, selectFirstOptionByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐第二轮（WMS）：快捷出库此前仅冒烟、销毁仅冒烟、转运三页
 * 与个人中心零覆盖。造景经 REST 提交种子出库单（只造状态），操作全走
 * 页面点击：快捷页未勾选拦截提示 → 行快捷确认框取消（不真出库）；
 * 销毁申请填写二次确认提交 → 待审批回显 → 页面驳回出清；
 * 转运收货/拣货/出库三页导航 + 状态筛选；个人中心账号回显。
 */

test.describe('E2E覆盖二 · WMS 快捷/销毁/转运/个人中心真实点击流', () => {
  test('快捷出库未勾选拦截与行确认框取消', async ({ page }) => {
    test.setTimeout(120_000);
    const draft = await createSeedOutboundDraft();
    await submitSeedOutboundOrder(draft.id);
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/outbound/quick');
    const table = page.getByTestId('wms-quick-outbound-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText(SEED_CUSTOMER_CODE);
    await expect(page.getByTestId('wms-quick-outbound-error')).toHaveCount(0);
    // 未勾选点批量 → 明示请先勾选，不静默
    await page.getByTestId('wms-quick-outbound-batch-submit').click();
    await expect(page.locator('.el-message--error:visible').first()).toContainText('请先勾选订单');
    // 行快捷出库 → 确认框呈现 → 取消，订单仍在候选表
    await table.locator('[data-testid^="wms-quick-outbound-row-submit-"]').first().click();
    await expect(page.getByTestId('wms-quick-outbound-run-dialog')).toBeVisible();
    await page.getByTestId('wms-quick-outbound-run-dialog-cancel').click();
    await expect(page.getByTestId('wms-quick-outbound-run-dialog')).toBeHidden();
    await expect(table).toContainText(SEED_CUSTOMER_CODE);
  });

  test('销毁申请提交待审批后页面驳回', async ({ page }) => {
    test.setTimeout(120_000);
    const reason = `E2E2销毁核验${Date.now().toString().slice(-8)}`;
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/internal/destroy');
    const table = page.getByTestId('wms-destroy-table');
    await expect(table).toBeVisible();
    // 未二次确认提交 → 拦截提示（destroySubmitGate）
    await fillByTestId(page, 'wms-destroy-sku-input', 'DEV-SKU-DEFECT');
    await fillByTestId(page, 'wms-destroy-reason-input', reason);
    await page.getByTestId('wms-destroy-submit').click();
    await expect(page.locator('.el-message--error:visible').first()).toBeVisible();
    await expect(table).not.toContainText(reason);
    // 选次品区落点 + 二次确认勾选后提交
    await selectOptionByTestId(
      page,
      'wms-destroy-location-select',
      `${SEED_WAREHOUSE_CODE}-KW02`,
    );
    await page.getByTestId('wms-destroy-confirm-checkbox').click();
    await page.getByTestId('wms-destroy-submit').click();
    await expect(table).toContainText(reason);
    await expect(table).toContainText('待审批');
    // 页面驳回该行（按原因定位行内驳回按钮）→ 已驳回留痕
    const row = table.locator('.el-table__row').filter({ hasText: reason }).first();
    await row.locator('[data-testid^="wms-destroy-row-reject-"]').click();
    await expect(row).toContainText('已驳回');
    await expect(page.getByTestId('wms-destroy-error')).toHaveCount(0);
  });

  test('转运三页导航状态筛选与个人中心', async ({ page }) => {
    test.setTimeout(120_000);
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    for (const tab of ['receiving', 'picking', 'outbound']) {
      await page.goto(`/#/transshipment/${tab}`);
      await expect(page.getByTestId('wms-transshipment-table')).toBeVisible();
      await expect(page.getByTestId('wms-transshipment-error')).toHaveCount(0);
    }
    // 状态筛选点选首个状态选项后表仍呈现无错误
    await selectFirstOptionByTestId(page, 'wms-transshipment-status-filter');
    await expect(page.getByTestId('wms-transshipment-table')).toBeVisible();
    await expect(page.getByTestId('wms-transshipment-error')).toHaveCount(0);
    await page.goto('/#/profile');
    const card = page.getByTestId('wms-profile-card');
    await expect(card).toBeVisible();
    await expect(card).toContainText(EMPLOYEE.account);
  });
});
