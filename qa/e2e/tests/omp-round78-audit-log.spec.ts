import { expect, test } from '@playwright/test';
import { integrationAdminFixture } from '../lib/api';
import { BACKEND_BASE, SEED_TENANT_ID } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 78 轮 · OMP 审计日志查询面页面腿（frontend/README §84）：
 * 分类/操作者类型/关键词三筛选同查、分类列中文标签+枚举码、
 * detail 脱敏呈现（批量汇总不记 resolution 自由文本）、重置
 * 恢复。REST 数据面（三类覆盖/存量脱敏/校验/分页）归
 * Cucumber wp10-round78 卷。造景：REST 批量出清触发一条
 * BATCH 汇总审计，断言全走页面。
 */

const RUN = Date.now().toString(36).toUpperCase();

test.describe('第 78 轮 · 审计日志查询面', () => {
  test('分类/操作者类型/关键词筛选：批量汇总分类呈现与重置', async ({ page }) => {
    const admin = await integrationAdminFixture();
    const resolutionMark = `R78E2E-RESOLUTION-${RUN}`;
    const resp = await fetch(
      `${BACKEND_BASE}/api/omp/integration/exceptions/batch-resolve`,
      {
        method: 'POST',
        headers: {
          'X-Tenant-Id': String(SEED_TENANT_ID),
          'Content-Type': 'application/json',
          Authorization: `Bearer ${admin.token}`,
        },
        body: JSON.stringify({ ids: [999900078], resolution: resolutionMark }),
      },
    );
    expect(resp.status, '批量出清造景应成功').toBe(200);

    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/tools/audit-logs');
    const table = page.getByTestId('omp-audit-logs-table');
    await expect(table).toBeVisible();

    // 三筛选：批量操作（BATCH）+ 员工（EMPLOYEE）+ 关键词=操作者账号。
    await page.getByTestId('omp-audit-logs-category-select').click();
    await page
      .locator('.el-select-dropdown__item', { hasText: '批量操作（BATCH）' })
      .first()
      .click();
    await page.getByTestId('omp-audit-logs-actor-type-select').click();
    await page
      .locator('.el-select-dropdown__item', { hasText: '员工（EMPLOYEE）' })
      .first()
      .click();
    await page.getByTestId('omp-audit-logs-keyword-input').fill(admin.account);
    await page.getByTestId('omp-audit-logs-query').click();

    const row = table.locator('tr', { hasText: 'BATCH_EXCEPTION_RESOLVE' }).first();
    await expect(row).toBeVisible({ timeout: 30_000 });
    await expect(row).toContainText('批量操作');
    await expect(row).toContainText('BATCH');
    await expect(row).toContainText(admin.account);
    await expect(row).toContainText('total=1');
    // detail 不记 resolution 自由文本（脱敏/不落原文页面实证）。
    await expect(table).not.toContainText(resolutionMark);
    await expect(page.locator('body')).toContainText('详情中的密码、令牌与密钥已脱敏');

    // 重置：三筛选清空、列表恢复全量口径。
    await page.getByTestId('omp-audit-logs-reset').click();
    await expect(page.getByTestId('omp-audit-logs-keyword-input')).toHaveValue('');
    await expect(table.locator('tbody tr').first()).toBeVisible();
  });
});
