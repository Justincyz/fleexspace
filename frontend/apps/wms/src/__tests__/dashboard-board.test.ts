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

/** B5 自定义看板 WMS（D0017）：当前仓库范围、勾选保存按仓 */
describe('WMS 自定义看板（B5）', () => {
  it('mock 默认勾选渲染待出库队列卡', async () => {
    await mountPage(HomeView)
    await settle()
    expect(byTestId('wms-dashboard-board')?.textContent).toContain('自定义看板（当前仓库）')
    expect(byTestId('wms-dashboard-field-pending_outbound_count')?.textContent).toContain('待出库')
    byTestId('wms-dashboard-customize-open')?.click()
    await settle()
    expect(byTestId('wms-dashboard-draft-in_transit_qty')).toBeNull()
    expect(byTestId('wms-dashboard-draft-outbound_orders_per_operator')).not.toBeNull()
  })
})
