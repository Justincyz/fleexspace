import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CostReconcileView from '../views/CostReconcileView.vue'
import RolesView from '../views/RolesView.vue'
import TrialView from '../views/TrialView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * mock-only 页接线（§102 登记六页）：real 不再呈演示数据——
 * 成本对账走费用单列表、角色走候选列表+新建、试算走 trial 端点、
 * 运费设置附加费走物流费回读、无列表面页签明示登记。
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

describe('OMP mock-only 页 real 接线', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
    configureApi({ mode: 'real' })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('成本对账 real：客户目录+费用单回读，未计成本明示', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        let data: unknown = []
        if (url.includes('/api/omp/customers'))
          data = [{ id: 11, code: '5PAE001', name: '客户甲' }]
        else if (url.includes('/api/omp/fee-documents'))
          data = [
            {
              id: 9,
              docNo: 'FD-REAL-9',
              sourceType: 'OUTBOUND',
              sourceDocNo: 'OB-9',
              customerId: 11,
              warehouseId: 21,
              totalAmount: 12.5,
              status: 'BILLED',
              businessDate: '2026-12-20',
              costStatus: 'NOT_CALCULATED',
              costTotalAmount: null,
              costNote: null,
              currency: 'USD',
              lines: [
                { side: 'RECEIVABLE', feeItemId: 1, feeItemName: '操作费', qty: 1, unitPrice: 12.5, amount: 12.5, calcTrace: null },
              ],
            },
          ]
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(CostReconcileView)
    await settle()
    expect(calls.some((u) => u.includes('/api/omp/fee-documents?customerId=11'))).toBe(true)
    expect(wrapper.text()).toContain('FD-REAL-9')
    expect(wrapper.text()).toContain('未计成本')
    wrapper.unmount()
  })

  it('角色 real：候选列表回读（权限集不出面明示），新建走 POST', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    let roles = [{ id: 3, name: '真实仓管' }]
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        let data: unknown = roles
        if (url.endsWith('/api/omp/roles') && method === 'POST') {
          const body = JSON.parse(init?.body as string)
          data = { id: 4, name: body.name }
          roles = [...roles, data as (typeof roles)[0]]
        }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(RolesView)
    await settle()
    expect(wrapper.text()).toContain('真实仓管')
    expect(wrapper.find('[data-testid="omp-roles-real-note"]').exists()).toBe(true)
    const nameBox = wrapper.find('[data-testid="omp-roles-create-name"]')
    expect(nameBox.exists()).toBe(true)
    await nameBox.setValue('夜班角色')
    await wrapper.find('[data-testid="omp-roles-create"]').trigger('click')
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/api/omp/roles'))).toBe(true)
    expect(wrapper.text()).toContain('夜班角色')
    wrapper.unmount()
  })

  it('试算 real：提交走 POST /freight/trial 并呈现构成', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        let data: unknown = []
        if (url.includes('/api/omp/customers'))
          data = [{ id: 11, code: '5PAE001', name: '客户甲' }]
        else if (url.endsWith('/api/omp/freight/freights'))
          data = [{ id: 5, name: 'USPS线', channelCode: 'USPS', method: 'BAND_TOTAL', unitSystem: 'KG', sourceTemplateId: null, sourceZoneSchemeId: null }]
        else if (url.endsWith('/api/omp/freight/trial'))
          data = {
            freightTotal: 8.5,
            operationFeeTotal: 2,
            total: 10.5,
            lines: [{ label: '运费', amount: 8.5, note: 'Z2' }],
            warnings: [],
            trace: 'zone=Z2',
          }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(TrialView)
    await settle()
    await wrapper.find('[data-testid="omp-trial-submit"]').trigger('click')
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/api/omp/freight/trial'))
    expect(post).toBeTruthy()
    expect(JSON.parse(post?.body ?? '{}')).toMatchObject({
      customerId: 11,
      warehouseId: 21,
      channelCode: 'USPS',
    })
    expect(wrapper.text()).toContain('10.50')
    wrapper.unmount()
  })

  it('运费设置 real：附加费按物流费回读，无列表面页签明示登记不呈演示', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        let data: unknown = []
        if (url.endsWith('/api/omp/freight/freights'))
          data = [{ id: 5, name: 'USPS线', channelCode: 'USPS', method: 'BAND_TOTAL', unitSystem: 'KG', sourceTemplateId: null, sourceZoneSchemeId: null }]
        else if (url.endsWith('/freights/5/surcharges'))
          data = [
            {
              surcharge: { id: 7, freightId: 5, name: '偏远附加费', category: 'GENERAL', calcType: 'FIXED', amount: 3.5, ratePct: null, minBillingWeight: null, enabled: true },
              windows: [],
              provinceRates: [],
            },
          ]
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(FreightSetupView, { tab: 'surcharges' })
    await settle()
    expect(wrapper.text()).toContain('偏远附加费')
    expect(wrapper.find('[data-testid="omp-freight-setup-real-note"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
