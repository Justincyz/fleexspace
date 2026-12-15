import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import HomeView from '../views/HomeView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
const byTestId = (id: string) => document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)

/** B5 自定义看板 OMS（D0017）：本客户范围、目录不含主数据/人效 */
describe('OMS 自定义看板（B5）', () => {
  it('mock 默认勾选渲染 + 勾选表无主数据字段', async () => {
    await mountPage(HomeView)
    await settle()
    expect(byTestId('oms-dashboard-board')?.textContent).toContain('自定义看板（本客户）')
    expect(byTestId('oms-dashboard-field-stock_total_qty')).not.toBeNull()
    byTestId('oms-dashboard-customize-open')?.click()
    await settle()
    expect(byTestId('oms-dashboard-draft-customer_total')).toBeNull()
    expect(byTestId('oms-dashboard-draft-outbound_orders_per_operator')).toBeNull()
    expect(byTestId('oms-dashboard-draft-inventory_turnover_rate')?.textContent).toContain(
      '统计窗口',
    )
  })
})
