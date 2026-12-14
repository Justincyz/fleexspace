import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, MOCK_CUSTOMERS, resetApiConfig } from '@fleex/shared'
import HomeView from '../views/HomeView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 首页余额预警与 real 供数（D-50-01 修复 + 收尾腿，TC-WP07-023 页面腿）：
 * - mock：预警余额高于可下单金额时红标常驻 + 弹窗触发，确认后弹窗
 *   关闭、红标保留；阈值恢复（未触发）时两者皆无；
 * - real：逐币种余额/授信/可下单/预警阈值走契约 OMS v1.0.24
 *   /billing/balance-warning（账号定界）、库存卡走 /report/stock 新字段、
 *   异常计数走 exceptions 端点，不呈现演示数据；任一币种可下单低于
 *   预警余额即红标 + 弹窗（文案带币种与阈值原文）。
 */

afterEach(() => {
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
  const seed = MOCK_CUSTOMERS.find((c) => c.code === '5PAE001')
  if (seed) seed.warningBalance = '0.0000'
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

describe('OMS 首页余额预警 · mock 模式', () => {
  beforeEach(() => {
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
  })

  it('阈值触发：红标 + 弹窗明示阈值，确认后弹窗关闭、红标保留', async () => {
    const seed = MOCK_CUSTOMERS.find((c) => c.code === '5PAE001')!
    seed.warningBalance = '999999'
    await mountPage(HomeView)
    await settle()
    const banner = maybeTestId('oms-home-balance-warning')
    expect(banner).toBeTruthy()
    expect(banner?.textContent).toContain('999999')
    const dialog = maybeTestId('oms-home-balance-warning-dialog')
    expect(dialog).toBeTruthy()
    expect(dialog?.textContent).toContain('999999')
    maybeTestId('oms-home-balance-warning-confirm')?.click()
    await settle()
    const overlay = maybeTestId('oms-home-balance-warning-dialog')?.closest('.el-overlay')
    expect((overlay as HTMLElement | null)?.style.display).toBe('none')
    expect(maybeTestId('oms-home-balance-warning')).toBeTruthy()
  })

  it('未触发：红标与弹窗均不呈现', async () => {
    await mountPage(HomeView)
    await settle()
    expect(maybeTestId('oms-home-balance-warning')).toBeNull()
    expect(maybeTestId('oms-home-balance-warning-dialog')).toBeNull()
  })
})

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

describe('OMS 首页仪表盘 · real 模式', () => {
  beforeEach(() => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
    if (session.result) session.result.profile.customerId = 11
  })

  it('逐币种资产/库存卡/异常计数由契约端点供数，未触发无红标、无演示数据', async () => {
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/billing/balance-warning')) {
        return jsonResponse(
          ok([
            {
              currency: 'EUR',
              balance: 10,
              creditLimit: 0,
              orderableAmount: 10,
              warningBalance: null,
            },
            {
              currency: 'USD',
              balance: 123.45,
              creditLimit: 100,
              orderableAmount: 223.45,
              warningBalance: 50,
            },
          ]),
        )
      }
      if (url.includes('/api/oms/report/stock')) {
        return jsonResponse(
          ok({
            stockInWarehouse: 10,
            stockInTransit: 4,
            stockTotalOmsCaliber: 14,
            approvedProductCount: 6,
          }),
        )
      }
      if (url.includes('/api/oms/outbound-orders/exceptions')) {
        return jsonResponse(
          ok([
            {
              id: 1,
              docNo: 'EXC1',
              outboundOrderId: 7,
              type: 'ZIP',
              reason: 'r',
              status: 'OPEN',
              omsVisible: true,
              disposition: null,
              dispositionNote: null,
            },
            {
              id: 2,
              docNo: 'EXC2',
              outboundOrderId: 8,
              type: 'ZIP',
              reason: 'r',
              status: 'OPEN',
              omsVisible: true,
              disposition: null,
              dispositionNote: null,
            },
          ]),
        )
      }
      if (url.includes('/api/oms/announcements')) return jsonResponse(ok([]))
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    const wrapper = await mountPage(HomeView)
    await settle()
    const urls = fetchFn.mock.calls.map((c) => String(c[0]))
    expect(urls).toContain('http://api.test/api/oms/billing/balance-warning?account=musetest')
    expect(urls).toContain('http://api.test/api/oms/report/stock?account=musetest')
    expect(urls).toContain('http://api.test/api/oms/outbound-orders/exceptions?customerId=11')
    expect(wrapper.text()).toContain('123.4500 USD')
    expect(wrapper.text()).toContain('223.4500 USD')
    expect(wrapper.text()).toContain('10.0000 EUR')
    // 库存卡接 /report/stock 新字段（OMS 口径合计 = 在库含锁定 + 在途）
    expect(wrapper.text()).toContain('在库总数：14')
    expect(wrapper.text()).toContain('在途：4')
    expect(wrapper.text()).toContain('待处置异常：2 单')
    // 演示口径数值（mock 余额 12.6000 / 库存演示数）不得冒充 real 呈现
    expect(wrapper.text()).not.toContain('12.6000')
    // USD 可下单 223.45 ≥ 阈值 50、EUR 未配置：不触发
    expect(maybeTestId('oms-home-balance-warning')).toBeNull()
    expect(maybeTestId('oms-home-balance-warning-dialog')).toBeNull()
    expect(maybeTestId('oms-home-dashboard-error')).toBeNull()
  })

  it('real 触发：任一币种可下单低于预警余额即红标 + 弹窗，文案带币种与阈值原文', async () => {
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/billing/balance-warning')) {
        return jsonResponse(
          ok([
            {
              currency: 'EUR',
              balance: 10,
              creditLimit: 0,
              orderableAmount: 10,
              warningBalance: null,
            },
            {
              currency: 'USD',
              balance: 12.6,
              creditLimit: 0,
              orderableAmount: 12.6,
              warningBalance: 999999,
            },
          ]),
        )
      }
      if (url.includes('/api/oms/report/stock')) {
        return jsonResponse(
          ok({
            stockInWarehouse: 0,
            stockInTransit: 0,
            stockTotalOmsCaliber: 0,
            approvedProductCount: 0,
          }),
        )
      }
      if (url.includes('/api/oms/outbound-orders/exceptions')) return jsonResponse(ok([]))
      if (url.includes('/api/oms/announcements')) return jsonResponse(ok([]))
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(HomeView)
    await settle()
    const banner = maybeTestId('oms-home-balance-warning')
    expect(banner).toBeTruthy()
    expect(banner?.textContent).toContain('USD')
    expect(banner?.textContent).toContain('999999')
    expect(banner?.textContent).not.toContain('EUR')
    const dialog = maybeTestId('oms-home-balance-warning-dialog')
    expect(dialog).toBeTruthy()
    expect(dialog?.textContent).toContain('999999')
    maybeTestId('oms-home-balance-warning-confirm')?.click()
    await settle()
    const overlay = maybeTestId('oms-home-balance-warning-dialog')?.closest('.el-overlay')
    expect((overlay as HTMLElement | null)?.style.display).toBe('none')
    expect(maybeTestId('oms-home-balance-warning')).toBeTruthy()
    expect(maybeTestId('oms-home-dashboard-error')).toBeNull()
  })

  it('供数失败：错误原文落区，不回落演示数据', async () => {
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/announcements')) return jsonResponse(ok([]))
      return jsonResponse({ code: 'FORBIDDEN', message: '无权访问', data: null }, 403)
    })
    vi.stubGlobal('fetch', fetchFn)
    const wrapper = await mountPage(HomeView)
    await settle()
    expect(maybeTestId('oms-home-dashboard-error')?.textContent).toContain('无权访问')
    expect(wrapper.text()).not.toContain('12.6000')
  })
})
