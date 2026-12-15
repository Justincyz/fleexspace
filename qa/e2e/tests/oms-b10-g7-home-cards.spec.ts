import { expect, test, type Page } from '@playwright/test';
import {
  createApprovedSeedInboundForecast,
  createApprovedSeedProductWithoutStock,
  seedBalanceWarningRows,
  seedSelectableProducts,
  omsHomeRange,
  seedStockSummary,
} from '../lib/api';
import {
  expectHomeRangeCard,
  queryHomeRange,
  switchHomeRangeCaliber,
} from '../lib/home-range';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { closeSelectDropdown, openSelectOptions } from '../lib/ui';

/**
 * B10 收尾 · G7 首页统计卡页面腿（QA 第 53 轮，2026-12-13）。
 *
 * TC-WP10-004：OMS 可用 SKU 的定义须在首页口径注中明示为
 * 「在册已审核产品数」。第 58 轮随 WP-10 盘点 #1 落地，real
 * 首页可用 SKU 行由缺席断言转数值断言（与 /report/stock 的
 * approvedProductCount REST 真源逐值一致）；新建已审核无库存
 * 产品后该数 +1、出库选品弹窗仍不列该 SKU，双口径分开钉住。
 *
 * TC-WP10-006：本文件只转化现行首页可达腿——资产/库存/异常三卡
 * 可定位，资产卡逐币种余额、可下单金额与授信和 REST 真源一致。
 * 自定义区间单量/首页费用卡第 59 轮随盘点 #6/#7（D0016）
 * 转化（默认近 7 日/自定义区间/逐币种/口径切换/重置，数值
 * 与 GET /api/oms/home/range REST 真源一致）；人效（#8）按
 * 裁定本期不做，不冒充。
 *
 * TC-WP10-007：OMS 在库总数 = 在库（含锁定）+ 在途，页面三值
 * 与 REST 真源一致且口径注明示与 WMS 不同；另以审核通过的入库
 * 预报制造在途增量，验证在途与 OMS 总数同步增加、在库不变。
 * OMP/WMS 同名不同义两值（有可用库存 SKU 数 / 在库总数不含
 * 在途）真实呈现见 omp/wms-b10-g7-home-cards.spec.ts（第 58 轮）。
 *
 * 缺陷 D-53-01（S2，QA 第 53 轮真浏览器首跑实证）：审核通过的
 * 入库预报 7 件后，/report/stock 的 stockInTransit 仍为 0
 * （Expected: 7 / Received: 0），OMS 总数亦不增。根因线索：
 * OmsScopedStockService 汇总 inventory.qty_in_transit，而生产
 * 代码无该字段写入方；入库单据口径 InboundQueryService
 * .inTransitQty 未被首页汇总消费。增量例按正确行为保留并
 * fixme 隔离，Backend 修复后去 fixme 原断言复跑销项。
 *
 * D-53-01 已销项（QA 第 54 轮，2026-12-13）：在途口径修复
 * 全链合入 main 后，本轮去掉 fixme 以原断言真浏览器复跑
 * 转绿；见第 54 轮报告。
 */

interface HomeStock {
  total: number;
  inWarehouse: number;
  inTransit: number;
}

function parseHomeStock(totalText: string, inTransitText: string): HomeStock {
  const total = totalText.match(/在库总数：(\d+)（OMS 口径 = 在库\s*(\d+) \+ 在途）/);
  const inTransit = inTransitText.match(/在途：(\d+)/);
  if (!total || !inTransit) {
    throw new Error(`首页库存文本未解析：total=${totalText} inTransit=${inTransitText}`);
  }
  return {
    total: Number(total[1]),
    inWarehouse: Number(total[2]),
    inTransit: Number(inTransit[1]),
  };
}

async function readHomeStock(page: Page): Promise<HomeStock> {
  const totalText = (await page.getByTestId('oms-home-stock-total').textContent()) ?? '';
  const inTransitText =
    (await page.getByTestId('oms-home-stock-in-transit').textContent()) ?? '';
  return parseHomeStock(totalText, inTransitText);
}

async function gotoHomeAndDismissWarning(page: Page): Promise<void> {
  await page.goto('/#/home');
  await expect(page.getByTestId('oms-home-stock-card')).toBeVisible();
  const dialog = page.getByTestId('oms-home-balance-warning-dialog');
  if (await dialog.isVisible().catch(() => false)) {
    await page.getByTestId('oms-home-balance-warning-confirm').click();
    await expect(dialog).toBeHidden();
  }
  await expect(page.getByTestId('oms-home-stock-total')).not.toContainText('—');
  await expect(page.getByTestId('oms-home-stock-in-transit')).not.toContainText('—');
  await expect(page.getByTestId('oms-home-stock-available-sku')).not.toContainText('—');
}

function formatMoney4(value: number | string): string {
  return new Intl.NumberFormat('en-US', {
    minimumFractionDigits: 4,
    maximumFractionDigits: 4,
  }).format(Number(value));
}

test.describe('B10 G7 首页卡 · TC-WP10-004/006/007 OMS 页面腿', () => {
  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
  });

  test('TC-WP10-006/007/004 首页三卡、库存公式、资产币种与口径注一致', async ({ page }) => {
    const [stock, balanceRows] = await Promise.all([
      seedStockSummary(),
      seedBalanceWarningRows(),
    ]);
    expect(stock.stockTotalOmsCaliber).toBe(stock.stockInWarehouse + stock.stockInTransit);
    expect(balanceRows.length).toBeGreaterThan(0);

    await gotoHomeAndDismissWarning(page);

    await expect(page.getByTestId('oms-home-asset-card')).toBeVisible();
    await expect(page.getByTestId('oms-home-stock-card')).toBeVisible();
    await expect(page.getByTestId('oms-home-exceptions-card')).toBeVisible();
    await expect(page.getByTestId('oms-home-exceptions-count')).toContainText('待处置异常：');
    await expect(page.getByTestId('oms-home-dashboard-error')).toHaveCount(0);

    const homeStock = await readHomeStock(page);
    expect(homeStock).toEqual({
      total: stock.stockTotalOmsCaliber,
      inWarehouse: stock.stockInWarehouse,
      inTransit: stock.stockInTransit,
    });
    expect(homeStock.total).toBe(homeStock.inWarehouse + homeStock.inTransit);

    const assetCard = page.getByTestId('oms-home-asset-card');
    for (const row of balanceRows) {
      await expect(assetCard).toContainText(
        `可用余额：${formatMoney4(row.balance)} ${row.currency}`,
      );
      await expect(assetCard).toContainText(
        `可下单金额：${formatMoney4(row.orderableAmount)} ${row.currency}`,
      );
      await expect(assetCard).toContainText(`余额 + 授信 ${formatMoney4(row.creditLimit)}`);
      expect(Number(row.orderableAmount)).toBeCloseTo(
        Number(row.balance) + Number(row.creditLimit),
        4,
      );
    }

    const caliberNote = page.getByTestId('oms-home-stock-caliber-note');
    await expect(caliberNote).toBeVisible();
    await expect(caliberNote).toContainText('OMS 在库总数含在途');
    await expect(caliberNote).toContainText('与 WMS 在库口径不同');
    await expect(caliberNote).toContainText('可用 SKU 按在册已审核产品数');
    // 第 58 轮（盘点 #1）：real 可用 SKU 行呈现服务端已审核
    // 在册数，与 REST 真源逐值一致（原缺席断言退役）。
    const availableSku = page.getByTestId('oms-home-stock-available-sku');
    await expect(availableSku).toBeVisible();
    await expect(availableSku).toContainText(
      `可用 SKU：${stock.approvedProductCount}（在册已审核产品数，含系统自动生成产品）`,
    );

    // 第 59 轮（盘点 #6/#7）：区间单量/费用卡默认近 7 日。
    const rangeDefault = await omsHomeRange();
    expect(rangeDefault.scope).toBe('CUSTOMER');
    expect(rangeDefault.feeCaliber).toBe('INCURRED');
    await expectHomeRangeCard(page, 'oms', rangeDefault);

    const shift = (iso: string, days: number) => {
      const d = new Date(`${iso}T12:00:00Z`);
      d.setUTCDate(d.getUTCDate() + days);
      return d.toISOString().slice(0, 10);
    };
    const pastFrom = shift(rangeDefault.to, -10);
    const pastTo = shift(rangeDefault.to, -8);
    await queryHomeRange(page, 'oms', pastFrom, pastTo);
    await expectHomeRangeCard(page, 'oms', await omsHomeRange({ from: pastFrom, to: pastTo }));

    await switchHomeRangeCaliber(page, 'oms', '已结算（已出账）');
    await expectHomeRangeCard(
      page,
      'oms',
      await omsHomeRange({ from: pastFrom, to: pastTo, feeCaliber: 'SETTLED' }),
    );
    await page.getByTestId('oms-home-range-reset').click();
    await expectHomeRangeCard(page, 'oms', await omsHomeRange());
  });

  // D-53-01 销项（第 54 轮）：断言按规格 §6.1/§9.2 正确行为
  // 原样保留，去 fixme 真浏览器复跑。
  test('TC-WP10-007 审核通过入库预报后首页在途与 OMS 总数同步增加', async ({ page }) => {
    const forecastQty = 7;
    const before = await seedStockSummary();

    await gotoHomeAndDismissWarning(page);
    expect(await readHomeStock(page)).toEqual({
      total: before.stockTotalOmsCaliber,
      inWarehouse: before.stockInWarehouse,
      inTransit: before.stockInTransit,
    });

    await createApprovedSeedInboundForecast(forecastQty);
    const after = await seedStockSummary();
    expect(after.stockInWarehouse).toBe(before.stockInWarehouse);
    expect(after.stockInTransit).toBe(before.stockInTransit + forecastQty);
    expect(after.stockTotalOmsCaliber).toBe(before.stockTotalOmsCaliber + forecastQty);

    // 已在首页时同 hash goto 不重挂载、不重新供数（第 54 轮
    // 首跑实证：REST 在途已 7、页面仍旧值 0）；按 G5 先例
    // reload 后再断言，断言值不变、等供数回读完成。
    await page.reload();
    await gotoHomeAndDismissWarning(page);
    await expect
      .poll(() => readHomeStock(page))
      .toEqual({
        total: after.stockTotalOmsCaliber,
        inWarehouse: after.stockInWarehouse,
        inTransit: after.stockInTransit,
      });
    const homeStock = await readHomeStock(page);
    expect(homeStock.total).toBe(homeStock.inWarehouse + homeStock.inTransit);
  });

  test('TC-WP10-004 出库选品只列正品可用库存 SKU', async ({ page }) => {
    const before = await seedStockSummary();
    const noStock = await createApprovedSeedProductWithoutStock();
    const after = await seedStockSummary();
    // 双口径：已审核无库存产品计入 OMS 首页可用 SKU（主数据
    // 口径 +1），但不进入出库选品（可用库存口径）。
    expect(after.approvedProductCount).toBe(before.approvedProductCount + 1);
    const selectable = await seedSelectableProducts();

    expect(selectable.length).toBeGreaterThan(0);
    expect(selectable.every((row) => row.availableQty > 0)).toBe(true);
    expect(selectable.map((row) => row.sku)).not.toContain('DEV-SKU-DEFECT');
    expect(selectable.map((row) => row.sku)).not.toContain(noStock.sku);

    await page.goto('/#/service/outbound');
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    await page.getByTestId('oms-outbound-create').click();
    await expect(page.getByTestId('oms-outbound-dialog')).toBeVisible();

    const options = await openSelectOptions(page, 'oms-outbound-line-product-select-0');
    await expect(options).toHaveCount(selectable.length);
    const optionTexts = (await options.allTextContents()).map((text) => text.trim());
    const pageRows = optionTexts.map((text) => {
      const match = text.match(/^(.+)（可用 (\d+)）$/);
      if (!match) throw new Error(`出库选品选项未解析：${text}`);
      return { sku: match[1], availableQty: Number(match[2]) };
    });
    const bySku = (rows: { sku: string; availableQty: number }[]) =>
      [...rows].sort((a, b) => a.sku.localeCompare(b.sku));
    expect(bySku(pageRows)).toEqual(
      bySku(selectable.map(({ sku, availableQty }) => ({ sku, availableQty }))),
    );
    expect(pageRows.map((row) => row.sku)).not.toContain('DEV-SKU-DEFECT');
    expect(pageRows.map((row) => row.sku)).not.toContain(noStock.sku);

    await closeSelectDropdown(page);

    await gotoHomeAndDismissWarning(page);
    await expect(page.getByTestId('oms-home-stock-available-sku')).toContainText(
      `可用 SKU：${after.approvedProductCount}（在册已审核产品数，含系统自动生成产品）`,
    );
  });
});
