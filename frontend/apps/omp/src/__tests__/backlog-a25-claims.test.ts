import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import GlobalOrdersView from '../views/GlobalOrdersView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 盘点 A25 · OMP 认领监管页（契约 OMP v1.0.38，后端 §95）：
 * mock 同语义筛选/详情；real 列表筛选分页参数下发 + 详情回读。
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
async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

const CLAIM_DTO = {
  id: 7,
  docNo: 'IC2612010RS',
  warehouseId: 21,
  trackingNo: 'MUSETEST-CLAIM-S1',
  operationType: 'DIRECT_CREATE',
  customerId: null,
  stagingLocationId: 99,
  remark: '无预报包裹，待认领留置',
  imageUrls: ['a.jpg', 'b.jpg'],
  expiryDate: '2026-12-30',
  status: 'PENDING_CLAIM',
  abnormalLocationId: null,
  expiredAt: null,
  convertedDocNo: null,
  createdAt: '2026-11-30T02:00:00',
}

describe('A25 OMP 认领监管页 · mock', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
  })
  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('列表呈现种子认领单，关键字筛选同语义，详情抽屉呈现落点与失效日期', async () => {
    const wrapper = await mountPage(GlobalOrdersView, { tab: 'claims' })
    expect(wrapper.find('[data-testid="omp-claims-table"]').text()).toContain('IC2612010RS')
    expect(wrapper.find('[data-testid="omp-claims-table"]').text()).toContain('待认领')

    await setInputValue('omp-claims-filter-keyword', 'claim-s2')
    byTestId('omp-claims-query').click()
    await settle()
    const tableText = wrapper.find('[data-testid="omp-claims-table"]').text()
    expect(tableText).toContain('IC2612050AB')
    expect(tableText).not.toContain('IC2612010RS')

    byTestId('omp-claims-reset').click()
    await settle()
    byTestId('omp-claims-row-view-IC2612010RS').click()
    await settle()
    const dialog = byTestId('omp-claims-detail-dialog')
    expect(dialog.textContent).toContain('MUSEKW01')
    expect(dialog.textContent).toContain('2026-12-30')
  })
})

describe('A25 OMP 认领监管页 · real', () => {
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('列表回读目录回填代码，详情按 id 回读', async () => {
    const calls: string[] = []
    const fetchFn = vi.fn(async (url: string) => {
      calls.push(url)
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
      }
      if (url.includes('/api/omp/warehouses')) {
        return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓' }]))
      }
      if (url.includes('/api/omp/claims/7')) return jsonResponse(ok(CLAIM_DTO))
      if (url.includes('/api/omp/claims')) {
        return jsonResponse(ok({ items: [CLAIM_DTO], total: 1, page: 0, size: 10 }))
      }
      return jsonResponse(ok(null))
    })
    configureApi({ mode: 'real', baseUrl: 'http://api.test' })
    vi.stubGlobal('fetch', fetchFn)
    seedSession({ profile: { account: 'omp-admin' } as never })

    const wrapper = await mountPage(GlobalOrdersView, { tab: 'claims' })
    await settle()
    expect(calls.some((u) => u.includes('/api/omp/claims?page=0&size=10'))).toBe(true)
    const tableText = wrapper.find('[data-testid="omp-claims-table"]').text()
    expect(tableText).toContain('IC2612010RS')
    expect(tableText).toContain('MUSEZIYING')
    expect(tableText).toContain('（未认领）')

    byTestId('omp-claims-row-view-IC2612010RS').click()
    await settle()
    expect(calls.some((u) => u.endsWith('/api/omp/claims/7'))).toBe(true)
    expect(byTestId('omp-claims-detail-dialog').textContent).toContain('库位ID:99')
  })
})
