import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundExceptionsView from '../views/OutboundExceptionsView.vue'
import ProductStockView from '../views/ProductStockView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * mock-only 页接线（§102 登记六页）：OMS 异常订单 real 走异常队列 +
 * 改址端点；产品库存 real 走库存汇总 + 可下单产品面，
 * 逐产品全量库存行无契约面如实登记。
 */
function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

describe('OMS mock-only 页 real 接线', () => {
  beforeEach(() => {
    seedSession()
    session.result!.menus = [
      {
        code: 'oms.warehouse-service',
        title: '仓储服务',
        children: [
          { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
        ],
      },
    ] as never
    configureApi({ mode: 'real' })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('异常订单 real：队列回读，改址走 change-zip 后刷新', async () => {
    const calls: Array<{ url: string; method: string }> = []
    let exceptions = [
      {
        id: 31,
        docNo: 'EX-REAL-1',
        outboundOrderId: 42,
        type: 'ZONE_WEIGHT',
        reason: '邮编超出分区',
        status: 'OPEN',
        omsVisible: true,
        disposition: null,
        dispositionNote: null,
        createdAt: '2026-12-21T00:00:00Z',
      },
    ]
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method })
        let data: unknown = exceptions
        if (url.includes('/change-zip')) {
          exceptions = []
          data = { id: 42 }
        }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(OutboundExceptionsView)
    await settle()
    expect(calls.some((c) => c.url.includes('/api/oms/outbound-orders/exceptions?customerId=11'))).toBe(true)
    expect(wrapper.text()).toContain('EX-REAL-1')
    await wrapper
      .find('[data-testid="oms-outbound-exceptions-row-change-zip-EX-REAL-1"]')
      .trigger('click')
    await settle()
    const input = document.body.querySelector(
      '[data-testid="oms-outbound-exceptions-zip-input"]',
    ) as HTMLInputElement
    input.value = '10001'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    ;(
      document.body.querySelector(
        '[data-testid="oms-outbound-exceptions-zip-dialog-confirm"]',
      ) as HTMLElement
    ).click()
    await settle()
    expect(
      calls.some((c) => c.method === 'POST' && c.url.includes('/outbound-orders/42/change-zip')),
    ).toBe(true)
    wrapper.unmount()
  })

  it('产品库存 real：汇总 + 全量行 + 可下单产品回读', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        let data: unknown = []
        if (url.includes('/api/oms/report/stock/products'))
          data = [{ warehouseId: 21, productId: 61, sku: 'SKU-REAL-1', productName: '真实产品', availableQty: 44, lockedQty: 1, totalQty: 45, defectiveQty: 0, defectiveAvailableQty: 0, defectiveLockedQty: 0, inTransitQty: 2, locationId: 8, locationCode: 'A-01' }]
        else if (url.includes('/api/oms/report/stock'))
          data = { stockInWarehouse: 120, stockInTransit: 30, stockTotalOmsCaliber: 150, approvedProductCount: 8 }
        else if (url.includes('/selectable-products'))
          data = [{ productId: 61, sku: 'SKU-REAL-1', availableQty: 44 }]
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(ProductStockView)
    await settle()
    expect(calls.some((u) => u.includes('/api/oms/report/stock'))).toBe(true)
    expect(calls.some((u) => u.includes('/selectable-products?customerId=11&warehouseId=21'))).toBe(true)
    expect(wrapper.text()).toContain('SKU-REAL-1')
    expect(wrapper.text()).toContain('120')
    expect(wrapper.find('[data-testid="oms-product-stock-real-note"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
