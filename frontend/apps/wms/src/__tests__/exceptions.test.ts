import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import ExceptionsView from '../views/ExceptionsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 异常件处理页 mock 模式组件测试：队列由 shared 本地口径汇集三来源种子
 * （现场件/认领/差异），登记走本地校验与入队，销毁走二次确认弹层 → 待审批呈现。
 * 确认处置自处置数据驱动化（v1.0.17 / backend §56）按本地配置集 EXCEPTION_PARCEL
 * 面启用态动态渲染选项：四内置态全列、EXC_RETURNED 带去向关闭留痕、DISPOSE
 * 选中明示三段链且本地同源原文拦截。
 * real 模式接线见 exceptions-real-api.test.ts。
 */

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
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

/** 打开 el-select 并点选指定文案的选项（Element Plus 下拉传送到 body） */
async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId).click()
  await settle()
  const item = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

beforeEach(() => {
  seedSession()
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 异常件处理 mock 模式', { timeout: 30000 }, () => {
  it('队列汇集种子三来源：现场件/认领/差异同列，已关闭现场件缺省不入列', async () => {
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    const text = wrapper.text()
    expect(text).toContain('EX2612070001')
    expect(text).toContain('EX2612070003')
    expect(text).toContain('IC2612010RS')
    expect(text).toContain('差异确认队列')
    expect(text).not.toContain('EX2612070004')
    // 种子中待审批件直接呈现审批动作
    expect(
      maybeTestId('wms-exceptions-row-approve-destruction-SITE_PARCEL:mock-ex-3'),
    ).not.toBeNull()
  })

  it('登记：未选落点报错不入队；选落点后新件入队呈现', async () => {
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-register').click()
    await settle()
    byTestId('wms-exceptions-register-confirm').click()
    await settle()
    expect(byTestId('wms-exceptions-register-error').textContent).toContain('落点库位必填')
    expect(wrapper.text()).not.toContain('登记入队成功')
    await pickSelectOption('wms-exceptions-register-location-select', 'MUSEKW01')
    byTestId('wms-exceptions-register-confirm').click()
    await settle()
    expect(maybeTestId('wms-exceptions-register-error')).toBeNull()
    // 新登记件出现在队列（单号按本地序生成）
    expect(wrapper.text()).toContain('EX2612070005')
  })

  it('确认处置（数据驱动）：配置集四内置态动态渲染；EXC_RETURNED 带去向关闭并留痕回读', async () => {
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:mock-ex-1').click()
    await settle()
    const dialog = byTestId('wms-exceptions-disposition-dialog')
    expect(dialog.textContent).toContain('转次品（EXC_TO_DEFECTIVE）')
    expect(dialog.textContent).toContain('退回（EXC_RETURNED）')
    expect(dialog.textContent).toContain('销毁（EXC_DISPOSE）')
    expect(dialog.textContent).toContain('移除异常恢复（EXC_RESTORED）')
    // 选「退回」+ 填去向（非必填、填了留痕）→ 关闭并离队，详情回读留痕
    byTestId('wms-exceptions-disposition-option-EXC_RETURNED').click()
    await settle()
    await setInputValue('wms-exceptions-disposition-destination-input', '寄回客户指定地址')
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    expect(wrapper.text()).not.toContain('EX2612070001')
    await pickSelectOption('wms-exceptions-status-filter', '已出清')
    expect(wrapper.text()).toContain('EX2612070001')
    expect(wrapper.text()).toContain('退回（EXC_RETURNED）')
    byTestId('wms-exceptions-row-detail-SITE_PARCEL:mock-ex-1').click()
    await settle()
    const drawer = byTestId('wms-exceptions-detail-drawer')
    expect(drawer.textContent).toContain('寄回客户指定地址')
    expect(drawer.textContent).toContain('destination=寄回客户指定地址')
  })

  it('DISPOSE 选项（mock）：选中明示三段链；提交本地同源原文拦截、件不关闭', async () => {
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:mock-ex-2').click()
    await settle()
    expect(maybeTestId('wms-exceptions-disposition-dispose-note')).toBeNull()
    byTestId('wms-exceptions-disposition-option-EXC_DISPOSE').click()
    await settle()
    expect(byTestId('wms-exceptions-disposition-dispose-note').textContent).toContain('三段链')
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    expect(byTestId('wms-exceptions-disposition-error').textContent).toContain(
      '销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置',
    )
    expect(wrapper.text()).toContain('EX2612070002')
  })

  it('销毁流：未勾选二次确认不提交；勾选后行转「销毁待审批」并出现审批按钮', async () => {
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-destruction-SITE_PARCEL:mock-ex-1').click()
    await settle()
    byTestId('wms-exceptions-destruction-confirm').click()
    await settle()
    expect(byTestId('wms-exceptions-destruction-error').textContent).toContain(
      'DESTRUCTION_APPROVAL_REQUIRED',
    )
    // 未提交：该行仍为待处理（申请销毁按钮仍在、审批按钮未出现）
    expect(maybeTestId('wms-exceptions-row-destruction-SITE_PARCEL:mock-ex-1')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-approve-destruction-SITE_PARCEL:mock-ex-1')).toBeNull()
    byTestId('wms-exceptions-destruction-confirm-checkbox').click()
    await settle()
    byTestId('wms-exceptions-destruction-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('销毁待审批')
    expect(
      maybeTestId('wms-exceptions-row-approve-destruction-SITE_PARCEL:mock-ex-1'),
    ).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-destruction-SITE_PARCEL:mock-ex-1')).toBeNull()
  })
})
