import { describe, expect, it, vi } from 'vitest'
import { getApiClient, requestOmsInterception, updateOmpCustomer } from '../index'

/**
 * 客户编辑/OMS 截单接线（backend §145 / 契约 OMP v1.0.56、OMS v1.0.39）：
 * 客户资料更新 POST /api/omp/customers/{id}（null 维不改、空串清除可空维）；
 * OMS 发起截单 POST /api/oms/outbound-orders/{id}/request-interception
 * （account 定归属、reason 可选）。
 */
describe('客户编辑与 OMS 截单（backend §145）', () => {
  it('客户更新逐字路径与体（含空串清除与联系方式）', async () => {
    const calls: Array<{ method: string; url: string; body: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({
          method: init?.method ?? 'GET',
          url: String(url),
          body: String(init?.body ?? ''),
        })
        return new Response(JSON.stringify({ code: '0', message: 'ok', data: {} }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    try {
      await updateOmpCustomer(getApiClient(), 11, {
        name: '客户一改',
        company: '',
        country: 'US',
        productReviewExempt: true,
        usableWarehouseIds: [21, 22],
        contactEmail: 'a@example.com',
        contactPhone: '',
      })
      expect(calls).toHaveLength(1)
      expect(calls[0].method).toBe('POST')
      expect(calls[0].url).toBe('/api/omp/customers/11')
      expect(JSON.parse(calls[0].body)).toEqual({
        name: '客户一改',
        company: '',
        country: 'US',
        productReviewExempt: true,
        usableWarehouseIds: [21, 22],
        contactEmail: 'a@example.com',
        contactPhone: '',
      })
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('OMS 截单逐字路径：account 必带、reason 可选', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        return new Response(JSON.stringify({ code: '0', message: 'ok', data: {} }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    try {
      const client = getApiClient()
      await requestOmsInterception(client, 'admin01', 10)
      await requestOmsInterception(client, 'admin01', 10, '客户要求拦截')
      expect(calls[0]).toBe('POST /api/oms/outbound-orders/10/request-interception?account=admin01')
      expect(calls[1]).toContain('/api/oms/outbound-orders/10/request-interception?')
      expect(calls[1]).toContain('account=admin01')
      expect(decodeURIComponent(calls[1])).toContain('reason=客户要求拦截')
    } finally {
      vi.unstubAllGlobals()
    }
  })
})
