import { expect, type Locator, type Page } from '@playwright/test';

/**
 * Element Plus 控件的 testid 定位辅助（B10 转化包，2026-12-12）。
 *
 * 实测口径（首跑冒烟定位）：Element Plus 把 `data-testid` 直接落在原生
 * `<input>` 上（el-input / el-input-number 均然），并非包一层容器——
 * 故「testid 元素 .locator('input')」恒空。下方 fillByTestId 先判
 * testid 元素本身是否为 input，是则直填、否则填其内层 input，
 * 两种落点同语义，不靠文案/样式定位。
 *
 * el-select 的下拉浮层（popper）挂在 body 下、选项无 testid：
 * selectOptionByTestId 以 testid 打开浮层后，在可见浮层内按
 * 选项的机器可读键文本（如状态 code / 库位 code）选定——键文本是
 * 数据键而非界面文案（同动态 testid 以 code 为键的口径），
 * 浮层范围由 testid 触发动作圈定，不做全页文案定位。
 */

export async function fillByTestId(page: Page, testId: string, value: string): Promise<void> {
  const field = page.getByTestId(testId);
  await expect(field).toBeVisible();
  const tag = await field.evaluate((el) => el.tagName);
  if (tag === 'INPUT' || tag === 'TEXTAREA') {
    await field.fill(value);
  } else {
    await field.locator('input').first().fill(value);
  }
}

/** el-select：点 testid 打开浮层，按数据键文本（如 code）点选可见选项。 */
export async function selectOptionByTestId(
  page: Page,
  testId: string,
  optionKeyText: string,
): Promise<void> {
  const select = page.getByTestId(testId);
  await expect(select).toBeVisible();
  await select.click();
  const option = page
    .locator('.el-select-dropdown:visible .el-select-dropdown__item')
    .filter({ hasText: optionKeyText })
    .first();
  await expect(option).toBeVisible();
  await option.click();
}

/** el-select 当前已选呈现文本（断言回显用；定位对象仍是 testid 元素）。 */
export async function selectDisplayText(page: Page, testId: string): Promise<string> {
  const select = page.getByTestId(testId);
  const input = select.locator('input').first();
  if ((await input.count()) > 0) {
    return input.inputValue();
  }
  return (await select.textContent())?.trim() ?? '';
}

/** 可见下拉浮层内全部选项文本（断言选项集构成用）。 */
export async function openSelectOptions(page: Page, testId: string): Promise<Locator> {
  const select = page.getByTestId(testId);
  await expect(select).toBeVisible();
  await select.click();
  const options = page.locator('.el-select-dropdown:visible .el-select-dropdown__item');
  await expect(options.first()).toBeVisible();
  return options;
}

export async function closeSelectDropdown(page: Page): Promise<void> {
  await page.keyboard.press('Escape');
}
