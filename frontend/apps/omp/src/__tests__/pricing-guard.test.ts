import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import PricingView from '../views/PricingView.vue'
import { mountPage } from './helpers'

/**
 * 第 2 波 QA 第 9 轮 S3-1 销项：PricingView 三处防误配交互的组件级测试。
 * 此前共享口径函数已有行为级断言，本文件真实驱动组件（挂载 → 点击 → 断言可见结果），
 * 把「实现存在」升级为「交互证据」：①「乘」调整保存二次确认（确认/取消两路）
 * ②方案重叠保存硬拦截 ③废弃方案的计费影响警告。
 */

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle(ms = 150) {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
  await nextTick()
}

/** 轮询等待某个 DOM 状态成立（如确认框走完关闭过渡离场），避免固定等待的时序抖动 */
async function waitUntil(check: () => boolean, timeoutMs = 4000): Promise<void> {
  const deadline = Date.now() + timeoutMs
  while (!check()) {
    if (Date.now() > deadline) throw new Error('waitUntil 超时：等待的 DOM 状态未出现')
    await settle(100)
  }
}

function bodyButton(text: string, root: ParentNode = document.body): HTMLButtonElement {
  const btn = Array.from(root.querySelectorAll('button')).find(
    (b) => b.textContent?.trim() === text,
  )
  if (!btn) throw new Error(`未找到按钮：${text}`)
  return btn as HTMLButtonElement
}

/**
 * 确认框已关闭的可见性判定：点取消后浮层 display:none 即已关闭；
 * 元素本体在与编辑弹窗浮层叠加时不一定离场，故不能以「元素不存在」为关闭标准。
 */
function messageBoxClosed(): boolean {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  if (!box) return true
  const overlay = box.closest<HTMLElement>('.el-overlay')
  return !overlay || (overlay.getAttribute('style') ?? '').includes('display: none')
}

/** 方案列表中包含指定方案编号的那一行 */
function planRow(code: string): HTMLElement {
  const row = Array.from(document.body.querySelectorAll<HTMLElement>('.el-table__row')).find((r) =>
    r.textContent?.includes(code),
  )
  if (!row) throw new Error(`未找到方案行：${code}`)
  return row
}

/** 当前打开的弹窗（按标题定位） */
function openDialog(title: string): HTMLElement {
  const dialog = Array.from(document.body.querySelectorAll<HTMLElement>('.el-dialog')).find(
    (d) => d.querySelector('.el-dialog__title')?.textContent?.trim() === title,
  )
  if (!dialog) throw new Error(`未找到弹窗：${title}`)
  return dialog
}

/** 弹窗内按表单标签定位表单项 */
function formItem(dialog: HTMLElement, label: string): HTMLElement {
  const item = Array.from(dialog.querySelectorAll<HTMLElement>('.el-form-item')).find(
    (i) => i.querySelector('.el-form-item__label')?.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到表单项：${label}`)
  return item
}

/**
 * 在指定容器内打开 el-select 并点选某个选项。
 * 下拉浮层都挂在 body 上且同名选项可重复（如两行调整的「乘」），
 * 必须点当前展开的那份：未展开的浮层带 display:none，展开的没有。
 */
async function pickSelectOption(scope: HTMLElement, optionText: string) {
  const select = scope.querySelector<HTMLElement>('.el-select')
  if (!select) throw new Error('未找到 el-select')
  ;(select.querySelector<HTMLElement>('.el-select__wrapper') ?? select).click()
  await settle()
  const items = Array.from(document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item'))
  const item = items
    .filter((i) => i.textContent?.trim() === optionText)
    .find((i) => {
      const popper = i.closest<HTMLElement>('.el-popper')
      return !popper || !(popper.getAttribute('style') ?? '').includes('display: none')
    })
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}

/** 给 el-input-number 输入数值（input + change 两段事件，与真实键入后确认等价） */
async function setInputNumber(scope: HTMLElement, value: string) {
  const input = scope.querySelector<HTMLInputElement>('.el-input-number input')
  if (!input) throw new Error('未找到 el-input-number 输入框')
  input.focus()
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}

/** 「方案调整」区中指定费用项的那一行 */
function adjustmentRow(dialog: HTMLElement, feeItemName: string): HTMLElement {
  const area = formItem(dialog, '方案调整')
  const row = Array.from(area.querySelectorAll<HTMLElement>('.adj-row')).find((r) =>
    r.textContent?.includes(feeItemName),
  )
  if (!row) throw new Error(`未找到调整行：${feeItemName}`)
  return row
}

/** 打开 QS26112100 的编辑弹窗，并把「入库操作费」调整设为 乘 1.2，停在保存前 */
async function openPlanWithMultiplyAdjustment() {
  await mountPage(PricingView, { tab: 'plans' })
  bodyButton('更新', planRow('QS26112100')).click()
  await settle()
  const dialog = openDialog('编辑报价方案')
  const row = adjustmentRow(dialog, '入库操作费')
  await pickSelectOption(row, '乘')
  await setInputNumber(row, '1.2')
  return dialog
}

function messageBox(): HTMLElement {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  if (!box) throw new Error('未找到 ElMessageBox 确认框')
  return box
}

// 注：应用已配置 Element Plus 中文语言包，ElMessageBox 默认按钮文案为确定 / 取消，
// 组件调用处也未传按钮文案——测试按真实渲染驱动（确定=确认路，取消=取消路）。

// 每例要串行驱动多步真实 UI 交互（挂载/开弹窗/开下拉/确认框），慢机上易破默认 5s 超时，故放宽套件超时
describe('OMP 报价设置 · 防误配交互（第 2 波 QA 销项 S3-1）', { timeout: 30000 }, () => {
  it('「乘」调整保存前弹二次确认，确认后才落库（TC-WP07-005 组件级）', async () => {
    const dialog = await openPlanWithMultiplyAdjustment()
    bodyButton('保存', dialog).click()
    await settle()
    // 二次确认先行出现：标题与字面换算明示都在，弹窗仍开着、尚未保存
    const box = messageBox()
    expect(box.querySelector('.el-message-box__title')?.textContent).toContain('乘调整二次确认')
    expect(box.querySelector('.el-message-box__message')?.textContent).toContain('实际倍率 ×0.012')
    expect(box.querySelector('.el-message-box__message')?.textContent).toContain('不是 ×1.2')
    expect(document.body.querySelector('.el-message')?.textContent ?? '').not.toContain(
      '方案已保存',
    )
    expect(openDialog('编辑报价方案')).not.toBeNull()
    // 点确认（确定）后才真正保存
    bodyButton('确定', box).click()
    await settle()
    expect(document.body.querySelector('.el-message')?.textContent).toContain('方案已保存')
    // 重新打开编辑：调整已落库（类型=乘、值=1.2、换算明示仍在）
    bodyButton('更新', planRow('QS26112100')).click()
    await settle()
    const reopened = openDialog('编辑报价方案')
    const row = adjustmentRow(reopened, '入库操作费')
    expect(row.querySelector<HTMLElement>('.adj-note')?.textContent).toContain('实际倍率 ×0.012')
    expect(row.querySelector<HTMLInputElement>('.el-input-number input')?.value).toBe('1.2')
  })

  it('「乘」调整二次确认点取消：不保存、重开编辑调整未落库（TC-WP07-005 组件级）', async () => {
    const dialog = await openPlanWithMultiplyAdjustment()
    bodyButton('保存', dialog).click()
    await settle()
    bodyButton('取消', messageBox()).click()
    // 确认框关闭、编辑弹窗仍在、无保存成功提示
    await waitUntil(messageBoxClosed)
    expect(document.body.querySelector('.el-message')?.textContent ?? '').not.toContain(
      '方案已保存',
    )
    expect(openDialog('编辑报价方案')).not.toBeNull()
    // 关掉编辑再重开：调整仍是默认「加 0」，乘 1.2 没有落库
    bodyButton('取消', openDialog('编辑报价方案')).click()
    await settle()
    bodyButton('更新', planRow('QS26112100')).click()
    await settle()
    const row = adjustmentRow(openDialog('编辑报价方案'), '入库操作费')
    expect(row.querySelector<HTMLElement>('.adj-note')?.textContent).not.toContain('×0.012')
    expect(row.querySelector<HTMLInputElement>('.el-input-number input')?.value).toBe('0')
  })

  it('方案改客户撞已有应收方案：保存被硬拦截、提示呈现、未落库（TC-WP07-001 组件级）', async () => {
    await mountPage(PricingView, { tab: 'plans' })
    bodyButton('更新', planRow('QS26112100')).click()
    await settle()
    const dialog = openDialog('编辑报价方案')
    // 客户改成 5PAE003：同仓 MUSEZIYING、时段与 QS26112400 重叠
    await pickSelectOption(formItem(dialog, '客户'), '5PAE003')
    bodyButton('保存', dialog).click()
    await settle()
    const message = document.body.querySelector('.el-message')?.textContent ?? ''
    expect(message).toContain('硬拦截')
    expect(message).toContain('QS26112400')
    // 弹窗保持打开，未落库：关弹窗后列表里 QS26112100 客户仍是 5PAE001、方案仍只有 3 份
    expect(openDialog('编辑报价方案')).not.toBeNull()
    bodyButton('取消', openDialog('编辑报价方案')).click()
    await settle()
    expect(planRow('QS26112100').textContent).toContain('5PAE001')
    // 方案行仍是 3 份（页面另有费用项/物流费两张表，只数带 QS 编号的方案行）
    const planRows = Array.from(document.body.querySelectorAll('.el-table__row')).filter((r) =>
      /QS\d+/.test(r.textContent ?? ''),
    )
    expect(planRows).toHaveLength(3)
  })

  it('废弃方案先弹计费影响警告，确认后状态转已废弃（TC-WP07-002 组件级）', async () => {
    await mountPage(PricingView, { tab: 'plans' })
    bodyButton('废弃', planRow('QS26112100')).click()
    await settle()
    const box = messageBox()
    expect(box.querySelector('.el-message-box__title')?.textContent).toContain('计费影响警告')
    expect(box.querySelector('.el-message-box__message')?.textContent).toContain(
      '未计费业务费用将无方案可依',
    )
    // 警告未确认前状态不变
    expect(planRow('QS26112100').textContent).not.toContain('已废弃')
    bodyButton('确定', box).click()
    await settle()
    expect(document.body.querySelector('.el-message')?.textContent).toContain('方案已废弃')
    const row = planRow('QS26112100')
    expect(row.textContent).toContain('已废弃')
    // 已废弃方案不再提供「废弃」入口
    expect(
      Array.from(row.querySelectorAll('button')).some((b) => b.textContent?.trim() === '废弃'),
    ).toBe(false)
  })

  it('废弃确认框带 testid（盘点 A14）：框本体与确认/取消按钮按 testid 定位', async () => {
    await mountPage(PricingView, { tab: 'plans' })
    bodyButton('废弃', planRow('QS26112100')).click()
    await settle()
    const box = document.body.querySelector('[data-testid="omp-pricing-discard-plan-dialog"]')
    expect(box).not.toBeNull()
    expect(
      document.body.querySelector('[data-testid="omp-pricing-discard-plan-dialog-confirm"]'),
    ).not.toBeNull()
    const cancel = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="omp-pricing-discard-plan-dialog-cancel"]',
    )
    expect(cancel).not.toBeNull()
    cancel?.click()
    await settle()
    expect(planRow('QS26112100').textContent).not.toContain('已废弃')
  })

  it('缩短有效期保存先弹计费影响确认，取消不保存、确认才落库（TC-WP07-017，盘点 A15）', async () => {
    await mountPage(PricingView, { tab: 'plans' })
    bodyButton('更新', planRow('QS26112100')).click()
    await settle()
    const dialog = openDialog('编辑报价方案')
    // QS26112100 原止日 2026-12-31 → 改早为 2026-12-01（缩短）
    await setDatePicker(dialog, 'omp-pricing-plan-valid-to-picker', '2026-12-01')
    bodyButton('保存', dialog).click()
    await settle()
    const box = document.body.querySelector('[data-testid="omp-pricing-shorten-validity-dialog"]')
    expect(box).not.toBeNull()
    expect(box?.textContent).toContain('未计费业务费用将按最新内容计费')
    // 取消：不保存，列表止日不变
    document.body
      .querySelector<HTMLButtonElement>(
        '[data-testid="omp-pricing-shorten-validity-dialog-cancel"]',
      )
      ?.click()
    await settle()
    expect(planRow('QS26112100').textContent).toContain('2026-12-31')
    // 再次保存并确认：止日落库
    bodyButton('保存', openDialog('编辑报价方案')).click()
    await settle()
    document.body
      .querySelector<HTMLButtonElement>(
        '[data-testid="omp-pricing-shorten-validity-dialog-confirm"]',
      )
      ?.click()
    await settle()
    expect(planRow('QS26112100').textContent).toContain('2026-12-01')
  })

  it('延长有效期保存不弹确认框、直接落库（TC-WP07-017 仅缩短触发）', async () => {
    await mountPage(PricingView, { tab: 'plans' })
    bodyButton('更新', planRow('QS26112100')).click()
    await settle()
    const dialog = openDialog('编辑报价方案')
    await setDatePicker(dialog, 'omp-pricing-plan-valid-to-picker', '2027-06-30')
    bodyButton('保存', dialog).click()
    await settle()
    expect(
      document.body.querySelector('[data-testid="omp-pricing-shorten-validity-dialog"]'),
    ).toBeNull()
    expect(planRow('QS26112100').textContent).toContain('2027-06-30')
  })
})

/** 给外包 div 承载 testid 的 el-date-picker 输入日期（键入 + Enter 确认，与真实操作等价） */
async function setDatePicker(scope: HTMLElement, testId: string, value: string) {
  const host = scope.querySelector<HTMLElement>(`[data-testid="${testId}"]`)
  const input = host?.querySelector<HTMLInputElement>('input')
  if (!input) throw new Error(`未找到日期输入框：${testId}`)
  input.focus()
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  input.blur()
  await settle()
}
