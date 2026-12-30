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
 *
 * 深挖六十三轮（D-152-01）统一口径：全部客户/下拉选择走同一
 * helper——开浮层重试（首击偶被骨架/滚动层吞，QA147）、选项
 * 文本精确匹配（全等优先、唯一包含次之）、键盘 ArrowDown/Enter
 * 优先（D-151-02：普通点击在虚拟列表/骨架遮挡下反复 detached
 * 无界超时）、DOM click 兜底、生效判定（浮层关闭或触发器标签
 * 含目标文本）。spec 内禁止再直点 `.el-select-dropdown__item`。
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

/** 当前可见下拉浮层（最后打开者）的选项集。 */
function visibleOptions(page: Page): Locator {
  return page
    .locator('.el-select-dropdown:visible')
    .last()
    .locator('.el-select-dropdown__item');
}

/** 触发器当前呈现标签（innerText，input 落点读 value）。 */
async function triggerLabel(page: Page, testId: string): Promise<string> {
  const select = page.getByTestId(testId);
  const input = select.locator('input').first();
  const value = (await input.count()) > 0 ? await input.inputValue().catch(() => '') : '';
  const text = (await select.innerText().catch(() => '')).trim();
  return (text || value).trim();
}

/** 打开下拉浮层：首击偶被骨架/滚动层吞掉，重击至展开（QA147）。 */
async function openDropdown(page: Page, testId: string, maxAttempts = 5): Promise<Locator> {
  const select = page.getByTestId(testId);
  await expect(select).toBeVisible();
  const options = visibleOptions(page);
  // 浮层归属判定：上一浮层关闭动画中仍 :visible，不能误认成本下拉
  // （round78 连选两筛选实测）；以触发器 aria-expanded 为准，
  // 未展开时先等旧浮层关净再点。
  const triggerExpanded = async (): Promise<boolean> => {
    const expanded = select.locator('[aria-expanded="true"]');
    return (await expanded.count()) > 0;
  };
  for (let attempt = 0; attempt < maxAttempts; attempt++) {
    const optionsVisible =
      (await options.count()) > 0 &&
      (await options.first().isVisible().catch(() => false));
    if (optionsVisible && (await triggerExpanded())) {
      return options;
    }
    if (optionsVisible) {
      await expect
        .poll(
          async () =>
            (await options.count()) === 0 ||
            !(await options.first().isVisible().catch(() => false)),
          { timeout: 3000 },
        )
        .toBe(true)
        .catch(() => undefined);
    }
    await select.click();
    try {
      await expect(options.first()).toBeVisible({ timeout: 3000 });
      return options;
    } catch {
      if (attempt === maxAttempts - 1) throw new Error(`下拉未展开：${testId}`);
    }
  }
  return options;
}

type OptionMatcher =
  | { kind: 'text'; text: string }
  | { kind: 'first' }
  | { kind: 'differentFromCurrent' };

/**
 * 下拉选择统一实现：文本精确 → 键盘 ArrowDown/Enter 优先 →
 * DOM click 兜底 → 生效判定。返回选定选项的完整文本。
 */
async function selectDropdownOption(
  page: Page,
  testId: string,
  matcher: OptionMatcher,
): Promise<string> {
  const labelBefore = await triggerLabel(page, testId);
  const options = await openDropdown(page, testId);
  // 等选项目录加载完（文本非空项出现），避免在空浮层上误判
  await expect
    .poll(
      async () =>
        (await options.allInnerTexts()).some((t) => t.trim() !== ''),
      { timeout: 10000 },
    )
    .toBe(true);
  const texts = (await options.allInnerTexts()).map((t) => t.trim());
  const disabled = await options.evaluateAll((els) =>
    els.map((el) => el.classList.contains('is-disabled')),
  );
  let targetIdx = -1;
  if (matcher.kind === 'text') {
    targetIdx = texts.findIndex((t, i) => !disabled[i] && t === matcher.text);
    if (targetIdx < 0) {
      const hits = texts
        .map((t, i) => ({ t, i }))
        .filter(({ t, i }) => !disabled[i] && t.includes(matcher.text));
      // 包含匹配须唯一；多义时取最短文本（最接近精确，如 USD vs USDX）
      if (hits.length > 0) {
        hits.sort((a, b) => a.t.length - b.t.length);
        targetIdx = hits[0].i;
      }
    }
  } else if (matcher.kind === 'first') {
    targetIdx = texts.findIndex((t, i) => !disabled[i] && t !== '');
  } else {
    targetIdx = texts.findIndex(
      (t, i) => !disabled[i] && t !== '' && !labelBefore.includes(t),
    );
  }
  if (targetIdx < 0) {
    throw new Error(
      `下拉无目标选项（${testId}，当前「${labelBefore}」）：${texts.join('/')}`,
    );
  }
  const targetText = texts[targetIdx];

  const effectLanded = async (): Promise<boolean> => {
    const stillOpen =
      (await options.count()) > 0 &&
      (await options.first().isVisible().catch(() => false));
    if (!stillOpen) return true;
    const label = await triggerLabel(page, testId);
    return label.includes(targetText) && label !== labelBefore;
  };

  // 键盘优先：ArrowDown 步进至高亮项文本与目标全等后 Enter。
  // 高亮类名随 EP 版本为 is-hovering/hover，任一命中即认；
  // 检测不到高亮则放弃键盘路、走 DOM click 兜底，不盲按。
  const highlightedText = async (): Promise<string | null> =>
    options.evaluateAll((els) => {
      const hit = els.find(
        (el) =>
          el.classList.contains('is-hovering') || el.classList.contains('hover'),
      );
      return hit ? (hit.textContent ?? '').trim() : null;
    });
  let keyboardDone = false;
  for (let step = 0; step <= texts.length + 1; step++) {
    const highlighted = await highlightedText().catch(() => null);
    if (highlighted === targetText) {
      await page.keyboard.press('Enter');
      keyboardDone = true;
      break;
    }
    if (highlighted === null && step > 0) break;
    await page.keyboard.press('ArrowDown');
    await page.waitForTimeout(60);
  }
  if (keyboardDone) {
    const landed = await expect
      .poll(effectLanded, { timeout: 3000 })
      .toBe(true)
      .then(() => true)
      .catch(() => false);
    if (landed) return targetText;
  }

  // DOM click 兜底（同 round124 脏关闭确认先例）：重开浮层后
  // 按索引直点已精确匹配的选项，避普通点击的 stability 等待。
  const reopened = await openDropdown(page, testId);
  const reopenedTexts = (await reopened.allInnerTexts()).map((t) => t.trim());
  const idx = reopenedTexts.findIndex((t) => t === targetText);
  await reopened.nth(idx >= 0 ? idx : targetIdx).evaluate((el) =>
    (el as HTMLElement).click(),
  );
  await expect
    .poll(effectLanded, { timeout: 5000 })
    .toBe(true)
    .catch(() => {
      throw new Error(
        `下拉选择未生效（${testId} →「${targetText}」，当前「${labelBefore}」）`,
      );
    });
  return targetText;
}

/** el-select：按数据键文本（如 code）选定选项（文本精确+键盘优先）。 */
export async function selectOptionByTestId(
  page: Page,
  testId: string,
  optionKeyText: string,
): Promise<string> {
  return selectDropdownOption(page, testId, { kind: 'text', text: optionKeyText });
}

/** el-select：选首个可用选项（原 `.first().click()` 语义，D-152-01）。 */
export async function selectFirstOptionByTestId(
  page: Page,
  testId: string,
): Promise<string> {
  return selectDropdownOption(page, testId, { kind: 'first' });
}

/** el-select：选与当前标签不同的首个选项（切客户语义，D-151-02）。 */
export async function selectDifferentOptionByTestId(
  page: Page,
  testId: string,
): Promise<string> {
  return selectDropdownOption(page, testId, { kind: 'differentFromCurrent' });
}

/** el-select：有可用选项才选首项，无选项关浮层返回 false（条件选单语义）。 */
export async function trySelectFirstOptionByTestId(
  page: Page,
  testId: string,
): Promise<boolean> {
  const options = await openDropdown(page, testId, 1).catch(() => null);
  if (!options || (await options.count()) === 0) {
    await page.keyboard.press('Escape');
    return false;
  }
  await selectDropdownOption(page, testId, { kind: 'first' });
  return true;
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
  return openDropdown(page, testId);
}

export async function closeSelectDropdown(page: Page): Promise<void> {
  await page.keyboard.press('Escape');
}
