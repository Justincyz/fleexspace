import { afterEach, describe, expect, it } from 'vitest'
import type { VueWrapper } from '@vue/test-utils'
import { resetApiConfig } from '@fleex/shared'
import DefectiveDisposalView from '../views/DefectiveDisposalView.vue'
import ReturnsView from '../views/ReturnsView.vue'
import { mountPage } from './helpers'
import { flushPromises } from '@vue/test-utils'
import { nextTick } from 'vue'

async function settle(ms = 60) {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
  await flushPromises()
  await nextTick()
}

/**
 * 处置簇页面 · mock 模式（处置簇接线包 2026-12-08，D0010）：
 * - 次品弃置单面：种子队列回显（已执行单 feeDocNo）、未确认申请原文拦截、
 *   确认后申请入队、审批执行回填费用单号；
 * - 处置状态配置：两面内置态回显（退货面三态 + 异常件面四态，§56）、适用面
 *   筛选、code 校验原文、新建自定义态（含异常件面建态与面/动作适配矩阵
 *   原文拦截）、编辑与启停；
 * - 退件次品处置：选项动态渲染（正品部分状态不入列）、返修去向强制、
 *   DISPOSE 直执原文拦截 + 销毁三段链二次确认闸。
 */

let wrappers: VueWrapper[] = []

afterEach(() => {
  wrappers.forEach((w) => w.unmount())
  wrappers = []
  document.body.innerHTML = ''
  resetApiConfig()
})

async function mountView(component: unknown, tab: string): Promise<VueWrapper> {
  const wrapper = await mountPage(component as never, { tab })
  wrappers.push(wrapper)
  return wrapper
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到 testid=${id}`)
  return el as HTMLElement
}

async function setInputValue(testId: string, value: string) {
  const root = byTestId(testId)
  const el = (
    root.matches('input, textarea') ? root : (root.querySelector('input, textarea') ?? root)
  ) as HTMLInputElement
  el.value = value
  el.dispatchEvent(new Event('input', { bubbles: true }))
  el.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}

async function pickSelectOption(selectTestId: string, text: string) {
  const select = byTestId(selectTestId)
  select.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
  select.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle(120)
  const dropdownId =
    select.querySelector('input')?.getAttribute('aria-controls') ??
    select.getAttribute('aria-controls')
  const scope: ParentNode = dropdownId
    ? (document.getElementById(dropdownId) ?? document.body)
    : document.body
  const items = [...scope.querySelectorAll('.el-select-dropdown__item')]
  const item = items.find((el) => el.textContent?.includes(text))
  if (!item) {
    throw new Error(
      `下拉 ${selectTestId} 未找到选项「${text}」，候选：${items.map((el) => el.textContent).join(' | ')}`,
    )
  }
  ;(item as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle()
}

describe('WMS 次品处理 · 弃置单面（mock 模式）', () => {
  it('种子队列回显：待审批与已执行并列，已执行单 feeDocNo 呈现', async () => {
    await mountPage(DefectiveDisposalView as never, { tab: 'disposals' }).then((w) =>
      wrappers.push(w),
    )
    const text = document.body.textContent ?? ''
    expect(text).toContain('DSP00000901')
    expect(text).toContain('DSP00000902')
    expect(text).toContain('待审批')
    expect(text).toContain('已执行')
    expect(text).toContain('TR#2026120600001')
  })

  it('未勾选二次确认申请 → DESTRUCTION_APPROVAL_REQUIRED 原文拦截，不入队', async () => {
    await mountPage(DefectiveDisposalView as never, { tab: 'disposals' }).then((w) =>
      wrappers.push(w),
    )
    await pickSelectOption('wms-disposition-apply-row-select', 'MUSETESTSKU02-BIG')
    await setInputValue('wms-disposition-apply-destination-input', '有资质回收商')
    byTestId('wms-disposition-apply-submit').click()
    await settle()
    expect(byTestId('wms-disposition-apply-error').textContent).toContain(
      '[DESTRUCTION_APPROVAL_REQUIRED] 弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
    )
    expect(document.body.textContent).not.toContain('DSP00009003')
  })

  it('确认后申请入队；审批执行出仓并回填费用单号', async () => {
    await mountPage(DefectiveDisposalView as never, { tab: 'disposals' }).then((w) =>
      wrappers.push(w),
    )
    await pickSelectOption('wms-disposition-apply-row-select', 'MUSETESTSKU02-BIG')
    await setInputValue('wms-disposition-apply-destination-input', '有资质回收商')
    byTestId('wms-disposition-apply-confirm-checkbox').click()
    await settle()
    byTestId('wms-disposition-apply-submit').click()
    await settle()
    expect(byTestId('wms-disposition-apply-result').textContent).toContain('DSP00009003')
    expect(byTestId('wms-disposition-apply-result').textContent).toContain('待审批')

    byTestId('wms-disposition-row-approve-DSP00000901').click()
    await settle()
    const text = document.body.textContent ?? ''
    expect(text).toContain('TR#')
    // 已执行行不再出现审批按钮（队列按状态过滤「待审批」后仅剩新申请单；
    // 断言收口到队列表格本体，操作结果条中的单号留痕不在此列）
    await pickSelectOption('wms-disposition-queue-status-select', '待审批')
    const queueText = byTestId('wms-disposition-queue-table').textContent ?? ''
    expect(queueText).not.toContain('DSP00000901')
    expect(queueText).toContain('DSP00009003')
  })
})

describe('WMS 处置状态配置（mock 模式）', () => {
  it('两面内置态回显（退货面三态 + 异常件面四态；代码/动作/计费标识/适用面/内置标记）', async () => {
    await mountView(DefectiveDisposalView, 'states')
    const text = document.body.textContent ?? ''
    expect(text).toContain('BRAND_NEW')
    expect(text).toContain('REPAIR_RETURN')
    expect(text).toContain('REPAIR_QTY')
    expect(text).toContain('DISPOSE')
    expect(text).toContain('DISPOSED_QTY')
    expect(text).toContain('EXC_TO_DEFECTIVE')
    expect(text).toContain('EXC_RETURNED')
    expect(text).toContain('EXC_DISPOSE')
    expect(text).toContain('EXC_RESTORED')
    expect(text).toContain('退货处置面')
    expect(text).toContain('异常件处置面')
    expect(text).toContain('内置')
  })

  it('适用面筛选（mock 本地过滤）：异常件面只剩 EXC 态；退货面只剩三态', async () => {
    await mountView(DefectiveDisposalView, 'states')
    await pickSelectOption('wms-disposition-states-scope-filter', '异常件处置面')
    let tableText = byTestId('wms-disposition-states-table').textContent ?? ''
    expect(tableText).toContain('EXC_TO_DEFECTIVE')
    expect(tableText).toContain('EXC_RESTORED')
    expect(tableText).not.toContain('BRAND_NEW')
    expect(tableText).not.toContain('REPAIR_RETURN')
    await pickSelectOption('wms-disposition-states-scope-filter', '退货处置面')
    tableText = byTestId('wms-disposition-states-table').textContent ?? ''
    expect(tableText).toContain('BRAND_NEW')
    expect(tableText).not.toContain('EXC_TO_DEFECTIVE')
  })

  it('异常件面建态：scope + RESTORE 合法入列；RESTORE 落退货面 → 适配矩阵原文拦截', async () => {
    await mountView(DefectiveDisposalView, 'states')
    byTestId('wms-disposition-states-create').click()
    await settle()
    await setInputValue('wms-disposition-state-create-code-input', 'EXC_HOLD')
    await setInputValue('wms-disposition-state-create-name-input', '暂存待客户确认')
    await pickSelectOption('wms-disposition-state-create-scope-select', '异常件处置面')
    await pickSelectOption('wms-disposition-state-create-action-select', '移除异常恢复')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    expect(document.body.textContent).toContain('EXC_HOLD')
    // 同一动作落退货面：建态即原文拦截（与后端校验同源）
    byTestId('wms-disposition-states-create').click()
    await settle()
    await setInputValue('wms-disposition-state-create-code-input', 'BAD_RESTORE')
    await setInputValue('wms-disposition-state-create-name-input', '错面恢复')
    await pickSelectOption('wms-disposition-state-create-action-select', '移除异常恢复')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    expect(byTestId('wms-disposition-state-create-error').textContent).toContain(
      '移除异常恢复（RESTORE）仅适用于异常件处置面，退货面不可选用',
    )
    expect(document.body.textContent).not.toContain('BAD_RESTORE')
  })

  it('新增：code 非大写蛇形 → 后端原文拦截；修正后入列', async () => {
    await mountView(DefectiveDisposalView, 'states')
    byTestId('wms-disposition-states-create').click()
    await settle()
    await setInputValue('wms-disposition-state-create-code-input', 'grade-b')
    await setInputValue('wms-disposition-state-create-name-input', '次品分级')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    expect(byTestId('wms-disposition-state-create-error').textContent).toContain(
      '处置状态代码须为大写蛇形（字母开头、字母/数字/下划线）: grade-b',
    )
    await setInputValue('wms-disposition-state-create-code-input', 'GRADE_B_STOCK')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    expect(document.body.textContent).toContain('GRADE_B_STOCK')
    expect(document.body.textContent).toContain('自定义')
  })

  it('编辑：名称可改并回显；停用后开关关闭', async () => {
    await mountView(DefectiveDisposalView, 'states')
    byTestId('wms-disposition-states-row-edit-REPAIR_RETURN').click()
    await settle()
    await setInputValue('wms-disposition-state-edit-name-input', '返修回商家')
    byTestId('wms-disposition-state-edit-confirm').click()
    await settle()
    expect(document.body.textContent).toContain('返修回商家')
    const toggle = byTestId('wms-disposition-states-row-enabled-DISPOSE')
    expect(toggle.classList.contains('is-checked')).toBe(true)
    toggle.click()
    await settle()
    expect(
      byTestId('wms-disposition-states-row-enabled-DISPOSE').classList.contains('is-checked'),
    ).toBe(false)
  })
})

describe('WMS 退件次品处置 · 动态状态集（mock 模式）', () => {
  it('选项动态渲染：正品部分状态（BRAND_NEW）不入列；返修去向强制原文', async () => {
    await mountView(ReturnsView, 'defective')
    await pickSelectOption('wms-returns-defective-order-select', 'RT2612060002')
    const select = byTestId('wms-returns-defective-state-select')
    select.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
    select.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    await settle(120)
    const optionsText = [...document.querySelectorAll('.el-select-dropdown__item')]
      .map((el) => el.textContent)
      .join(' | ')
    expect(optionsText).toContain('返修商家')
    expect(optionsText).toContain('弃置')
    expect(optionsText).not.toContain('BRAND_NEW')
    // 异常件面状态不串扰退货处置下拉（两面子集互不串扰，§56）
    expect(optionsText).not.toContain('EXC_RETURNED')
    expect(optionsText).not.toContain('EXC_TO_DEFECTIVE')
    await pickSelectOption('wms-returns-defective-state-select', '返修商家')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-error').textContent).toContain(
      '处置状态「返修商家」必须指定去向（处置必有落点）',
    )
    await setInputValue('wms-returns-defective-destination-input', '商家售后仓')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-result').textContent).toContain('RPR')
    expect(byTestId('wms-returns-defective-result').textContent).toContain('商家售后仓')
  })

  it('DISPOSE 直执原文拦截并引导销毁三段链；未确认闸原文、确认后提交', async () => {
    await mountView(ReturnsView, 'defective')
    await pickSelectOption('wms-returns-defective-order-select', 'RT2612060002')
    await pickSelectOption('wms-returns-defective-state-select', '弃置')
    expect(
      document.body.querySelector('[data-testid="wms-returns-defective-destroy-panel"]'),
    ).not.toBeNull()
    await setInputValue('wms-returns-defective-destination-input', '销毁场')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-error').textContent).toContain(
      '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
    )
    byTestId('wms-returns-defective-destroy-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-error').textContent).toContain(
      '[DESTRUCTION_APPROVAL_REQUIRED] 销毁为不可逆操作，须二次确认后提交审批',
    )
    byTestId('wms-returns-defective-destroy-confirm-checkbox').click()
    await settle()
    byTestId('wms-returns-defective-destroy-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-destroy-result').textContent).toContain('销毁申请已提交')
  })
})
