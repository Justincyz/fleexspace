import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import TransferView from '../views/TransferView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 移库取消接线（backend §143 / 契约 WMS v1.0.30）：在途行取消动作落
 * POST /{id}/cancel、取消后 CANCELLED 中文呈现且处置列无动作；
 * 滞留筛选 olderThanHours 走服务端查询。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}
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

const LOCATIONS = [
  {
    id: 101,
    code: 'DEVWH01-KW01',
    zoneId: 1,
    zoneCode: 'A01',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
]
const IN_TRANSIT = {
  id: 55,
  fromInventoryId: 501,
  toLocationId: 101,
  customerId: 11,
  warehouseId: 21,
  productId: 31,
  batchNo: '2026-12-04',
  expiryDate: null,
  fromQuality: 'POSITIVE',
  toQuality: 'POSITIVE',
  qty: 3,
  status: 'IN_TRANSIT',
  docNo: 'TR-55',
  createdAt: '2026-12-20T10:00:00',
}
const CANCELLED = { ...IN_TRANSIT, id: 53, status: 'CANCELLED', docNo: 'TR-53' }

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('移库取消接线（backend §143）', { timeout: 30000 }, () => {
  it('在途行取消落端点、CANCELLED 中文呈现、滞留筛选走服务端', async () => {
    let cancelled = false
    const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      if (url.includes('/api/wms/customers'))
        return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
      if (url.includes('/api/wms/products'))
        return jsonResponse(ok([{ id: 31, sku: 'DEV-SKU-001' }]))
      if (url.includes('/api/wms/locations')) return jsonResponse(ok(LOCATIONS))
      if (url.includes('/inventory/location-stock'))
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
      if (url.endsWith('/inventory/transfers/55/cancel')) {
        expect(init?.method).toBe('POST')
        cancelled = true
        return jsonResponse(ok({ ...IN_TRANSIT, status: 'CANCELLED' }))
      }
      if (url.includes('/inventory/transfers')) {
        return jsonResponse(
          ok(
            cancelled
              ? [{ ...IN_TRANSIT, status: 'CANCELLED' }, CANCELLED]
              : [IN_TRANSIT, CANCELLED],
          ),
        )
      }
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(TransferView)
    await settle()
    const table = byTestId('wms-transfer-orders-table')
    expect(table.textContent).toContain('已取消')
    // 滞留筛选：填 24 小时后查询走 olderThanHours
    const stale = byTestId('wms-transfer-stale-hours-input').querySelector('input')
    if (!stale) throw new Error('滞留筛选输入框缺失')
    stale.value = '24'
    stale.dispatchEvent(new Event('input', { bubbles: true }))
    stale.dispatchEvent(new Event('change', { bubbles: true }))
    byTestId('wms-transfer-stale-query').click()
    await settle()
    expect(fetchFn.mock.calls.some(([u]) => String(u).includes('olderThanHours=24'))).toBe(true)
    // 取消在途单
    byTestId('wms-transfer-row-cancel-55').click()
    await settle()
    // 确认框（如有）点确认
    const confirmBtn = [...document.body.querySelectorAll('button')].find((b) =>
      b.textContent?.includes('确定'),
    )
    confirmBtn?.click()
    await settle()
    expect(cancelled).toBe(true)
    expect(byTestId('wms-transfer-result').textContent).toContain('已取消')
    expect(document.body.querySelector('[data-testid="wms-transfer-row-cancel-55"]')).toBeNull()
    expect(document.body.querySelector('[data-testid="wms-transfer-row-complete-55"]')).toBeNull()
  })
})
