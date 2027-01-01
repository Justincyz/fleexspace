import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InventoryProductsView from '../views/InventoryProductsView.vue'
import OpsView from '../views/OpsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 库存分质量对齐 + WP-04 新端点接线包 · OMP 侧 mock 模式测试：
 * 全局库存·产品库存分质量呈现（当前客户/仓上下文过滤 + 口径标注）、
 * 运维处置认领到期手动触发（首跑到期 1 单、重复触发不重计）、
 * 入库单完成取消行级处置（CANCELLING → CANCELLED、按钮收口）。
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
  vi.useRealTimers()
  document.body.innerHTML = ''
})

describe('OMP 全局库存 · 产品库存（mock）', () => {
  it('按当前客户/仓呈现分质量行，全量口径有标注', async () => {
    seedOmpSession()
    const wrapper = await mountPage(InventoryProductsView)
    const table = wrapper.find('[data-testid="omp-inventory-products-table"]').text()
    expect(table).toContain('MUSETESTSKU01')
    expect(table).toContain('MUSETESTSKU02-BIG')
    // 其他客户（5PAE002）的产品不入当前客户视图
    expect(table).not.toContain('MUSE-J10-001')
    const row = wrapper.findAll('tr').find((r) => r.text().includes('MUSETESTSKU01'))
    expect(row?.text()).toContain('7') // 正品可用
    expect(row?.text()).toContain('1') // 次品
    expect(wrapper.text()).toContain('不得以全量可用推断可出库量')
  })
})

describe('OMP 运维处置（mock）', () => {
  it('认领到期手动触发：首跑到期 1 单并呈现落点，再跑不重计', async () => {
    // 固定演示时点（同 shared inventory-quality 口径）：种子单 IC2612010RS
    // 失效日 2026-12-30，真实日期越过后首跑会变到期 2 单（日期炸弹）
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2026-12-08T03:00:00Z'))
    seedOmpSession()
    await mountPage(OpsView)
    byTestId('omp-ops-claim-expiry-run').click()
    await settle()
    const first = byTestId('omp-ops-claim-expiry-result').textContent ?? ''
    expect(first).toContain('到期 1 单')
    expect(first).toContain('IC2611280ZZ')
    expect(first).toContain('异常区虚拟库位')
    byTestId('omp-ops-claim-expiry-run').click()
    await settle()
    expect(byTestId('omp-ops-claim-expiry-result').textContent).toContain('到期 0 单')
  })

  it('完成取消：取消中样例单行级处置落已取消，按钮随之收口', async () => {
    seedOmpSession()
    const wrapper = await mountPage(OpsView)
    const table = wrapper.find('[data-testid="omp-ops-cancel-table"]').text()
    expect(table).toContain('PO2612070011')
    expect(table).toContain('取消中')
    byTestId('omp-ops-cancel-row-complete-PO2612070011').click()
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('PO2612070011'))
    expect(row?.text()).toContain('已取消')
    const button = byTestId('omp-ops-cancel-row-complete-PO2612070011') as HTMLButtonElement
    expect(button.disabled).toBe(true)
    // 另一单不受影响
    const other = wrapper.findAll('tr').find((r) => r.text().includes('PO2612070012'))
    expect(other?.text()).toContain('取消中')
  })
})
