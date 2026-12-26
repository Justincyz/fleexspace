import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OpsView from '../views/OpsView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖三十轮 · OMP 切片③：取消中入库清单逐页拉全+total 明示（不截断丢单）。 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
async function settle(ms = 80) {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
  await flushPromises()
}
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

beforeEach(() => {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '测试角色',
      accountType: 'operator',
      customerCode: '',
      customerName: '',
    } as never,
  })
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖三十 · OMP 取消中入库分页截断', { timeout: 60000 }, () => {
  it('total 60 > size 50：逐页拉全并明示共 60 单已加载 60 单', async () => {
    const pages: number[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = new URL(String(input))
        if (url.pathname === '/api/omp/customers')
          return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户' }]))
        if (url.pathname === '/api/omp/warehouses')
          return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓' }]))
        if (url.pathname === '/api/omp/inbound-orders') {
          const page = Number(url.searchParams.get('page') ?? 0)
          const size = Number(url.searchParams.get('size') ?? 50)
          pages.push(page)
          const items = Array.from({ length: Math.min(size, 60 - page * size) }, (_, i) => {
            const n = page * size + i + 1
            return {
              id: n,
              docNo: `IB-CANCEL-${n}`,
              customerId: 11,
              warehouseId: 21,
              arrivalType: 'PARCEL',
              loadingType: null,
              trackingNo: `TRK-${n}`,
              stagingLocationId: null,
              expectedArrivalDate: null,
              status: 'CANCELLING',
              hasAbnormal: false,
              blockedReason: null,
              createdAt: '2026-12-22T01:00:00Z',
            }
          })
          return jsonResponse(ok({ items, total: 60 }))
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(OpsView)
    await settle()
    expect(pages).toContain(1)
    expect(wrapper.text()).toContain('IB-CANCEL-60')
    expect(byTestId('omp-ops-cancel-total').textContent).toContain('60')
  })
})
