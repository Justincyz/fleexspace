import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetMockGenericFeeState } from '@fleex/shared'
import OmsBillsView from '../views/OmsBillsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * A 类包七 · OMS mock 模式（盘点 A21）：账单页通用费用明细逐条呈现
 * 本客户未作废记录，他人/已作废不出现。
 */
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 通用费用明细（mock，盘点 A21）', () => {
  it('本客户未出账记录呈现金额/备注，他人已作废记录不出现', async () => {
    resetMockGenericFeeState()
    seedSession({ customerCode: '5PAE001' })
    const wrapper = await mountPage(OmsBillsView)
    await settle()
    const table = wrapper.find('[data-testid="oms-generic-fee-table"]').text()
    expect(table).toContain('GF202612100001')
    expect(table).toContain('头程海运费（洛杉矶仓）')
    expect(table).toContain('GF202612100002')
    expect(table).not.toContain('GF202612090003')
    expect(wrapper.text()).toContain('已出账记录金额已含在所属账单总额内')
  })
})
