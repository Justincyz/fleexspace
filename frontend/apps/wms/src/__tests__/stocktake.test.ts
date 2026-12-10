import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 盘点链前端接线包 · WMS 侧 mock 模式测试：盘点单 tab 以本地集 +
 * 本地规则运行（与 InventoryService 逐条同源）——发起（按产品 / 按库位，
 * 账面快照）、交叠守卫原文、进行中单实盘录入后提交落账（状态 / 差异
 * 回读）、取消解冻、已终态单动作区退场。
 * StockView real 列表接线小包增（契约 WMS v1.0.19）：盘点单列表 mock
 * 同语义——初始呈现 / id 降序、状态 / 范围 / 创建时间窗筛选、空集呈现、
 * 发起后自动刷新、行「查看」进既有详情面。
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

/** 分页总数文本（el-pagination total 段；默认英文 locale 呈 Total N） */
function listTotalText(): string {
  return (
    byTestId('wms-stocktake-list-pagination').querySelector('.el-pagination__total')?.textContent ??
    ''
  )
}

/**
 * 列表创建时间窗（daterange）：逐格键入起止日 + 回车确认（value-format YYYY-MM-DD）。
 * el-date-picker 不把 data-testid 转发到 DOM 根（OMS 入库筛选同况、其测试亦不按
 * testid 定位），本页仅一个 daterange，按结构类定位。
 */
async function setCreatedRange(start: string, end: string) {
  const picker = document.body.querySelector<HTMLElement>('.el-date-editor--daterange')
  if (!picker) throw new Error('未找到创建时间窗选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  const startInput = inputs[0] as HTMLInputElement
  const endInput = inputs[1] as HTMLInputElement
  setInputValue(startInput, start)
  setInputValue(endInput, end)
  endInput.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
  await settle()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 盘点链 · mock 模式（本地规则同源）', { timeout: 30000 }, () => {
  it('发起（按产品）→ 实盘录入 → 提交落账：状态已完成、差异留痕回读', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    // 先取消样例进行中单 #2（冻结行 1），否则按产品 31 发起会撞交叠守卫
    setInputValue(byTestId('wms-stocktake-id-input'), '2')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    byTestId('wms-stocktake-cancel').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已取消')
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await pickSelectOption('wms-stocktake-start-product-select', 'MUSETESTSKU01')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    // 样例单占 #1/#2，新单为 #3；按产品 31 范围 = 库存行 1（账面 7）+ 行 2（账面 1）
    expect(byTestId('wms-stocktake-start-result').textContent).toContain('盘点单 #3 已发起')
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('进行中')
    expect(detail).toContain('按产品')
    // 缺实盘先拦截同源文案（全行必填）
    byTestId('wms-stocktake-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-error').textContent).toContain(
      '[VALIDATION_FAILED] 缺合法实盘数（inventory=1）',
    )
    // 行 1 实盘 6（盘亏 −1）、行 2 实盘 1（无差异）
    setInputValue(byTestId('wms-stocktake-counted-input-1'), '6')
    setInputValue(byTestId('wms-stocktake-counted-input-2'), '1')
    await settle()
    byTestId('wms-stocktake-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-action-result').textContent).toContain(
      '盘点单 #3 已提交，差异即时落账',
    )
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已完成')
    const lines = byTestId('wms-stocktake-lines-table').textContent ?? ''
    expect(lines).toContain('-1')
    // 终态单动作区退场
    expect(maybeTestId('wms-stocktake-submit')).toBeNull()
    expect(maybeTestId('wms-stocktake-cancel')).toBeNull()
  })

  it('发起交叠守卫：样例进行中单 #2 已冻结行 1，按库位 MUSEKW01 再发起回原文', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await pickSelectOption('wms-stocktake-start-scope-select', '按库位')
    await pickSelectOption('wms-stocktake-start-location-select', 'MUSEKW01')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-start-error').textContent).toContain(
      '[VALIDATION_FAILED] 范围内已有进行中的盘点（inventory=1）',
    )
  })

  it('发起（按库位 MUSEKW02）→ 取消：状态已取消、动作区退场', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await pickSelectOption('wms-stocktake-start-scope-select', '按库位')
    await pickSelectOption('wms-stocktake-start-location-select', 'MUSEKW02')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-start-result').textContent).toContain('盘点单 #3 已发起')
    byTestId('wms-stocktake-cancel').click()
    await settle()
    expect(byTestId('wms-stocktake-action-result').textContent).toContain('盘点单 #3 已取消')
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已取消')
    expect(maybeTestId('wms-stocktake-submit')).toBeNull()
  })

  it('发起前置校验：未选客户 / 未选产品回同源文案', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-start-error').textContent).toContain(
      '[VALIDATION_FAILED] 客户不能为空',
    )
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-start-error').textContent).toContain(
      '[VALIDATION_FAILED] 按产品盘点必须给 productId',
    )
  })
})

describe('WMS 盘点单列表 · mock 模式（本地规则同语义，契约 v1.0.19）', { timeout: 30000 }, () => {
  it('初始列表：样例单按 id 降序呈现单头（#2 进行中在前、#1 已完成在后）', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#2')
    expect(table).toContain('进行中')
    expect(table).toContain('按库位')
    expect(table).toContain('MUSEKW01')
    expect(table).toContain('#1')
    expect(table).toContain('已完成')
    expect(table).toContain('MUSETESTSKU01')
    expect(table.indexOf('#2')).toBeLessThan(table.indexOf('#1'))
    expect(listTotalText()).toContain('2')
  })

  it('状态筛选：已完成仅剩 #1', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-status-select', '已完成')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#1')
    expect(table).not.toContain('#2')
    expect(listTotalText()).toContain('1')
  })

  it('范围筛选：按库位仅剩 #2', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-scope-select', '按库位')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#2')
    expect(table).not.toContain('#1')
  })

  it('空集呈现：无已取消样例单时列表回「暂无盘点单」、总数 0', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-status-select', '已取消')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('暂无盘点单')
    expect(listTotalText()).toContain('0')
  })

  it('创建时间窗筛选：2026-12-07 当日仅 #2（按日双闭口径）', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await setCreatedRange('2026-12-07', '2026-12-07')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#2')
    expect(table).not.toContain('#1')
  })

  it('发起后列表自动刷新：新单 #3 居首；行「查看」进详情（进行中）', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await pickSelectOption('wms-stocktake-start-scope-select', '按库位')
    await pickSelectOption('wms-stocktake-start-location-select', 'MUSEKW02')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#3')
    expect(table.indexOf('#3')).toBeLessThan(table.indexOf('#2'))
    expect(listTotalText()).toContain('3')
    byTestId('wms-stocktake-list-row-detail-3').click()
    await settle()
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('进行中')
    expect(detail).toContain('MUSEKW02')
  })

  it('行「查看」进既有详情面：样例 #1 已完成 + 差异留痕', async () => {
    seedSession()
    await mountPage(StockView)
    await openTab('盘点单')
    byTestId('wms-stocktake-list-row-detail-1').click()
    await settle()
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('已完成')
    expect(detail).toContain('5PAE001')
    expect(byTestId('wms-stocktake-lines-table').textContent).toContain('-1')
  })
})
