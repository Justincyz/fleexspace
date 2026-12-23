import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十三轮·前端：附加费编辑全字段（§105 登记「仍只编辑携带
 * 最低计费重」销项）——real 表单改名/金额/启停/窗口后原地更新
 * 全量下发；mock 同语义改名/金额落表。
 */
function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 350))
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

describe('OMP 附加费编辑全字段', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('real：改名/金额/停用后保存全量下发', async () => {
    configureApi({ mode: 'real' })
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
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-name-input"]')
      .setValue('住宅附加费（改）')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-amount-input"] input')
      .setValue('6.25')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-enabled-switch"]')
      .trigger('click')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-dialog-confirm"]')
      .trigger('click')
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/freight/surcharges/42'))
    expect(post).toBeTruthy()
    const body = JSON.parse(post?.body ?? '{}')
    expect(body.name).toBe('住宅附加费（改）')
    expect(Number(body.amount)).toBe(6.25)
    expect(body.enabled).toBe(false)
    expect(body.category).toBe('GENERAL')
    expect(body.conditionType).toBe('ADDRESS_TYPE')
    expect(Number(body.residentialAmount)).toBe(5.5)
    expect(body.windows).toEqual([{ fromDate: '2026-11-01', toDate: '2026-12-31' }])
    wrapper.unmount()
  })

  it('mock：改名/金额保存落表呈现', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'surcharges' })
    await settle()
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-row-edit-sur-gofo-area"]')
      .trigger('click')
    await settle()
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-name-input"]')
      .setValue('派件区域附加费（改）')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-amount-input"] input')
      .setValue('0.75')
    await wrapper
      .find('[data-testid="omp-freight-setup-surcharge-dialog-confirm"]')
      .trigger('click')
    await settle()
    expect(wrapper.text()).toContain('派件区域附加费（改）')
    expect(wrapper.text()).toContain('0.75')
    wrapper.unmount()
  })
})
