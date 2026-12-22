import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 剩余契约面前端接线（backend §136）：运费设置 real 模板段表/燃油
 * 费率段回读呈现，附加费编辑保存走 POST /surcharges/{id} 原地更新
 * （全字段保留、窗口/省州子行全量替换），不再拒绝保存。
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

const surchargeView = {
  surcharge: {
    id: 42,
    freightId: 5,
    name: '住宅附加费',
    category: 'GENERAL',
    calcType: 'FIXED',
    amount: 5.5,
    ratePct: null,
    pctBase: null,
    conditionType: 'ADDRESS_TYPE',
    residentialAmount: 5.5,
    commercialAmount: 0,
    calcFuel: true,
    mutexGroup: 'ADDR',
    mutexSeq: 1,
    mutexMode: 'MAX_AMOUNT',
    rateSource: 'FIXED',
    rateTableId: null,
    discountFactor: null,
    minBillingWeight: 10,
    sortOrder: 3,
    enabled: true,
  },
  windows: [{ fromDate: '2026-11-01', toDate: '2026-12-31' }],
  provinceRates: [{ province: 'CA', ratePct: 2.5 }],
}

describe('OMP 剩余契约面 real 接线', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
    configureApi({ mode: 'real' })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('模板段表与燃油费率段 real 回读呈现', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        let data: unknown = []
        if (url.endsWith('/freight/fuel-rate-tables'))
          data = [{ id: 1, name: '真实燃油表', sourceCode: 'DHL' }]
        else if (url.endsWith('/freight/fuel-rate-tables/1/rows'))
          data = [
            { id: 1, tableId: 1, periodFrom: '2026-11-01', periodTo: '2026-11-30', ratePct: 35 },
          ]
        else if (url.endsWith('/freight/templates'))
          data = [
            {
              id: 9,
              name: '真实运费模板',
              method: 'BAND_TOTAL',
              unitSystem: 'KG',
              divisor: 5000,
              zoneSchemeId: 7,
            },
          ]
        else if (url.endsWith('/freight/templates/9/bands'))
          data = {
            Z2: [
              {
                id: 1,
                ownerType: 'TEMPLATE',
                ownerId: 9,
                zoneCode: 'Z2',
                endWeight: 0.5,
                price: 4.1745,
              },
            ],
          }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(FreightSetupView)
    await settle()
    expect(calls.some((u) => u.endsWith('/freight/templates/9/bands'))).toBe(true)
    expect(calls.some((u) => u.endsWith('/freight/fuel-rate-tables/1/rows'))).toBe(true)
    expect(wrapper.text()).toContain('2026-11-01 ~ 2026-11-30：35%')
    expect(wrapper.text()).not.toContain('无回读面')
    wrapper.unmount()

    const tpl = await mountPage(FreightSetupView, { tab: 'templates' })
    await settle()
    expect(tpl.text()).toContain('Z2')
    expect(tpl.text()).toContain('0.5 kg')
    tpl.unmount()
  })

  it('附加费编辑保存走按 id 原地更新且全字段保留', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        let data: unknown = []
        if (url.endsWith('/freight/freights'))
          data = [
            {
              id: 5,
              name: '真实物流费',
              channelCode: 'DHL',
              method: 'BAND_TOTAL',
              unitSystem: 'KG',
              sourceTemplateId: null,
              sourceZoneSchemeId: null,
            },
          ]
        else if (url.endsWith('/freight/freights/5/surcharges')) data = [surchargeView]
        else if (url.endsWith('/freight/surcharges/42') && method === 'GET') data = surchargeView
        else if (url.endsWith('/freight/surcharges/42') && method === 'POST') data = { id: 42 }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(FreightSetupView, { tab: 'surcharges' })
    await settle()
    await wrapper.find('[data-testid="omp-freight-setup-surcharge-row-edit-42"]').trigger('click')
    await settle()
    expect(calls.some((c) => c.method === 'GET' && c.url.endsWith('/freight/surcharges/42'))).toBe(
      true,
    )
    const input = wrapper.find('[data-testid="omp-freight-setup-surcharge-min-weight-input"] input')
    await input.setValue('40')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-dialog-confirm"]')
      .trigger('click')
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/freight/surcharges/42'))
    expect(post).toBeTruthy()
    const body = JSON.parse(post?.body ?? '{}')
    expect(body.freightId).toBe(5)
    expect(body.name).toBe('住宅附加费')
    expect(body.calcFuel).toBe(true)
    expect(body.mutexGroup).toBe('ADDR')
    expect(Number(body.minBillingWeight)).toBe(40)
    expect(body.windows).toEqual([{ fromDate: '2026-11-01', toDate: '2026-12-31' }])
    expect(body.provinceRates).toEqual([{ province: 'CA', ratePct: 2.5 }])
    wrapper.unmount()
  })
})
