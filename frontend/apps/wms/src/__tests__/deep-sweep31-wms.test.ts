import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig } from '@fleex/shared'
import MasterDataView from '../views/MasterDataView.vue'
import NewProductView from '../views/NewProductView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖三十一轮 WMS：Promise.all 分面（目录失败不灭另一面） */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })

beforeEach(() => {
  seedSession({ account: 'wms.picker' })
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖三十一轮 WMS 分面', () => {
  it('基础数据：产品目录失败，库位面照常呈现+错误明示', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations'))
          return jsonResponse(
            ok([
              {
                id: 31,
                code: 'REAL-A01',
                zoneId: 3,
                zoneCode: 'REAL-ZONE',
                zoneType: 'POSITIVE',
                warehouseId: 21,
                enabled: true,
                systemVirtual: false,
              },
            ]),
          )
        if (url.includes('/api/wms/products'))
          return jsonResponse({ code: 'INTERNAL', message: '产品目录挂了', data: null }, 500)
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(MasterDataView, { tab: 'locations' })
    await vi.waitFor(() => expect(wrapper.text()).toContain('REAL-A01'))
    expect(wrapper.text()).toContain('基础数据加载失败')
    expect(wrapper.text()).toContain('产品目录挂了')
  })

  it('新品：客户目录失败，主队列照常呈现', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/new-products/pending'))
          return jsonResponse(
            ok([
              {
                id: 5,
                customerId: 11,
                sku: 'NEW-REAL-1',
                barcode: 'BC-NEW',
                name: '真实新品',
                lengthCm: 10,
                widthCm: 8,
                heightCm: 5,
                weightKg: 0.5,
                declaredPrice: 1,
                origin: 'CN',
                type: 'NORMAL',
                status: 'APPROVED',
                kind: 'NORMAL',
                retired: false,
                newPending: true,
                reviewReason: null,
              },
            ]),
          )
        if (url.includes('/api/wms/customers'))
          return jsonResponse({ code: 'INTERNAL', message: '客户目录挂了', data: null }, 500)
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(NewProductView)
    await vi.waitFor(() => expect(wrapper.text()).toContain('NEW-REAL-1'))
    expect(wrapper.text()).toContain('客户目录挂了')
  })
})
