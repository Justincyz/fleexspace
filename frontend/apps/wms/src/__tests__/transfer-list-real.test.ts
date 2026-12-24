import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import TransferView from '../views/TransferView.vue'
import InterceptionView from '../views/InterceptionView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 移库列表 + 截单 CANCELLED 呈现（backend §142 / 契约 WMS v1.0.29）：
 * 移库页台账改走 GET /inventory/transfers 按仓列表（在途单找回完成、
 * 状态筛选走服务端 status 查询）；截单已处置表呈现终态中文，
 * CANCELLED 显示「已取消（异常处置收口）」不回落待处理队列。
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
  {
    id: 102,
    code: 'DEVWH01-KW02',
    zoneId: 2,
    zoneCode: 'A02',
    zoneType: 'DEFECTIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
]
const IN_TRANSIT = {
  id: 55,
  fromInventoryId: 501,
  toLocationId: 102,
  customerId: 11,
  warehouseId: 21,
  productId: 31,
  batchNo: '2026-12-04',
  expiryDate: null,
  fromQuality: 'POSITIVE',
  toQuality: 'DEFECTIVE',
  qty: 3,
  status: 'IN_TRANSIT',
  docNo: 'TR-55',
}
const DONE = { ...IN_TRANSIT, id: 54, qty: 2, status: 'COMPLETED', docNo: 'TR-54' }

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('移库列表接线（backend §142）', { timeout: 30000 }, () => {
  it('台账走按仓列表：在途/已完成呈现、在途行可找回完成', async () => {
    let completed = false
    const fetchFn = vi.fn(async (input: string, _init?: RequestInit) => {
      const url = String(input)
      if (url.includes('/api/wms/customers'))
        return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
      if (url.includes('/api/wms/products'))
        return jsonResponse(ok([{ id: 31, sku: 'DEV-SKU-001' }]))
      if (url.includes('/api/wms/locations')) return jsonResponse(ok(LOCATIONS))
      if (url.includes('/inventory/location-stock'))
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
      if (url.endsWith('/inventory/transfers/55/complete')) {
        completed = true
        return jsonResponse(ok({ ...IN_TRANSIT, status: 'COMPLETED' }))
      }
      if (url.includes('/inventory/transfers')) {
        return jsonResponse(
          ok(completed ? [{ ...IN_TRANSIT, status: 'COMPLETED' }, DONE] : [IN_TRANSIT, DONE]),
        )
      }
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(TransferView)
    await settle()
    const table = byTestId('wms-transfer-orders-table')
    expect(table.textContent).toContain('TR-55')
    expect(table.textContent).toContain('在途')
    expect(table.textContent).toContain('TR-54')
    expect(table.textContent).toContain('已完成')
    expect(
      fetchFn.mock.calls.some(
        ([u, i]) =>
          String(u).includes('/api/wms/inventory/transfers?warehouseId=') &&
          (!i?.method || i.method === 'GET'),
      ),
    ).toBe(true)
    byTestId('wms-transfer-row-complete-55').click()
    await settle()
    expect(completed).toBe(true)
    expect(byTestId('wms-transfer-result').textContent).toContain('移库完成')
  })

  it('截单已处置表呈现 CANCELLED 终态中文', async () => {
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/interceptions/queue')) {
        return jsonResponse(
          ok([
            {
              id: 91,
              docNo: 'ICPT-CXL',
              outboundOrderId: 71,
              customerId: 11,
              warehouseId: 21,
              stage: 'IN_WAVE',
              status: 'CANCELLED',
              completionMode: null,
              rejectReason: null,
              returnToStockDocNo: null,
              createdAt: '2026-12-23T10:00:00',
            },
          ]),
        )
      }
      if (url.includes('/outbound-orders')) return jsonResponse(ok([]))
      if (url.includes('/customers'))
        return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
      if (url.includes('/locations')) return jsonResponse(ok(LOCATIONS))
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(InterceptionView)
    await settle()
    const disposed = byTestId('wms-interception-disposed-table')
    expect(disposed.textContent).toContain('已取消（异常处置收口）')
    expect(byTestId('wms-interception-table').textContent).not.toContain('ICPT-CXL')
  })
})
