import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InventoryGlobalView from '../views/InventoryGlobalView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * A 类包七 · OMP mock 模式（盘点 A19）：全局库存箱库存/退货库存两页
 * 按当前客户/仓呈现，箱库存只回尚有箱数行、退货库存只回次品行。
 */
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function seedOmpSession() {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    warehouses: [
      {
        code: 'MUSEZIYING',
        name: 'MUSETEST自营仓',
        timeZone: 'America/Los_Angeles',
        currency: 'USD',
      },
    ],
    customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
  })
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 全局库存 · 箱库存/退货库存（mock，盘点 A19）', () => {
  it('箱库存：尚有箱数行呈现、已拆空行不出现、折合件数正确', async () => {
    seedOmpSession()
    const wrapper = await mountPage(InventoryGlobalView, { tab: 'boxes' })
    await settle()
    const table = wrapper.find('[data-testid="omp-inventory-boxes-table"]').text()
    expect(table).toContain('MUSEBOX-261204-01')
    expect(table).toContain('MUSEBOX-261205-01')
    expect(table).not.toContain('MUSEBOX-261201-01')
    expect(table).toContain('12') // 2 箱 × 6 件
    expect(wrapper.text()).toContain('只回尚有箱数的行')
  })

  it('退货库存：只回次品行并标注不可出库', async () => {
    seedOmpSession()
    const wrapper = await mountPage(InventoryGlobalView, { tab: 'returns' })
    await settle()
    const table = wrapper.find('[data-testid="omp-inventory-returns-table"]').text()
    expect(table).toContain('MUSETESTSKU01')
    expect(table).not.toContain('MUSETESTSKU02-BIG')
    expect(wrapper.text()).toContain('次品不可出库')
  })
})
