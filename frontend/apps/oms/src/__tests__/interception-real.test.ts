import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundView from '../views/OutboundView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * OMS 发起截单 real 接线（backend §145 / 契约 OMS v1.0.39）：仓库处理中单
 * 「发起截单」走 POST /api/oms/outbound-orders/{id}/request-interception
 * （account 定归属），成功重载、失败落错误区原文（深挖十九轮禁用明示退役）。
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
function orderDto(overrides: Record<string, unknown>) {
  return {
    id: 10,
    tenantId: 7,
    docNo: 'OBS2612070002',
    customerId: 11,
    warehouseId: 21,
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    recipientName: 'John Smith',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1234 Main Street',
    recipientZip: '90210',
    addressType: 'RESIDENTIAL',
    currency: 'USD',
    omsStatus: 'WAREHOUSE_PROCESSING',
    wmsStatus: 'PENDING',
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: null,
    createdAt: '2026-12-07T01:00:00',
    ...overrides,
  }
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({ account: 'devcust' })
  session.result!.menus = [
    { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
  ]
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 发起截单 real 接线（backend §145）', () => {
  it('按钮启用，点击走 request-interception 端点并重载', async () => {
    let intercepted = false
    const calls: Array<{ url: string; method: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        calls.push({ url, method })
        if (url.includes('/selectable-products')) return jsonResponse(ok([]))
        if (url.includes('/request-interception')) {
          intercepted = true
          return jsonResponse(ok(orderDto({ interceptionStatus: 'REQUESTED' })))
        }
        if (url.includes('/api/oms/outbound-orders')) {
          return jsonResponse(
            ok([
              {
                order: orderDto({
                  interceptionStatus: intercepted ? 'REQUESTED' : 'NONE',
                }),
                waveCode: null,
              },
            ]),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OutboundView)
    await settle()
    const btn = byTestId('oms-outbound-row-interception-OBS2612070002') as HTMLButtonElement
    expect(btn.disabled).toBe(false)
    btn.click()
    await settle()
    expect(
      calls.some(
        (c) =>
          c.method === 'POST' &&
          c.url.includes('/api/oms/outbound-orders/10/request-interception') &&
          c.url.includes('account=devcust'),
      ),
    ).toBe(true)
  })
})
