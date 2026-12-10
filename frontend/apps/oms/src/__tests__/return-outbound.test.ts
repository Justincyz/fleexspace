import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import ReturnOutboundView from '../views/ReturnOutboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 退货出库页 · mock 模式（OMS 退货出库页接线包 2026-12-10；real 列表
 * 接线小包同日续，契约 OMS v1.0.20，后端 ReturnService /
 * ReturnQueryService）：本地规则按演示客户定界（他客户单不出现）、状态/
 * 申请状态/仓库/关键词/创建时间窗筛选 + 分页与 real 列表端点同语义；
 * 申请退货出库与服务端逐条同源——定界先于守卫、FBA 成功仅置标记、非
 * FBA 回后端原文、未到仓单无状态守卫；详情抽屉呈单头 + 明细行，次品
 * 处置经本地配置集解析名称（内置态 REPAIR_RETURN 与演示自定义态
 * RTN_VENDOR_RECHECK 同路径）；ID 直查本地定界、他人单同 404 原文。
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

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
  await settle()
}

async function setInputValue(testId: string, value: string) {
  const el = byTestId(testId)
  const input = (el.tagName === 'INPUT' ? el : el.querySelector('input')) as HTMLInputElement | null
  if (!input) throw new Error(`未找到输入框：${testId}`)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

function setInputEl(input: HTMLInputElement, value: string) {
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}

/** 时间窗（daterange）：逐格键入起止日 + 回车确认（本页仅一个 daterange） */
async function setCreatedRange(start: string, end: string) {
  const picker = document.body.querySelector<HTMLElement>('.el-date-editor--daterange')
  if (!picker) throw new Error('未找到创建时间窗选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  setInputEl(inputs[0] as HTMLInputElement, start)
  setInputEl(inputs[1] as HTMLInputElement, end)
  ;(inputs[1] as HTMLInputElement).dispatchEvent(
    new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }),
  )
  await settle()
}

function tableRowTexts(): string[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      '[data-testid="oms-return-outbound-table"] tbody tr',
    ),
  ].map((r) => r.textContent ?? '')
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 退货出库页 · mock 模式（v1.0.20）', { timeout: 30000 }, () => {
  it('列表：本客户四单 id 降序呈现、他客户单不出现、申请态与按钮按标记', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    const rows = tableRowTexts()
    expect(rows.length).toBe(4)
    expect(rows[0]).toContain('RT2612090504')
    expect(rows[1]).toContain('RT2612080503')
    expect(rows[2]).toContain('RT2612080502')
    expect(rows[3]).toContain('RT2612080501')
    expect(rows.join()).not.toContain('RT2612090505')
    // 已申请单（502）：已申请标记、无申请按钮；未申请单（501）：有申请按钮
    expect(rows[2]).toContain('已申请')
    expect(maybeTestId('oms-return-outbound-row-request-RT2612080502')).toBeNull()
    expect(maybeTestId('oms-return-outbound-row-request-RT2612080501')).not.toBeNull()
  })

  it('筛选：状态 / 申请状态 / 关键词逐项本地执行', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    await pickSelectOption('oms-return-outbound-filter-status', '已清点')
    byTestId('oms-return-outbound-query').click()
    await settle()
    expect(tableRowTexts().map((t) => t.includes('RT2612080501'))).toEqual([true])
    byTestId('oms-return-outbound-reset').click()
    await settle()
    expect(tableRowTexts().length).toBe(4)
    await pickSelectOption('oms-return-outbound-filter-requested', '已申请')
    byTestId('oms-return-outbound-query').click()
    await settle()
    const requestedRows = tableRowTexts()
    expect(requestedRows.length).toBe(1)
    expect(requestedRows[0]).toContain('RT2612080502')
    byTestId('oms-return-outbound-reset').click()
    await settle()
    await setInputValue('oms-return-outbound-keyword-input', 'rtn-fba-004')
    byTestId('oms-return-outbound-query').click()
    await settle()
    const keywordRows = tableRowTexts()
    expect(keywordRows.length).toBe(1)
    expect(keywordRows[0]).toContain('RT2612090504')
  })

  it('申请：FBA 单点击后翻转为已申请、按钮退场、成功注记呈现', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-request-RT2612080501').click()
    await settle()
    const rows = tableRowTexts()
    const row501 = rows.find((t) => t.includes('RT2612080501')) ?? ''
    expect(row501).toContain('已申请')
    expect(maybeTestId('oms-return-outbound-row-request-RT2612080501')).toBeNull()
    expect(byTestId('oms-return-outbound-action-note').textContent).toContain(
      '退件单 RT2612080501 已申请退货出库',
    )
  })

  it('申请：未到仓 FBA 单无状态守卫、同可申请（与服务端同源）', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-request-RT2612090504').click()
    await settle()
    const row504 = tableRowTexts().find((t) => t.includes('RT2612090504')) ?? ''
    expect(row504).toContain('已申请')
  })

  it('申请：非 FBA 单回后端原文落错误区、标记不变', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-request-RT2612080503').click()
    await settle()
    expect(byTestId('oms-return-outbound-action-error').textContent).toContain(
      '[VALIDATION_FAILED] 退货出库仅适用于 FBA 退件',
    )
    const row503 = tableRowTexts().find((t) => t.includes('RT2612080503')) ?? ''
    expect(row503).toContain('未申请')
    expect(maybeTestId('oms-return-outbound-row-request-RT2612080503')).not.toBeNull()
  })

  it('详情：单头 + 明细行，次品处置解析内置态名与留痕（单号/去向）', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-detail-RT2612080501').click()
    await settle()
    const drawer = byTestId('oms-return-outbound-detail-drawer')
    expect(drawer.textContent).toContain('RT2612080501')
    expect(drawer.textContent).toContain('已清点')
    const lines = [
      ...drawer.querySelectorAll<HTMLElement>(
        '[data-testid="oms-return-outbound-detail-lines-table"] tbody tr',
      ),
    ].map((r) => r.textContent ?? '')
    expect(lines.length).toBe(1)
    expect(lines[0]).toContain('MUSETESTSKU01')
    expect(lines[0]).toContain('返修商家（REPAIR_RETURN）')
    expect(lines[0]).toContain('RPR00000501')
    expect(lines[0]).toContain('商家售后仓（本地演示）')
    // 未申请单：抽屉内申请按钮在场
    expect(maybeTestId('oms-return-outbound-detail-request')).not.toBeNull()
  })

  it('筛选：仓库（种子同仓恒命中）/ 创建时间窗（按日双闭、本地同语义）', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    await pickSelectOption('oms-return-outbound-filter-warehouse', 'MUSEZIYING')
    byTestId('oms-return-outbound-query').click()
    await settle()
    expect(tableRowTexts().length).toBe(4)
    byTestId('oms-return-outbound-reset').click()
    await settle()
    // 2026-12-08 当日窗：仅 501（12-08 创建）；502 为 12-07、503/504 为 12-09
    await setCreatedRange('2026-12-08', '2026-12-08')
    byTestId('oms-return-outbound-query').click()
    await settle()
    const dayRows = tableRowTexts()
    expect(dayRows.length).toBe(1)
    expect(dayRows[0]).toContain('RT2612080501')
  })

  it('直查（辅助入口）：本地定界——他人单 404 原文、本人单开抽屉', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    await setInputValue('oms-return-outbound-lookup-input', '505')
    byTestId('oms-return-outbound-lookup').click()
    await settle()
    expect(byTestId('oms-return-outbound-lookup-error').textContent).toContain(
      '[NOT_FOUND] 退件单不存在: 505',
    )
    await setInputValue('oms-return-outbound-lookup-input', '501')
    byTestId('oms-return-outbound-lookup').click()
    await settle()
    expect(byTestId('oms-return-outbound-detail-drawer').textContent).toContain('RT2612080501')
  })

  it('详情：已申请单呈已申请态无申请按钮；自定义态名经本地集合同路径解析', async () => {
    seedSession()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-detail-RT2612080502').click()
    await settle()
    const drawer = byTestId('oms-return-outbound-detail-drawer')
    expect(drawer.textContent).toContain('已申请退货出库，仓库跟进处理中')
    expect(maybeTestId('oms-return-outbound-detail-request')).toBeNull()
    expect(drawer.textContent).toContain('寄回供方复检（RTN_VENDOR_RECHECK）')
    expect(drawer.textContent).toContain('FBA-REM-0502')
  })
})
