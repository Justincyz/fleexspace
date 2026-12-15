import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InboundView from '../views/InboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 盘点 A25/B11 · OMS 入库预计到达服务端字段（契约 OMS v1.0.32，后端 §95）：
 * 此前预计到达只作本页会话内呈现（刷新即失）；本包建单下发
 * expectedArrivalDate、列表同源回读呈现，未申报呈现 —。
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

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('A25 OMS 预计到达 · real 列表同源回读', () => {
  beforeEach(() => {
    configureApi({
      mode: 'real',
      baseUrl: 'http://api.test',
      tenantId: '7',
      context: { customerId: 11, warehouseId: 21 },
    })
    seedSession({ account: 'musetest' })
    session.result!.menus = [
      { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
    ]
  })

  it('列表呈现服务端预计到达，未申报呈现 —', async () => {
    const item = (id: number, docNo: string, expectedArrivalDate: string | null) => ({
      id,
      docNo,
      customerId: 11,
      warehouseId: 21,
      arrivalType: 'CARTON',
      loadingType: null,
      trackingNo: `TRK-${id}`,
      stagingLocationId: null,
      expectedArrivalDate,
      status: 'SUBMITTED',
      hasAbnormal: false,
      blockedReason: null,
      createdAt: '2026-12-14T02:00:00',
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/warehouses') || url.includes('business-warehouses')) {
          return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓' }]))
        }
        if (url.includes('/api/oms/inbound-orders')) {
          return jsonResponse(
            ok({
              items: [item(5, 'IB2612140001', '2026-12-20'), item(6, 'IB2612140002', null)],
              total: 2,
              page: 0,
              size: 10,
            }),
          )
        }
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(InboundView)
    await settle()
    const table = wrapper.find('[data-testid="oms-inbound-table"]')
    expect(table.text()).toContain('IB2612140001')
    expect(table.text()).toContain('2026-12-20')
    const rows = table.findAll('tbody tr')
    const undeclared = rows.find((r) => r.text().includes('IB2612140002'))
    expect(undeclared?.text()).toContain('—')
  })
})
