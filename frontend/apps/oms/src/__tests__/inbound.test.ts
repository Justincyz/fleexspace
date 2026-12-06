import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import ClaimsView from '../views/ClaimsView.vue'
import InboundView from '../views/InboundView.vue'
import ProductStockView from '../views/ProductStockView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 入库链（第 3 波）', () => {
  it('入库单详情：少收差异与补收队列与 WMS 同源呈现，客户可确认结案', async () => {
    seedSession()
    const wrapper = await mountPage(InboundView)
    const row = wrapper.findAll('tr').find((r) => r.text().includes('IB2612060002'))
    if (!row) throw new Error('未找到入库单行')
    await row.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('DISC-261206-001')
    expect(wrapper.text()).toContain('待补收（队列中）')
    const btn = wrapper.findAll('button').find((b) => b.text() === '确认少收结案')
    await btn?.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('已关闭（客户确认）')
  })

  it('产品库存：总库存/在途分列；选择器只列可用 > 0', async () => {
    seedSession()
    const wrapper = await mountPage(ProductStockView)
    expect(wrapper.text()).toContain('MUSETESTSKU01')
    const select = wrapper.find('.el-select')
    await select.trigger('click')
    await nextTick()
    const options = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).map(
      (o) => o.textContent ?? '',
    )
    expect(options.some((t) => t.includes('MUSETESTSKU02-BIG'))).toBe(true)
    expect(options.some((t) => t.includes('MUSETESTSKU04-HEAVY'))).toBe(false)
  })

  it('认领：失效日期单字段呈现（2026-12-30，不双标）', async () => {
    seedSession()
    const wrapper = await mountPage(ClaimsView)
    expect(wrapper.text()).toContain('IC2612010RS')
    expect(wrapper.text()).toContain('2026-12-30')
    expect(wrapper.text()).toContain('MUSEKW01')
  })
})
