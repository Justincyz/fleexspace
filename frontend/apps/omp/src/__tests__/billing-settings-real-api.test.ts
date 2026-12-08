import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import OpsView from '../views/OpsView.vue'
import PricingView from '../views/PricingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 计费设置面接线包 · OMP real 模式组件测试（契约 OMP v1.0.10，后端
 * backend/README §39）：以 stub fetch 在客户端边界断言——客户计费维护
 * （预警余额设/清、授信逐行维护）、方案仓租表（查询/404 明示/保存缺月
 * 报警）、计费设置读写、运维两触发（仓租日结/授信清零）结果呈现。
 * 真后端联合实跑由 QA 下一轮做。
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
  const input = byTestId(testId).querySelector('input') ?? byTestId(testId)
  ;(input as HTMLInputElement).value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

const calls: { url: string; method: string; body: unknown }[] = []
const state = {
  warningBalance: null as number | null,
  creditRows: [
    { id: 1, customerId: 11, currency: 'USD', limitAmount: 5000, expiryDate: '2027-06-30' },
  ] as {
    id: number
    customerId: number
    currency: string
    limitAmount: number
    expiryDate: string | null
  }[],
  rentConfigured: true,
  billingSettings: { id: 1, preChargeEnabled: false, preChargeCustomerIds: [] as number[] },
}

function customerDto(id: number, code: string) {
  return {
    id,
    code,
    name: code,
    company: code,
    country: 'CN',
    adminAccount: 'x',
    usableWarehouseIds: [21],
    productReviewExempt: false,
    status: 'ACTIVE',
    balances: {},
    creditLimit: 0,
    creditExpiry: null,
    warningBalance: state.warningBalance,
    orderLimitAmount: 0,
    frozenAmount: 0,
  }
}

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as unknown) : undefined
    calls.push({ url, method, body })
    if (url.includes('/warning-balance')) {
      state.warningBalance = (body as { warningBalance: number | null }).warningBalance
      return jsonResponse(ok(customerDto(11, '5PAE001')))
    }
    if (url.includes('/credit-limits')) {
      if (method === 'POST') {
        const payload = body as { currency: string; limitAmount: number; expiryDate: string | null }
        state.creditRows = [
          ...state.creditRows.filter((r) => r.currency !== payload.currency),
          { id: 9, customerId: 11, ...payload },
        ]
        return jsonResponse(ok(state.creditRows[state.creditRows.length - 1]))
      }
      return jsonResponse(ok(state.creditRows))
    }
    if (url.includes('/api/omp/customers')) {
      if (url.includes('page=')) {
        return jsonResponse(
          ok({ items: [customerDto(11, '5PAE001')], total: 1, page: 0, size: 20 }),
        )
      }
      return jsonResponse(ok([customerDto(11, '5PAE001'), customerDto(12, '5PAE002')]))
    }
    if (url.includes('/api/omp/pricing-plans/7/rent-tables')) {
      if (method === 'POST') {
        return jsonResponse(
          ok({
            table: { id: 5, planId: 7, inventoryType: 'PRODUCT', minBillableVolumeCbm: null },
            missingMonthWarnings: [
              '库龄档 1~45 天缺 3 月费率：该月仓租将按 0 计并在费用单标注原因（禁止静默 0，请补齐费率）',
            ],
          }),
        )
      }
      if (!state.rentConfigured) {
        const type = url.includes('inventoryType=BOX') ? 'BOX' : 'PRODUCT'
        return jsonResponse(
          {
            code: 'NOT_FOUND',
            message: `方案仓租表未配置: planId=7, inventoryType=${type}`,
            data: null,
          },
          404,
        )
      }
      return jsonResponse(
        ok({
          table: { id: 5, planId: 7, inventoryType: 'PRODUCT', minBillableVolumeCbm: null },
          tiers: [{ fromAgeDays: 1, toAgeDays: 45, monthlyRates: { '1': 1.5, '2': 1.5 } }],
        }),
      )
    }
    if (url.includes('/api/omp/pricing-plans')) {
      return jsonResponse(
        ok([
          {
            id: 7,
            code: 'QS26112100',
            name: 'MUSETEST总报价方案',
            type: 'RECEIVABLE',
            customerId: 11,
            warehouseId: 21,
            currency: 'USD',
            validFrom: '2026-11-21',
            validTo: '2026-12-31',
            status: 'APPROVED',
            fuelPct: null,
          },
        ]),
      )
    }
    if (url.includes('/api/omp/billing-settings/pre-charge')) {
      state.billingSettings = {
        id: 1,
        ...(body as { preChargeEnabled: boolean; preChargeCustomerIds: number[] }),
      }
      return jsonResponse(ok(state.billingSettings))
    }
    if (url.includes('/api/omp/billing-settings')) {
      return jsonResponse(ok(state.billingSettings))
    }
    if (url.includes('/api/omp/ops/rent-settlement/run')) {
      return jsonResponse(ok({ rentDate: '2026-12-06', createdCount: 3 }))
    }
    if (url.includes('/api/omp/ops/credit-expiry/run')) {
      return jsonResponse(ok({ clearedCount: 2 }))
    }
    if (url.includes('/api/omp/inbound-orders')) {
      return jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 }))
    }
    if (url.includes('/api/omp/warehouses')) return jsonResponse(ok([]))
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function seedOmpSession() {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    warehouses: [
      {
        code: 'MUSEZIYING',
        name: 'MUSETEST自营仓',
        timeZone: 'America/Los_Angeles',
        currency: 'USD',
      },
    ],
    customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
  })
}

beforeEach(() => {
  calls.length = 0
  state.warningBalance = null
  state.creditRows = [
    { id: 1, customerId: 11, currency: 'USD', limitAmount: 5000, expiryDate: '2027-06-30' },
  ]
  state.rentConfigured = true
  state.billingSettings = { id: 1, preChargeEnabled: false, preChargeCustomerIds: [] }
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedOmpSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 客户计费维护 real 模式（契约 v1.0.10）', () => {
  it('打开计费维护：授信矩阵回读、预警余额初始为未配置', async () => {
    stubFetch()
    const wrapper = await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('未配置')
    const creditCall = calls.find((c) => c.url.includes('/credit-limits') && c.method === 'GET')
    expect(creditCall?.url).toContain('/api/omp/customers/11/credit-limits')
    expect(wrapper.text()).toContain('USD')
    expect(wrapper.text()).toContain('2027-06-30')
  })

  it('预警余额保存下发数值、清除下发 null，状态随回执更新', async () => {
    stubFetch()
    await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    await setInputValue('omp-customer-billing-warning-input', '150')
    byTestId('omp-customer-billing-warning-save').click()
    await settle()
    const save = calls.find((c) => c.url.includes('/warning-balance'))
    expect(save?.body).toEqual({ warningBalance: 150 })
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('150')
    byTestId('omp-customer-billing-warning-clear').click()
    await settle()
    const clears = calls.filter((c) => c.url.includes('/warning-balance'))
    expect(clears[clears.length - 1]?.body).toEqual({ warningBalance: null })
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('未配置')
  })

  it('授信行保存：POST 请求体逐行口径，保存后重拉矩阵呈现新行', async () => {
    stubFetch()
    const wrapper = await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    await setInputValue('omp-customer-billing-credit-currency-input', 'EUR')
    await setInputValue('omp-customer-billing-credit-amount-input', '3000')
    byTestId('omp-customer-billing-credit-save').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/credit-limits') && c.method === 'POST')
    expect(post?.body).toEqual({ currency: 'EUR', limitAmount: 3000, expiryDate: null })
    expect(wrapper.text()).toContain('EUR')
    expect(wrapper.text()).toContain('USD')
  })
})

describe('OMP 仓租表与计费设置 real 模式（契约 v1.0.10）', () => {
  it('仓租表查询回读呈现档与费率；未配表 404 原文明示', async () => {
    stubFetch()
    const wrapper = await mountPage(PricingView, { tab: 'rent' })
    await settle()
    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(wrapper.find('[data-testid="omp-pricing-rent-table"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('1 ~ 45')
    state.rentConfigured = false
    byTestId('omp-pricing-rent-query').click()
    await settle()
    // 未配表：404 后端原文明示于 not-configured 区，不作空表呈现
    expect(byTestId('omp-pricing-rent-not-configured').textContent).toContain(
      '方案仓租表未配置: planId=7, inventoryType=PRODUCT',
    )
    expect(wrapper.find('[data-testid="omp-pricing-rent-table"]').exists()).toBe(false)
  })

  it('仓租表保存：请求体整表替换，缺月报警原文呈现', async () => {
    stubFetch()
    const wrapper = await mountPage(PricingView, { tab: 'rent' })
    await settle()
    byTestId('omp-pricing-rent-query').click()
    await settle()
    byTestId('omp-pricing-rent-save').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/rent-tables') && c.method === 'POST')
    expect(post?.body).toMatchObject({ inventoryType: 'PRODUCT' })
    expect(wrapper.text()).toContain('库龄档 1~45 天缺 3 月费率')
  })

  it('计费设置：回读默认关、保存下发开关与名单 ID 集', async () => {
    stubFetch()
    await mountPage(PricingView, { tab: 'settings' })
    await settle()
    expect(calls.some((c) => c.url.includes('/api/omp/billing-settings'))).toBe(true)
    byTestId('omp-pricing-settings-save').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/billing-settings/pre-charge'))
    expect(post?.body).toEqual({ preChargeEnabled: false, preChargeCustomerIds: [] })
  })
})

describe('OMP 运维触发 real 模式（契约 v1.0.10）', () => {
  it('仓租日结与授信清零：结果计数原文呈现', async () => {
    stubFetch()
    await mountPage(OpsView)
    byTestId('omp-ops-rent-run').click()
    await settle()
    expect(byTestId('omp-ops-rent-result').textContent).toContain('仓租日 2026-12-06')
    expect(byTestId('omp-ops-rent-result').textContent).toContain('3 单')
    byTestId('omp-ops-credit-expiry-run').click()
    await settle()
    expect(byTestId('omp-ops-credit-expiry-result').textContent).toContain('清零授信行 2 行')
  })
})
