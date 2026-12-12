import { expect, test, type Page } from '@playwright/test';
import { createOmsSubAccountFixture, type SubAccountFixture } from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * B10 第一批 · G1 OMS 账号/下单守卫（2026-12-12 转化）。
 *
 * TC-WP01-006 UI 三腿（用例库原文：无下单权限角色三路均被拒——
 * 菜单无子项、直链 404/403、首页卡片击弹「无权限！」；
 * 不得出现能进入下单表单的路径）。服务端守卫腿已由 Cucumber
 * wp01 卷转化（403 原文钉死），本文件补页面三腿：
 * ① 菜单腿：无 OMS-2.3 授权子账号的装配菜单无一件代发出库子项
 *    （以已授权的库存子项在册为正对照，证明菜单已装配而非未加载）；
 * ② 直链腿：直达 /service/outbound 不得出现新建出库单入口/下单表单；
 * ③ 首页卡片腿：复刻首页无出库卡片入口（与领星击弹形态不同，
 *    以「无能进入下单表单的路径」为判据，登记口径差异）。
 * 正对照：有 OMS-2.3 + OMS-2.3.1 授权子账号菜单子项在册、
 * 直链可达新建入口——证明守卫按授权区分而非全员隐藏。
 * 夹具：角色/子账号经 OMS 账号管理 REST 预置（lib/api.ts），
 * 设备信任行夹具例外同 automation 先例；断言全走页面 testid。
 * 子账号管理面（G1 第二部分）：管理员账号管理页真实数据回显。
 */

const OUTBOUND_MENU_ITEM = 'oms-shell-menu-item-oms.warehouse-service.outbound';
const INBOUND_MENU_ITEM = 'oms-shell-menu-item-oms.warehouse-service.inbound';
const STOCK_MENU_ITEM = 'oms-shell-menu-item-oms.inventory.products';

/**
 * 首页余额预警弹窗处置（第 51 轮）：D-50-01 修复后种子客户预警
 * 余额（200）高于可下单金额（150），登录落首页即弹模态预警
 * （TC-WP07-023 定案呈现），会拦截菜单点击。本文件断言对象是
 * 菜单装配，先确认弹窗再操作菜单；弹窗本身的触发/恢复断言在
 * G5 卷，不在此重复。不放 login helper——会掩盖 G5 弹窗断言。
 */
async function dismissBalanceWarning(page: Page): Promise<void> {
  const confirm = page.getByTestId('oms-home-balance-warning-confirm');
  try {
    await confirm.waitFor({ state: 'visible', timeout: 10000 });
  } catch {
    return;
  }
  await confirm.click();
  await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
}

let noPerm: SubAccountFixture;
let withPerm: SubAccountFixture;

test.describe('B10 G1 · TC-WP01-006 子账号下单守卫 UI 三腿', () => {
  test.beforeAll(async () => {
    // 无下单权限：仅授库存产品（OMS-2.4），与 Cucumber 服务端腿同授权形态。
    noPerm = await createOmsSubAccountFixture('noperm', ['OMS-2.4']);
    withPerm = await createOmsSubAccountFixture('withperm', ['OMS-2.3', 'OMS-2.3.1']);
  });

  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
  });

  test('TC-WP01-006 菜单腿：无下单权限子账号菜单无一件代发出库子项', async ({ page }) => {
    await loginAsOmsCustomer(page, noPerm.account, noPerm.password);
    await dismissBalanceWarning(page);
    await expect(page.getByTestId('oms-shell-menu')).toBeVisible();
    // 正对照：已授权库存子项在册（展开库存子菜单后可见），证明菜单已装配。
    await page.getByTestId('oms-shell-submenu-oms.inventory').click();
    await expect(page.getByTestId(STOCK_MENU_ITEM)).toBeVisible();
    // 仓储服务子菜单整体未装配（无任一仓储子项授权），出库/入库子项均不在册。
    await expect(page.getByTestId('oms-shell-submenu-oms.warehouse-service')).toHaveCount(0);
    await expect(page.getByTestId(OUTBOUND_MENU_ITEM)).toHaveCount(0);
    await expect(page.getByTestId(INBOUND_MENU_ITEM)).toHaveCount(0);
  });

  test('TC-WP01-006 首页卡片腿：首页无能进入下单表单的入口', async ({ page }) => {
    await loginAsOmsCustomer(page, noPerm.account, noPerm.password);
    await page.goto('/#/home');
    await expect(page.getByTestId('oms-home-announcements')).toBeVisible();
    // 复刻首页无出库卡片（领星为击弹「无权限！」）；判据 = 无下单入口在册。
    await expect(page.getByTestId('oms-outbound-create')).toHaveCount(0);
    await expect(page.getByTestId(OUTBOUND_MENU_ITEM)).toHaveCount(0);
  });

  // D-48-01 销项复核（第 50 轮）：Frontend 已按装配菜单/授权收口
  // OMS 出库/入库/认领页呈现层；本例去掉 fixme 后以原断言真浏览器
  // 复跑，无下单权限子账号直链不得出现新建入口与下单表单。
  test('TC-WP01-006 直链腿：直达出库页不得出现新建入口与下单表单', async ({ page }) => {
    await loginAsOmsCustomer(page, noPerm.account, noPerm.password);
    await page.goto('/#/service/outbound');
    // 给页面装配/列表请求留出落地时间后再断言入口缺席（避免未渲染误判）。
    await page.waitForLoadState('networkidle');
    await expect(page.getByTestId('oms-outbound-forbidden')).toBeVisible();
    await expect(page.getByTestId('oms-outbound-create')).toHaveCount(0);
    await expect(page.getByTestId('oms-outbound-dialog')).toHaveCount(0);
  });

  test('TC-WP01-006 正对照：有下单权限子账号菜单子项在册且直链可达新建入口', async ({ page }) => {
    await loginAsOmsCustomer(page, withPerm.account, withPerm.password);
    await dismissBalanceWarning(page);
    await page.getByTestId('oms-shell-submenu-oms.warehouse-service').click();
    await expect(page.getByTestId(OUTBOUND_MENU_ITEM)).toBeVisible();
    await page.goto('/#/service/outbound');
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    await expect(page.getByTestId('oms-outbound-create')).toBeVisible();
  });

  test('G1 子账号管理面：管理员账号管理页回显账号与角色面', async ({ page }) => {
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/system/accounts');
    await expect(page.getByTestId('oms-accounts-real-table')).toBeVisible();
    // 真实数据回显：本批夹具子账号行（行 testid 以账号为键；表内只列子账号，
    // 管理员本人不在行集——2026-12-12 首跑实测口径）。
    await expect(page.getByTestId(`oms-accounts-real-row-detail-${noPerm.account}`)).toBeVisible();
    await expect(page.getByTestId(`oms-accounts-real-row-detail-${withPerm.account}`)).toBeVisible();
    await expect(page.getByTestId('oms-accounts-real-create')).toBeVisible();
    // 角色面：经装配菜单「系统设置 → 角色管理」进入（页签 testid 落 pane
    // 非页签头、同组件 hash 切换不重挂载，均不可作入口），真实角色表渲染。
    await page.getByTestId('oms-shell-submenu-oms.system').click();
    await page.getByTestId('oms-shell-menu-item-oms.system.roles').click();
    await expect(page.getByTestId('oms-roles-real-table')).toBeVisible();
    await expect(page.getByTestId('oms-roles-real-create')).toBeVisible();
  });
});
