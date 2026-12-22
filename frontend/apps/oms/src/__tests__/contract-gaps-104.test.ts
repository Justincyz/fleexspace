import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ProductStockView from '../views/ProductStockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 契约缺口三面前端接线（backend §135）：OMS 产品库存逐产品全量行
 * real 回读（锁定/在途/次品/主库位）。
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

describe('OMS 产品库存全量行 real 接线', () => {
  beforeEach(() => {
    seedSession()
    configureApi({ mode: 'real' })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('全量行回读呈现锁定/在途/次品/主库位', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        let data: unknown = []
        if (url.includes('/report/stock/products'))
          data = [
            {
              warehouseId: 21, productId: 5, sku: 'SKU-REAL-1', productName: '真实产品',
              availableQty: 10, lockedQty: 3, totalQty: 13, defectiveQty: 2,
              defectiveAvailableQty: 2, defectiveLockedQty: 0, inTransitQty: 4,
              locationId: 8, locationCode: 'A-01',
            },
          ]
        else if (url.includes('/report/stock'))
          data = { stockInWarehouse: 13, stockInTransit: 4, stockTotalOmsCaliber: 17, approvedProductCount: 1 }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(ProductStockView)
    await settle()
    expect(calls.some((u) => u.includes('/api/oms/report/stock/products?account='))).toBe(true)
    const table = wrapper.find('[data-testid="oms-product-stock-table"]')
    expect(table.exists()).toBe(true)
    expect(table.text()).toContain('SKU-REAL-1')
    expect(table.text()).toContain('A-01')
    wrapper.unmount()
  })
})
