import * as http from 'node:http';
import { expect, test, type Page } from '@playwright/test';
import {
  integrationAdminFixture,
  openIntegrationConnectionFixture,
  pushSignedForecastFixture,
  pushSignedOrderFixture,
} from '../lib/api';
import { SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 56 轮 · OMP 对接管理四页签关键路径（D0015，frontend/README
 * §62/§63）。主体 = 具 OMP-11.7 权限员工夹具（qaauto 无此节点，
 * 服务端真校验）。腿一：连接页登记（待审核）→ 审核开通凭证回执
 * 一次呈现（读回 AppKey/Secret 以外部 ERP 角色签名推单）→ 订单池
 * 页放行一单、拒绝一单（原因弹窗）。腿二：REST 预置连接推未知
 * SKU 单（异常落点）+ 正常单无回调端点（等待）→ 接口异常页出清
 * → 连接设置配回调替身（400 死信）→ 回传消息页冲刷/死信重放/
 * 替身恢复后送达。定位一律 data-testid，行以外部单号/来源编码
 * 数据键圈定，动态 testid 后缀解析 id 不假设数值。
 */

const RUN = Date.now().toString(36).toUpperCase();

async function gotoIntegration(page: Page): Promise<void> {
  const admin = await integrationAdminFixture();
  await loginAsEmployee(page, 'omp', admin.account, admin.password);
  await page.goto('/#/tools/push-records');
  await expect(page.getByTestId('omp-integration-tabs')).toBeVisible();
  await expect(page.getByTestId('omp-integration-connection-table')).toBeVisible();
}

async function switchTab(page: Page, label: string): Promise<void> {
  await page
    .getByTestId('omp-integration-tabs')
    .locator('.el-tabs__item', { hasText: label })
    .first()
    .click();
}

test.describe('第 56 轮 · OMP 对接管理四页签', () => {
  test('连接登记开通凭证一次呈现，订单池放行与拒绝', async ({ page }) => {
    await gotoIntegration(page);
    const source = `R56E2E-UI-${RUN}`;

    // 登记连接：客户/仓库范围必选，登记后待审核未签发。
    await page.getByTestId('omp-integration-connection-create').click();
    await expect(page.getByTestId('omp-integration-create-dialog')).toBeVisible();
    await selectOptionByTestId(page, 'omp-integration-create-customer-select', SEED_CUSTOMER_CODE);
    await fillByTestId(page, 'omp-integration-create-source-input', source);
    await selectOptionByTestId(page, 'omp-integration-create-warehouse-select', SEED_WAREHOUSE_CODE);
    await page.keyboard.press('Escape');
    await page.getByTestId('omp-integration-create-confirm').click();
    await expect(page.getByTestId('omp-integration-create-dialog')).toBeHidden();

    const connRow = page
      .getByTestId('omp-integration-connection-table')
      .locator('tr', { hasText: source })
      .first();
    await expect(connRow).toBeVisible();
    await expect(connRow).toContainText('待审核');
    await expect(connRow).toContainText('未签发');

    // 审核开通：凭证回执弹窗明文一次，读回后以 ERP 角色推单。
    await connRow.locator('[data-testid^="omp-integration-connection-approve-"]').click();
    // 审核开通先经 ElMessageBox 确认（命令式弹窗无 testid，按钮文案中文 locale）。
    await page.locator('.el-message-box__btns .el-button--primary').click();
    await expect(page.getByTestId('omp-integration-credential-dialog')).toBeVisible();
    const appKey = (await page.getByTestId('omp-integration-credential-app-key').textContent())?.trim();
    const secret = (await page.getByTestId('omp-integration-credential-secret').textContent())?.trim();
    expect(appKey).toBeTruthy();
    expect(secret).toBeTruthy();
    await page.getByTestId('omp-integration-credential-close').click();
    await expect(page.getByTestId('omp-integration-credential-dialog')).toBeHidden();
    await expect(connRow).toContainText('已开通');
    await expect(connRow).not.toContainText(secret!);

    const orderA = `R56E2E-A-${RUN}`;
    const orderB = `R56E2E-B-${RUN}`;
    const receiptA = await pushSignedOrderFixture(appKey!, secret!, orderA, [
      { externalSku: 'DEV-SKU-001', qty: 1 },
    ]);
    expect(receiptA.status).toBe('PENDING_RELEASE');
    await pushSignedOrderFixture(appKey!, secret!, orderB, [{ externalSku: 'DEV-SKU-001', qty: 1 }]);

    // 订单池：放行甲单、拒绝乙单（原因必填弹窗）。
    await switchTab(page, '订单池');
    await expect(page.getByTestId('omp-integration-pool-table')).toBeVisible();
    await page.getByTestId('omp-integration-pool-refresh').click();
    const rowA = page
      .getByTestId('omp-integration-pool-table')
      .locator('tr', { hasText: orderA })
      .first();
    await expect(rowA).toContainText('待放行');
    await rowA.locator('[data-testid^="omp-integration-pool-release-"]').click();
    await expect(rowA).toContainText('已放行');
    await expect(rowA).toContainText('OBS');

    const rowB = page
      .getByTestId('omp-integration-pool-table')
      .locator('tr', { hasText: orderB })
      .first();
    await expect(rowB).toContainText('待放行');
    await rowB.locator('[data-testid^="omp-integration-pool-reject-"]').click();
    await expect(page.getByTestId('omp-integration-pool-reject-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-integration-pool-reject-reason-input', '页面腿拒绝：地址不完整');
    await page.getByTestId('omp-integration-pool-reject-confirm').click();
    await expect(page.getByTestId('omp-integration-pool-reject-dialog')).toBeHidden();
    await expect(rowB).toContainText('已拒绝');
    await expect(rowB).toContainText('运营拒绝');
  });

  test('接口异常出清与回传死信重放送达', async ({ page }) => {
    // 回调替身：先回 400（不可重试类死信），恢复后回 200。
    let stubStatus = 400;
    const hits: string[] = [];
    const stub = http.createServer((req, res) => {
      let data = '';
      req.on('data', (c) => (data += c));
      req.on('end', () => {
        hits.push(String(req.headers['x-event-type'] ?? ''));
        res.writeHead(stubStatus, { 'Content-Type': 'application/json' });
        res.end('{}');
      });
    });
    // 固定端口与 Cucumber 回调替身同口径（18444）：随机端口被沙箱
    // TCP 策略拦截、后端回调报 Invalid status line（首跑实证）。
    const port = Number(process.env.FLEEX_QA_CALLBACK_STUB_PORT ?? 18444);
    await new Promise<void>((resolve) => stub.listen(port, '127.0.0.1', () => resolve()));
    try {
      const conn = await openIntegrationConnectionFixture();
      const heldOrder = `R56E2E-H-${RUN}`;
      const held = await pushSignedOrderFixture(conn.appKey, conn.secret, heldOrder, [
        {
          externalSku: `R56E2E-NEW-${RUN}`,
          qty: 1,
          declaredName: '页面腿新品',
          declaredLengthCm: 10,
          declaredWidthCm: 10,
          declaredHeightCm: 10,
          declaredWeightKg: 0.5,
        },
      ]);
      expect(held.status).toBe('HELD_SKU_REVIEW');

      await gotoIntegration(page);

      // 接口异常页：SKU 待审核落点出清留痕。
      await switchTab(page, '接口异常');
      await expect(page.getByTestId('omp-integration-exception-table')).toBeVisible();
      await page.getByTestId('omp-integration-exception-refresh').click();
      const excRow = page
        .getByTestId('omp-integration-exception-table')
        .locator('tr', { hasText: 'SKU 待审核' })
        .filter({ hasText: heldOrder })
        .first();
      await expect(excRow).toBeVisible();
      await expect(excRow).toContainText('待处理');
      await excRow.locator('[data-testid^="omp-integration-exception-resolve-"]').click();
      await expect(page.getByTestId('omp-integration-resolve-dialog')).toBeVisible();
      await fillByTestId(page, 'omp-integration-resolve-input', '页面腿出清：新品资料已确认');
      await page.getByTestId('omp-integration-resolve-confirm').click();
      await expect(page.getByTestId('omp-integration-resolve-dialog')).toBeHidden();

      // 连接设置配回调替身 → 回传消息冲刷进死信 → 重放 → 恢复送达。
      await switchTab(page, '连接');
      const connRow = page
        .getByTestId('omp-integration-connection-table')
        .locator('tr', { hasText: conn.sourceSystemCode })
        .first();
      await expect(connRow).toBeVisible();
      await connRow.locator('[data-testid^="omp-integration-connection-settings-"]').click();
      await expect(page.getByTestId('omp-integration-settings-dialog')).toBeVisible();
      await fillByTestId(
        page,
        'omp-integration-settings-callback-input',
        `http://127.0.0.1:${port}/hook`,
      );
      await page.getByTestId('omp-integration-settings-confirm').click();
      await expect(page.getByTestId('omp-integration-settings-dialog')).toBeHidden();

      await switchTab(page, '回传消息');
      await expect(page.getByTestId('omp-integration-message-table')).toBeVisible();
      await page.getByTestId('omp-integration-message-dispatch').click();
      await expect(page.getByTestId('omp-integration-message-dispatch-result')).toContainText(
        '死信',
      );
      const deadRow = page
        .getByTestId('omp-integration-message-table')
        .locator('tr', { hasText: heldOrder })
        .filter({ hasText: '死信' })
        .first();
      await expect(deadRow).toBeVisible();

      stubStatus = 200;
      await deadRow.locator('[data-testid^="omp-integration-message-replay-"]').click();
      await page.getByTestId('omp-integration-message-dispatch').click();
      await expect(page.getByTestId('omp-integration-message-dispatch-result')).toContainText(
        '送达',
      );
      const sentRow = page
        .getByTestId('omp-integration-message-table')
        .locator('tr', { hasText: heldOrder })
        .filter({ hasText: '已送达' })
        .first();
      await expect(sentRow).toBeVisible();
      expect(hits).toContain('ORDER_HELD');
    } finally {
      await new Promise<void>((resolve) => stub.close(() => resolve()));
    }
  });

  test('预报池双筛选、放行回填、运营拒绝与异常双落点（第 60 轮）', async ({ page }) => {
    const conn = await openIntegrationConnectionFixture();
    const inboundNo = `R60E2E-IB-${RUN}`;
    const heldNo = `R60E2E-RT-${RUN}`;
    const inbound = await pushSignedForecastFixture(conn.appKey, conn.secret, 'inbound', inboundNo, [
      { externalSku: 'DEV-SKU-001', qty: 5 },
    ]);
    expect(inbound.status).toBe('PENDING_RELEASE');
    const held = await pushSignedForecastFixture(conn.appKey, conn.secret, 'return', heldNo, [
      {
        externalSku: `R60E2E-NEW-${RUN}`,
        qty: 2,
        declaredName: '页面腿预报新品',
        declaredLengthCm: 10,
        declaredWidthCm: 10,
        declaredHeightCm: 10,
        declaredWeightKg: 0.5,
      },
    ]);
    expect(held.status).toBe('HELD_SKU_REVIEW');

    await gotoIntegration(page);
    await switchTab(page, '预报池');
    await expect(page.getByTestId('omp-integration-forecast-table')).toBeVisible();
    await page.getByTestId('omp-integration-forecast-refresh').click();

    // 双筛选：入库预报 + 待放行只含入库单，退件挂起单被滤除。
    await selectOptionByTestId(page, 'omp-integration-forecast-type-select', '入库预报');
    await selectOptionByTestId(page, 'omp-integration-forecast-status-select', '待放行');
    const inboundRow = page
      .getByTestId('omp-integration-forecast-table')
      .locator('tr', { hasText: inboundNo })
      .first();
    await expect(inboundRow).toBeVisible();
    await expect(inboundRow).toContainText('入库预报');
    await expect(
      page.getByTestId('omp-integration-forecast-table').locator('tr', { hasText: heldNo }),
    ).toHaveCount(0);

    // 详情抽屉类型专属字段 + 放行回填入库单号。
    await inboundRow.locator('[data-testid^="omp-integration-forecast-detail-"]').click();
    await expect(page.getByTestId('omp-integration-forecast-drawer')).toBeVisible();
    await expect(page.getByTestId('omp-integration-forecast-drawer')).toContainText(inboundNo);
    await expect(page.getByTestId('omp-integration-forecast-lines-table')).toContainText(
      'DEV-SKU-001',
    );
    await page.keyboard.press('Escape');
    await expect(page.getByTestId('omp-integration-forecast-drawer')).toBeHidden();
    await inboundRow.locator('[data-testid^="omp-integration-forecast-release-"]').click();
    await expect(inboundRow).toContainText('已放行');
    await expect(inboundRow).toContainText('IB');
    // 已放行终态：拒绝按钮禁用不隐藏、放行入口消失。
    await expect(
      inboundRow.locator('[data-testid^="omp-integration-forecast-reject-"]'),
    ).toBeDisabled();
    await expect(
      inboundRow.locator('[data-testid^="omp-integration-forecast-release-"]'),
    ).toHaveCount(0);

    // 切退件预报 + 挂起待审：运营拒绝原因必填弹窗。
    await selectOptionByTestId(page, 'omp-integration-forecast-type-select', '退件预报');
    await selectOptionByTestId(page, 'omp-integration-forecast-status-select', '挂起待审');
    const heldRow = page
      .getByTestId('omp-integration-forecast-table')
      .locator('tr', { hasText: heldNo })
      .first();
    await expect(heldRow).toBeVisible();
    await expect(heldRow).toContainText('退件预报');
    await heldRow.locator('[data-testid^="omp-integration-forecast-reject-"]').click();
    await expect(page.getByTestId('omp-integration-forecast-reject-dialog')).toBeVisible();
    await fillByTestId(
      page,
      'omp-integration-forecast-reject-reason-input',
      '页面腿拒绝：新品资料不全',
    );
    await page.getByTestId('omp-integration-forecast-reject-confirm').click();
    await expect(page.getByTestId('omp-integration-forecast-reject-dialog')).toBeHidden();

    // 接口异常页：该预报 SKU 待审核异常随拒绝出清、落点呈预报池。
    await switchTab(page, '接口异常');
    await expect(page.getByTestId('omp-integration-exception-table')).toBeVisible();
    await page.getByTestId('omp-integration-exception-refresh').click();
    const excRow = page
      .getByTestId('omp-integration-exception-table')
      .locator('tr', { hasText: 'SKU 待审核' })
      .filter({ hasText: heldNo })
      .first();
    // 出清后默认 OPEN 筛选下该行消失即随单出清；切全部状态核双落点呈现。
    await expect(excRow).toHaveCount(0);
    await selectOptionByTestId(page, 'omp-integration-exception-status-select', '已出清');
    await expect(excRow).toBeVisible();
    await expect(excRow).toContainText('预报池 #');
    await expect(excRow).not.toContainText('订单池 #');
  });
});
