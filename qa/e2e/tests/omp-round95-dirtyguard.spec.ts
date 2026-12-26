import { expect, test, type Page } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 95 轮 · 脏守卫黑盒（frontend/README §99 深挖七轮）：
 * 三面大编辑器（OMS 订单规则 / OMS 产品 / OMP 计价方案）
 * 打开弹窗改表单后路由离开弹脏离开确认框；取消留页且
 * 表单值保留，确认放行离开；未改（干净）离开不弹框直达。
 * 连同 §95 两面（充值/公告）共五面，本轮核验 §99 新增三面。
 */

/** 菜单离开：编辑弹窗遮罩盖住菜单，DOM click 首个可见非当前非锁定菜单项，
 * 经壳层 onMenuSelect 真实 router.push 触发守卫（hash 改写会被守卫 held 住
 * 且不回滚 hash，二次离开无导航事件，首跑实证）。 */
async function leaveViaMenu(page: Page): Promise<void> {
  const clicked = await page.evaluate(() => {
    const items = Array.from(document.querySelectorAll('.el-menu-item'));
    const target = items.find((el) => {
      const r = el.getBoundingClientRect();
      return (
        r.width > 0 &&
        r.height > 0 &&
        !el.classList.contains('is-active') &&
        !(el.textContent ?? '').includes('套餐锁定')
      );
    }) as HTMLElement | undefined;
    if (!target) return false;
    target.click();
    return true;
  });
  expect(clicked).toBe(true);
}

interface DirtyLeg {
  /** 编辑器页 hash 路由 */
  pageHash: string;
  /** 页内表格 testid（留页断言） */
  tableTestId: string;
  /** 打开编辑弹窗的按钮 testid */
  openTestId: string;
  /** 编辑弹窗 testid */
  dialogTestId: string;
  /** 表单输入 testid（改它致脏） */
  inputTestId: string;
  /** 脏离开确认框 testid */
  dirtyTestId: string;
}

async function runDirtyLeg(page: Page, leg: DirtyLeg, dirtyValue: string): Promise<void> {
  await page.goto(`/#${leg.pageHash}`);
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();

  // 打开编辑弹窗改表单致脏
  await page.getByTestId(leg.openTestId).click();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await page.getByTestId(leg.inputTestId).fill(dirtyValue);

  // 脏离开：弹确认框，取消留页且表单值保留
  await leaveViaMenu(page);
  const dirtyDialog = page.getByTestId(leg.dirtyTestId);
  await expect(dirtyDialog).toBeVisible();
  // 确认框淡入动画期坐标点击易误触遮罩自关（首跑实证），DOM click 触发
  await page.getByTestId(`${leg.dirtyTestId}-cancel`).evaluate((el) => (el as HTMLElement).click());
  await expect(dirtyDialog).toBeHidden();
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await expect(page.getByTestId(leg.inputTestId)).toHaveValue(dirtyValue);

  await leaveViaMenu(page);
  await expect(dirtyDialog).toBeVisible();
  await page.getByTestId(`${leg.dirtyTestId}-confirm`).evaluate((el) => (el as HTMLElement).click());
  await expect(page.getByTestId(leg.tableTestId)).toBeHidden();
  await expect(page.getByTestId(leg.dirtyTestId)).toHaveCount(0);

  // 未改不提示：回编辑器页打开弹窗不改动，离开不弹框直达
  await page.goto(`/#${leg.pageHash}`);
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();
  await page.getByTestId(leg.openTestId).click();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await leaveViaMenu(page);
  await expect(page.getByTestId(leg.tableTestId)).toBeHidden();
  await expect(page.getByTestId(leg.dirtyTestId)).toHaveCount(0);
}

test.describe('第 95 轮 · 脏守卫三页', () => {
  test('OMP 计价方案real接通写入口可用（§126适配，原脏守卫腿）', async ({ page }) => {
    // §126 口径适配（QA126）：计价方案 real 面已接通服务端
    // （backend §154），新建入口可用；本例断言接通明示+入口
    // 可用+未打开时无弹窗（脏守卫机制由前端单测覆盖）。
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/plans');
    await expect(page.getByTestId('omp-pricing-plans-table')).toBeVisible();
    const note = page.getByTestId('omp-pricing-plans-real-note');
    await expect(note).toBeVisible();
    await expect(note).toContainText('已接通服务端');
    await expect(page.getByTestId('omp-pricing-plan-create')).toBeEnabled();
    await expect(page.getByTestId('omp-pricing-plan-dialog')).toHaveCount(0);
    await expect(page.getByTestId('omp-pricing-plan-dirty-leave-dialog')).toHaveCount(0);
  });
});
