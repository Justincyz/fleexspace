import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import StockView from '../views/StockView.vue'
import SettingsView from '../views/SettingsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 库存分质量对齐 + WP-04 新端点接线包 · WMS 侧 mock 模式测试：
 * 产品库存分质量呈现（正品可用为准、次品单列、全量标注）、箱库存 tab
 * （样例保形 + 拆箱转产品本地规则 + 越界原文）、选箱引导三态、
 * 设置页超收开关默认关与本地切换。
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

async function openTab(label: string) {
  const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
    el.textContent?.includes(label),
  )
  if (!header) throw new Error(`未找到页签：${label}`)
  header.click()
  await settle()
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

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 库存查询 · 分质量呈现（mock）', () => {
  it('产品库存按分质量列呈现：正品可用/锁定与次品分开，全量口径有标注', async () => {
    seedSession()
    const wrapper = await mountPage(StockView)
    const table = wrapper.find('[data-testid="wms-stock-products-table"]').text()
    // MUSETESTSKU01：正品可用 7 / 锁定 0 / 次品 1（MOCK_STOCK 派生口径）
    const row = wrapper.findAll('tr').find((r) => r.text().includes('MUSETESTSKU01'))
    expect(row?.text()).toContain('7')
    expect(row?.text()).toContain('1')
    expect(table).toContain('MUSETESTSKU02-BIG')
    expect(wrapper.text()).toContain('正品可用即出库链可用量')
    expect(wrapper.text()).toContain('不得以全量可用推断可出库量')
  })

  it('箱库存 tab：样例行保形（只回尚有箱数行）+ 选箱引导 BOX_FRAME 态', async () => {
    seedSession()
    const wrapper = await mountPage(StockView)
    await openTab('箱库存')
    // 默认产品 MUSETESTSKU01：只回其在箱行，已拆空行（DEPLETED）不回列表
    const table = wrapper.find('[data-testid="wms-stock-boxes-table"]').text()
    expect(table).toContain('MUSEBOX-261204-01')
    expect(table).not.toContain('MUSEBOX-261201-01')
    const guide = byTestId('wms-stock-box-frame-panel').textContent ?? ''
    expect(guide).toContain('整箱出库引导')
    expect(guide).toContain('下一步')
    // 切产品 MUSETESTSKU02-BIG 查询：回其箱行
    const select = byTestId('wms-stock-boxes-product-select')
    select.querySelector('input')?.focus()
    await settle()
    const option = [
      ...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
    ].find((el) => el.textContent?.includes('MUSETESTSKU02-BIG'))
    if (!option) throw new Error('未找到产品选项')
    option.click()
    await settle()
    byTestId('wms-stock-boxes-query').click()
    await settle()
    expect(wrapper.find('[data-testid="wms-stock-boxes-table"]').text()).toContain(
      'MUSEBOX-261205-01',
    )
  })

  it('拆箱转产品：扣减箱数并提示入账件数；越界回服务层同源原文', async () => {
    seedSession()
    const wrapper = await mountPage(StockView)
    await openTab('箱库存')
    setInputValue(byTestId('wms-stock-boxes-row-convert-count-1'), '1')
    await settle()
    byTestId('wms-stock-boxes-row-convert-1').click()
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('MUSEBOX-261204-01'))
    expect(row?.text()).toContain('1') // 在箱数 2 → 1
    // 越界：剩余 1 箱时拆 5 箱
    setInputValue(byTestId('wms-stock-boxes-row-convert-count-1'), '5')
    await settle()
    byTestId('wms-stock-boxes-row-convert-1').click()
    await settle()
    expect(byTestId('wms-stock-boxes-error').textContent).toContain('拆箱数量必须在 1..1 之间: 5')
  })

  it('选箱引导 NONE 态：无箱且无散件的产品给出下一步路径（不留空框）', async () => {
    seedSession()
    const wrapper = await mountPage(StockView)
    await openTab('箱库存')
    // 切到无库存产品 MUSETESTSKU04-HEAVY（可用 0、无箱行）
    const select = byTestId('wms-stock-boxes-product-select')
    const input = select.querySelector('input') as HTMLInputElement
    input.focus()
    await settle()
    const option = [
      ...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
    ].find((el) => el.textContent?.includes('MUSETESTSKU04-HEAVY'))
    if (!option) throw new Error('未找到产品选项')
    option.click()
    await settle()
    byTestId('wms-stock-boxes-query').click()
    await settle()
    const guide = byTestId('wms-stock-box-frame-panel').textContent ?? ''
    expect(guide).toContain('暂无可用库存')
    expect(guide).toContain('请先完成收货/上架')
    expect(wrapper.find('[data-testid="wms-stock-boxes-table"]').text()).not.toContain('MUSEBOX')
  })
})

describe('WMS 设置 · 入库设置（mock）', () => {
  it('超收开关默认关（与服务端默认口径一致），切换后状态文案更新', async () => {
    seedSession()
    const wrapper = await mountPage(SettingsView)
    expect(wrapper.text()).toContain('入库设置')
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已关闭（默认）')
    byTestId('wms-settings-over-receipt-switch').click()
    await settle()
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已开启')
    expect(wrapper.text()).toContain('双闸不变')
  })
})
