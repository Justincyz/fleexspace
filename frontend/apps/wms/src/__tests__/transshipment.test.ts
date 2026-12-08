import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import TransshipmentView from '../views/TransshipmentView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 转运页面接线包 · WMS 转运作业页 mock 模式测试：种子三单按当前仓呈现；
 * 详情作业走 shared 本地规则——★未收齐出库拦截原文 + SHIP_BLOCKED 留痕即时
 * 呈现（状态不变），补收后出库成功、计费留痕与关单状态保形。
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

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 转运作业页 · mock 模式', () => {
  it('种子三单呈现；拣货路由视角注明无独立拣货环节', async () => {
    seedSession()
    const wrapper = await mountPage(TransshipmentView, { tab: 'picking' })
    const table = wrapper.find('[data-testid="wms-transshipment-table"]').text()
    expect(table).toContain('TOO2612070001')
    expect(table).toContain('TOO2612070002')
    expect(table).toContain('TOO2612070003')
    expect(wrapper.text()).toContain('转运链无独立拣货环节')
  })

  it('★未收齐出库拦截原文 + 留痕即时呈现；补收后出库关单', async () => {
    seedSession()
    const wrapper = await mountPage(TransshipmentView)
    byTestId('wms-transshipment-row-detail-TOO2612070001').click()
    await settle()
    byTestId('wms-transshipment-line-ship-1001').click()
    await settle()
    expect(byTestId('wms-transshipment-detail-error').textContent).toContain(
      '未收齐禁止出库关单：尚有箱未到仓（行 MUSETESTSKU01 已收 1/2 箱），未收箱保留收货入口',
    )
    let drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('出库拦截')
    expect(drawer.textContent).toContain('部分收货')
    // 补收最后一箱 → 已收齐
    byTestId('wms-transshipment-line-receive-1001').click()
    await settle()
    drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('2 / 2')
    // 换标 4 件出库 → 关单 + 计费留痕
    setInputValue(byTestId('wms-transshipment-line-relabel-1001'), '4')
    await settle()
    byTestId('wms-transshipment-line-ship-1001').click()
    await settle()
    drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4')
    expect(wrapper.find('[data-testid="wms-transshipment-table"]').text()).toContain('已转运')
  })

  it('已关单种子：详情计费留痕与 SHIP_LINE 留痕保形', async () => {
    seedSession()
    await mountPage(TransshipmentView)
    byTestId('wms-transshipment-row-detail-TOO2612070003').click()
    await settle()
    const drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4')
    expect(drawer.textContent).toContain('行 MUSETESTSKU01 出库，换标 4 件')
  })
})
