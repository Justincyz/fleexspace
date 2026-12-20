import { beforeEach, describe, expect, it } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { resetOrderRulesMockState } from '@fleex/shared'
import OrderRulesView from '../views/OrderRulesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 平台订单规则真页（backend §116，TC-WP10-012）：mock CRUD/重排/
 * 批量启停、条件动作编辑落表。
 */
describe('OMS 订单规则真页（mock）', () => {
  beforeEach(() => {
    resetOrderRulesMockState()
    seedSession()
    document.body.innerHTML = ''
  })

  it('新建规则（条件+动作）→ 列表呈现；再建一条后上移重排', async () => {
    const wrapper = await mountPage(OrderRulesView)
    await wrapper.find('[data-testid="oms-order-rules-create"]').trigger('click')
    await flushPromises()
    const set = async (testid: string, value: string) => {
      await wrapper.find(`[data-testid="${testid}"]`).setValue(value)
      await flushPromises()
    }
    await set('oms-order-rules-name-input', '美西规则')
    await set('oms-order-rules-cond-platformCodes', 'SHOPIFY')
    await set('oms-order-rules-cond-recipientCountries', 'US')
    await set('oms-order-rules-channel-input', 'USPS-GA')
    await wrapper.find('[data-testid="oms-order-rules-dialog-confirm"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="oms-order-rules-table"]').text()).toContain('美西规则')
    expect(wrapper.find('[data-testid="oms-order-rules-table"]').text()).toContain('SHOPIFY')

    await wrapper.find('[data-testid="oms-order-rules-create"]').trigger('click')
    await flushPromises()
    await set('oms-order-rules-name-input', '兜底规则')
    await set('oms-order-rules-channel-input', 'UPS-GND')
    await wrapper.find('[data-testid="oms-order-rules-dialog-confirm"]').trigger('click')
    await flushPromises()
    let text = wrapper.find('[data-testid="oms-order-rules-table"]').text()
    expect(text.indexOf('美西规则')).toBeLessThan(text.indexOf('兜底规则'))

    const up = wrapper.findAll('[data-testid^="oms-order-rules-row-up-"]')[1]
    await up.trigger('click')
    await flushPromises()
    text = wrapper.find('[data-testid="oms-order-rules-table"]').text()
    expect(text.indexOf('兜底规则')).toBeLessThan(text.indexOf('美西规则'))
  })
})
