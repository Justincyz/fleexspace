import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十四轮·前端：到仓认领台账分页 UI（§109 登记「首 50 条、
 * 翻页 UI 未建」销项）——real 服务端分页翻页重拉、空态明示。
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 80))
  await flushPromises()
}
const locations = [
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
]
const claim = (n: number) => ({
  id: 40 + n,
  docNo: `IC-PAGE-${n}`,
  warehouseId: 21,
  trackingNo: `TRK-${n}`,
  operationType: 'DIRECT_CREATE',
  customerId: null,
  stagingLocationId: 31,
  remark: null,
  imageUrls: [],
  expiryDate: '2027-01-21',
  status: 'PENDING_CLAIM',
  abnormalLocationId: null,
  expiredAt: null,
  convertedDocNo: null,
  createdAt: '2026-12-22T01:00:00Z',
})

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖十四轮 WMS 认领分页', { timeout: 30000 }, () => {
  it('real 台账分页：总数呈现、翻页按 page 重拉并换行', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([]))
        if (url.includes('/api/wms/claims?')) {
          const page = Number(new URL(url).searchParams.get('page') ?? '0')
          return jsonResponse(ok({ items: [claim(page + 1)], total: 120, page, size: 50 }))
        }
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    expect(wrapper.text()).toContain('IC-PAGE-1')
    const pager = document.body.querySelector<HTMLElement>(
      '[data-testid="wms-arrival-scan-claims-pagination"]',
    )
    expect(pager).not.toBeNull()
    expect(pager?.textContent).toContain('120')
    const next = pager?.querySelector<HTMLButtonElement>('.btn-next')
    expect(next).not.toBeNull()
    next?.click()
    await settle()
    expect(calls.some((u) => u.includes('/api/wms/claims?') && u.includes('page=1'))).toBe(true)
    expect(wrapper.text()).toContain('IC-PAGE-2')
    expect(wrapper.text()).not.toContain('IC-PAGE-1')
    wrapper.unmount()
  })

  it('real 台账空态明示暂无认领单', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([]))
        if (url.includes('/api/wms/claims?'))
          return jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 }))
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    expect(wrapper.text()).toContain('暂无认领单')
    wrapper.unmount()
  })
})
