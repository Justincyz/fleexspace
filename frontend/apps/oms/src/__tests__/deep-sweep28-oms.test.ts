import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { configureApi, resetApiConfig } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import AccountAssetsView from '../views/AccountAssetsView.vue'
import LoginView from '../views/LoginView.vue'
import OmsBillsView from '../views/OmsBillsView.vue'
import OrderRulesView from '../views/OrderRulesView.vue'
import OutboundView from '../views/OutboundView.vue'
import ProductStockView from '../views/ProductStockView.vue'
import TransshipmentView from '../views/TransshipmentView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十八轮 OMS 切片红测：
 * 1 账单 real 接 bills/confirm；2 账户五格卡 real 接 balance/balance-warning/bills；
 * 3 出库 real 无可用渠道禁用+试算明示+国家重置；4 转运非法重量逐项拦截；
 * 5 订单规则 real 上下文缺失禁用；6 登录重入拦截；
 * 7 产品库存 loadError 成功清除 + 出库详情失败可重试。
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
function byTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}
function setInputValue(container: HTMLElement, value: string) {
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}
async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId)?.click()
  await settle()
  const matches = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).filter(
    (o) => o.textContent?.includes(optionText),
  )
  const item = matches[matches.length - 1]
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}
function realMode() {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
}

const BILL_DTO = {
  id: 501,
  docNo: 'BL-REAL-001',
  customerId: 11,
  warehouseId: 21,
  currency: 'USD',
  periodStart: '2026-12-01',
  periodEnd: '2026-12-15',
  totalAmount: 80,
  status: 'RECONCILING',
  writtenOffAmount: 30,
  generateDate: '2026-12-16',
  createdAt: '2026-12-16T00:00:00',
}

beforeEach(() => {
  seedSession({ account: 'musetest' })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十八 · 账单 real 接线', { timeout: 30000 }, () => {
  it('real 列表走 GET bills、确认走 POST confirm，不呈 mock 账单', async () => {
    realMode()
    const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      if (url.includes('/api/oms/billing/generic-fee-records')) return jsonResponse(ok([]))
      if (url.includes('/api/oms/billing/bills/501/confirm')) {
        return jsonResponse(ok({ ...BILL_DTO, status: 'RECONCILED' }))
      }
      if (url.includes('/api/oms/billing/bills')) return jsonResponse(ok([BILL_DTO]))
      throw new Error(`未预期的请求: ${url} ${init?.method}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OmsBillsView)
    await settle()
    expect(wrapper.text()).toContain('BL-REAL-001')
    expect(wrapper.text()).not.toContain('BL-JDT')
    const listCall = fetchMock.mock.calls.find(([url]) =>
      String(url).includes('/api/oms/billing/bills?'),
    )
    expect(String(listCall?.[0])).toContain('customerId=11')
    byTestId('oms-bill-row-confirm-BL-REAL-001')?.click()
    await settle()
    byTestId('oms-bill-confirm-dialog-confirm')?.click()
    await settle()
    const confirmCall = fetchMock.mock.calls.find(([url]) =>
      String(url).includes('/api/oms/billing/bills/501/confirm'),
    )
    expect(confirmCall).toBeTruthy()
    expect(String(confirmCall?.[0])).toContain('account=musetest')
    expect(confirmCall?.[1]?.method).toBe('POST')
    expect(wrapper.text()).toContain('已对账')
  })

  it('real 列表失败落错误区，不呈 mock 账单', async () => {
    realMode()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/billing/generic-fee-records')) return jsonResponse(ok([]))
        if (url.includes('/api/oms/billing/bills'))
          return jsonResponse({ code: 'INTERNAL', message: '账单服务不可用', data: null }, 500)
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(OmsBillsView)
    await settle()
    expect(byTestId('oms-bill-error')?.textContent).toContain('账单服务不可用')
    expect(wrapper.text()).not.toContain('BL-JDT')
  })
})

describe('深挖二十八 · 账户五格卡 real 接线', { timeout: 30000 }, () => {
  it('五格卡由 balance + balance-warning + bills 待核销供数，币种口径明示', async () => {
    realMode()
    const fetchMock = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/billing/balance-warning'))
        return jsonResponse(
          ok([
            {
              currency: 'USD',
              balance: 100,
              creditLimit: 50,
              orderableAmount: 150,
              warningBalance: 200,
            },
          ]),
        )
      if (url.includes('/api/oms/billing/balance')) return jsonResponse(ok(100))
      if (url.includes('/api/oms/billing/bills'))
        return jsonResponse(
          ok([
            { ...BILL_DTO, status: 'RECONCILED' },
            { ...BILL_DTO, id: 502, docNo: 'BL-REAL-002', status: 'RECONCILING' },
            { ...BILL_DTO, id: 503, docNo: 'BL-REAL-003', currency: 'EUR', status: 'RECONCILED' },
          ]),
        )
      if (url.includes('/api/oms/billing/flows'))
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 20 }))
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(AccountAssetsView)
    await settle()
    expect(byTestId('oms-account-balance')?.textContent).toContain('100.0000')
    expect(byTestId('oms-account-credit-limit')?.textContent).toContain('50.0000')
    expect(byTestId('oms-account-orderable')?.textContent).toContain('150.0000')
    expect(byTestId('oms-account-warning-balance')?.textContent).toContain('200.0000')
    // 待核销 = 已对账 USD 账单 80-30
    expect(byTestId('oms-account-pending-writeoff')?.textContent).toContain('50.0000')
    expect(byTestId('oms-account-currency-note')?.textContent).toContain('币种')
    const urls = fetchMock.mock.calls.map(([u]) => String(u))
    expect(urls.some((u) => u.includes('/api/oms/billing/balance?') && u.includes('customerId=11'))).toBe(true)
    expect(urls.some((u) => u.includes('/api/oms/billing/balance-warning?account=musetest'))).toBe(true)
  })

  it('real customerId 缺失明示错误，不回落 mock 卡与 mock 流水', async () => {
    realMode()
    session.result!.profile.customerId = undefined
    session.result!.customers = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/billing/balance-warning')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(AccountAssetsView)
    await settle()
    expect(byTestId('oms-account-cards-error')?.textContent).toContain('customerId')
    expect(byTestId('oms-account-flows-error')?.textContent).toContain('customerId')
    expect(wrapper.text()).not.toContain('12.6000')
    expect(wrapper.text()).not.toContain('25.1000')
  })
})

describe('深挖二十八 · 出库新建 real 渠道/试算/重置', { timeout: 30000 }, () => {
  it('real 当前仓无可用渠道：禁用提交+明示，试算明示本地未接通，国家重置', async () => {
    realMode()
    session.result!.menus = [
      { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
    ]
    session.result!.warehouses = [
      { id: 99, code: 'OTHERWH', name: '其他仓', timeZone: 'UTC', currency: 'USD' },
    ] as never
    session.currentWarehouseCode = 'OTHERWH'
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/outbound-orders/selectable-products'))
          return jsonResponse(ok([]))
        if (url.includes('/api/oms/outbound-orders')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(OutboundView)
    await settle()
    byTestId('oms-outbound-create')?.click()
    await settle()
    expect(byTestId('oms-outbound-channel-real-note')?.textContent).toContain('无可用')
    const confirm = byTestId('oms-outbound-dialog-confirm') as HTMLButtonElement
    expect(confirm.disabled || confirm.classList.contains('is-disabled')).toBe(true)
    expect(byTestId('oms-outbound-trial-real-note')?.textContent).toContain('本地试算')
    expect(wrapper.text()).not.toContain('与实扣同源')
    // 国家重置：改 DE → 取消（脏确认）→ 重开回 US
    setInputValue(byTestId('oms-outbound-recipient-country-input')!, 'DE')
    await settle()
    byTestId('oms-outbound-dialog-cancel')?.click()
    await settle()
    byTestId('oms-outbound-create-dirty-close-dialog-confirm')?.click()
    await settle()
    byTestId('oms-outbound-create')?.click()
    await settle()
    const country = byTestId('oms-outbound-recipient-country-input') as HTMLInputElement
    expect(country.value).toBe('US')
  })
})

describe('深挖二十八 · 转运非法重量 / 订单规则上下文 / 登录重入', { timeout: 30000 }, () => {
  it('转运逐箱重量含非法 token 逐项报错拦截，不静默丢弃建单', async () => {
    const wrapper = await mountPage(TransshipmentView)
    byTestId('oms-transshipment-create')?.click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInputValue(byTestId('oms-transshipment-create-line-weights-0')!, '2.5, abc, -1')
    await pickSelectOption('oms-transshipment-create-destination-select', 'OTHER 其他')
    byTestId('oms-transshipment-create-confirm')?.click()
    await settle()
    const err = byTestId('oms-transshipment-create-error')?.textContent ?? ''
    expect(err).toContain('abc')
    expect(err).toContain('-1')
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).not.toContain('待收货')
  })

  it('订单规则 real 上下文缺失禁用动作，不回落硬编码 customerId', async () => {
    realMode()
    session.result!.profile.customerId = undefined
    session.result!.customers = []
    const fetchMock = vi.fn(async () => jsonResponse(ok([])))
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(OrderRulesView)
    await settle()
    expect(byTestId('oms-order-rules-load-error')?.textContent).toContain('customerId')
    for (const id of ['oms-order-rules-create', 'oms-order-rules-apply-due']) {
      const btn = byTestId(id) as HTMLButtonElement
      expect(btn.disabled || btn.classList.contains('is-disabled')).toBe(true)
    }
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('登录 submit 入口 loading 重入拦截：连发两次只发一次请求', async () => {
    realMode()
    let loginCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (String(input).includes('/api/oms/auth/login')) {
          loginCalls += 1
          return new Promise<Response>(() => {})
        }
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/login', component: LoginView },
        { path: '/home', component: { template: '<div/>' } },
      ],
    })
    const wrapper = mount(LoginView, {
      global: { plugins: [[ElementPlus, elementPlusOptions], router] },
      attachTo: document.body,
    })
    await router.push('/login')
    await router.isReady()
    await settle()
    await wrapper.find('[data-testid="oms-login-username-input"]').setValue('musetest')
    await wrapper.find('[data-testid="oms-login-password-input"]').setValue('whatever1')
    const form = wrapper.find('form')
    await form.trigger('submit')
    await form.trigger('submit')
    await settle()
    expect(loginCalls).toBe(1)
  })
})

describe('深挖二十八 · loadError 清除与详情重试', { timeout: 30000 }, () => {
  it('产品库存：全量行先失败后切仓成功，错误区清除', async () => {
    realMode()
    session.result!.warehouses = [
      { id: 21, code: 'MUSEZIYING', name: '自营仓', timeZone: 'UTC', currency: 'USD' },
      { id: 22, code: 'OTHERWH', name: '其他仓', timeZone: 'UTC', currency: 'USD' },
    ] as never
    let rowsCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/report/stock/products')) {
          rowsCalls += 1
          if (rowsCalls === 1)
            return jsonResponse({ code: 'INTERNAL', message: '库存行不可用', data: null }, 500)
          return jsonResponse(ok([]))
        }
        if (url.includes('/api/oms/report/stock'))
          return jsonResponse(
            ok({
              stockInWarehouse: 1,
              stockInTransit: 0,
              stockTotalOmsCaliber: 1,
              approvedProductCount: 1,
            }),
          )
        if (url.includes('/api/oms/outbound-orders/selectable-products'))
          return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(ProductStockView)
    await settle()
    expect(byTestId('oms-product-stock-error')?.textContent).toContain('库存行不可用')
    await pickSelectOption('oms-product-stock-warehouse-select', 'OTHERWH')
    await settle()
    expect(byTestId('oms-product-stock-error')).toBeNull()
  })

  it('出库详情失败可重试：重试成功后错误区清除', async () => {
    realMode()
    session.result!.menus = [
      { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
    ]
    const order = {
      id: 9,
      tenantId: 7,
      docNo: 'OBS2612070001',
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
      omsStatus: 'PENDING_SUBMIT',
      wmsStatus: 'NOT_SYNCED',
      interceptionStatus: 'NONE',
      reviewed: false,
      actualWeightKg: null,
      labelFileRef: null,
      waveId: null,
      createdAt: '2026-12-07T01:00:00',
    }
    let detailCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/outbound-orders/selectable-products'))
          return jsonResponse(ok([]))
        if (url.includes('/api/oms/outbound-orders/9')) {
          detailCalls += 1
          if (detailCalls === 1)
            return jsonResponse({ code: 'FORBIDDEN', message: '详情暂不可用', data: null }, 403)
          return jsonResponse(ok({ order, waveCode: null, lines: [], parcels: [], exceptions: [] }))
        }
        if (url.includes('/api/oms/outbound-orders'))
          return jsonResponse(ok([{ order, waveCode: null }]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(OutboundView)
    await settle()
    const rows = wrapper.findAll('.el-table__row')
    await rows[0]!.trigger('click')
    await settle()
    expect(byTestId('oms-outbound-detail-error')?.textContent).toContain('详情暂不可用')
    byTestId('oms-outbound-detail-retry')?.click()
    await settle()
    expect(detailCalls).toBe(2)
    expect(byTestId('oms-outbound-detail-error')).toBeNull()
  })
})
