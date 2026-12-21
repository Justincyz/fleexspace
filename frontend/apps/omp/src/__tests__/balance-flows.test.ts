import { describe, expect, it } from 'vitest'
import BalanceFlowsView from '../views/BalanceFlowsView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖四轮：OMP 资金流水呈现页（§91 缺口销项）mock 分页呈现 */
describe('OMP 资金流水页', () => {
  it('默认首客户 USD 流水呈现 + 分页控件', async () => {
    seedSession({ profile: { account: 'omp-admin' } as never })
    const wrapper = await mountPage(BalanceFlowsView)
    expect(wrapper.find('[data-testid="omp-balance-flows-table"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="omp-balance-flows-pagination"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('5PAE001')
    expect(wrapper.find('[data-testid="omp-balance-flows-error"]').exists()).toBe(false)
  })
})
