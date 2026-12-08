import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * waveCode 销项 + 库存调整/盘点详情接线包 · WMS 侧 mock 模式测试：
 * 库存调整 tab 以样例行 + 本地规则运行（与服务层逐条同源）——守卫原文
 * （0 量 / 幽灵行 / 击穿可用）、成功落账回显与记录新增；盘点单 tab 以
 * 样例单本地查询——已完成单行级留痕、进行中单实盘/差异为空、未命中
 * 按后端同文案呈现 NOT_FOUND。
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

function setInputValue(container: HTMLElement, value: string) {
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}

async function openTab(label: string) {
  const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
    el.textContent?.includes(label),
  )
  if (!header) throw new Error(`未找到页签：${label}`)
  header.click()
  await settle()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 库存调整 · mock 模式（本地规则同源）', { timeout: 30000 }, () => {
  it('守卫原文：0 量 / 击穿可用 / 幽灵行三文案落错误区', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('库存调整')
    await pickSelectOption('wms-stock-adjust-row-select', '可用 7')
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '0')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '[VALIDATION_FAILED] 调整量不可为 0',
    )
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '-99')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '调整后可用库存为负（available=7, delta=-99）',
    )
    // 幽灵行（无流水样例行）
    await pickSelectOption('wms-stock-adjust-row-select', 'MUSETESTSKU02-BIG')
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '1')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '仅可调整产生过流水的库存（inventory=3）',
    )
  })

  it('成功调整：回显总量/可用变化，记录新增且 docNo 按服务端规则生成', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('库存调整')
    // 初始样例记录在表
    expect(byTestId('wms-stock-adjustments-table').textContent).toContain('ADJ-MOCK-0001')
    await pickSelectOption('wms-stock-adjust-row-select', '可用 7')
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '2')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    const result = byTestId('wms-stock-adjust-result').textContent ?? ''
    expect(result).toContain('总量 7 → 9')
    expect(result).toContain('可用 7 → 9')
    expect(result).toMatch(/ADJ-1-\d+/)
    const table = byTestId('wms-stock-adjustments-table').textContent ?? ''
    expect(table).toMatch(/ADJ-1-\d+/)
    expect(table).toContain('+2')
  })
})

describe('WMS 盘点单详情 · mock 模式（本地查询）', { timeout: 30000 }, () => {
  it('已完成单：单头 + 行级账面/实盘/差异留痕；进行中单实盘为空', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    setInputValue(byTestId('wms-stocktake-id-input'), '1')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('已完成')
    expect(detail).toContain('按产品')
    expect(detail).toContain('MUSETESTSKU01')
    const lines = byTestId('wms-stocktake-lines-table').textContent ?? ''
    expect(lines).toContain('-1')
    // 进行中单：实盘 / 差异呈现 —
    setInputValue(byTestId('wms-stocktake-id-input'), '2')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    expect(byTestId('wms-stocktake-lines-table').textContent).toContain('—')
  })

  it('未命中：按后端同文案呈现 [NOT_FOUND] 盘点单不存在', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    setInputValue(byTestId('wms-stocktake-id-input'), '99')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    expect(byTestId('wms-stocktake-error').textContent).toContain('[NOT_FOUND] 盘点单不存在: 99')
  })
})
