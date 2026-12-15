import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import HomeView from '../views/HomeView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 首页统计卡 data-testid（B10 收尾补标，QA 第 51 轮 §3 登记）：
 * 资产/库存/异常三卡与库存关键行（在库总数/在途/可用 SKU/口径注）+
 * 异常计数均有稳定 testid，供 QA 转 TC-WP10-004/006/007 页面腿时
 * 只用 testid 定位断言口径呈现。mock/real 双模式同名同义；
 * real 可用 SKU 无数据源不呈现（§56 登记），对应行 testid 不出现。
 */

afterEach(() => {
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function setHomeRange(start: string, end: string) {
  const picker = byTestId('oms-home-range-picker')?.querySelector<HTMLElement>(
    '.el-date-editor--daterange',
  )
  if (!picker) throw new Error('未找到首页区间选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  for (const [input, value] of [
    [inputs[0], start],
    [inputs[1], end],
  ] as const) {
    ;(input as HTMLInputElement).value = value
    input.dispatchEvent(new Event('input', { bubbles: true }))
  }
  ;(inputs[1] as HTMLInputElement).dispatchEvent(
    new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }),
  )
  await settle()
}

async function pickFeeCaliber(optionText: string) {
  const select = byTestId('oms-home-range-fee-caliber-select')
  if (!select) throw new Error('未找到费用口径选择器')
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`费用口径未出现选项：${optionText}`)
  item.click()
  await settle()
}

describe('OMS 首页统计卡 testid · mock 模式', () => {
  beforeEach(() => {
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
  })

  it('三卡与库存关键行可按 testid 定位，口径文案随行呈现', async () => {
    await mountPage(HomeView)
    await settle()
    expect(byTestId('oms-home-asset-card')?.textContent).toContain('12.6000')
    const stockCard = byTestId('oms-home-stock-card')
    expect(stockCard?.textContent).toContain('库存概览（OMS 口径）')
    // 在库总数 = 在库 9 + 在途（OMS 口径，TC-WP10-007）
    expect(byTestId('oms-home-stock-total')?.textContent).toContain('在库总数：')
    expect(byTestId('oms-home-stock-total')?.textContent).toContain('OMS 口径 = 在库 9 + 在途')
    expect(byTestId('oms-home-stock-in-transit')?.textContent).toContain('在途：')
    // 可用 SKU = 在册已审核产品数含系统产品（TC-WP10-004）
    expect(byTestId('oms-home-stock-available-sku')?.textContent).toContain('可用 SKU：5')
    expect(byTestId('oms-home-stock-available-sku')?.textContent).toContain('含系统自动生成产品')
    expect(byTestId('oms-home-stock-caliber-note')?.textContent).toContain('OMS 在库总数含在途')
    expect(byTestId('oms-home-exceptions-card')?.textContent).toContain('异常订单')
    expect(byTestId('oms-home-exceptions-count')?.textContent).toContain('待处置异常：1 单')
  })

  it('区间卡本客户自定义单量与逐币种费用，已结算可切换', async () => {
    await mountPage(HomeView)
    await settle()
    await setHomeRange('2026-12-03', '2026-12-06')
    byTestId('oms-home-range-query')?.click()
    await settle()
    expect(byTestId('oms-home-range-inbound-count')?.textContent).toContain('入库单量：3')
    expect(byTestId('oms-home-range-outbound-count')?.textContent).toContain('出库单量：11')
    await setHomeRange('2026-11-21', '2026-11-25')
    byTestId('oms-home-range-query')?.click()
    await settle()
    expect(byTestId('oms-home-range-fee-USD')?.textContent).toContain('67.3500 USD')
    await pickFeeCaliber('已结算')
    byTestId('oms-home-range-query')?.click()
    await settle()
    expect(byTestId('oms-home-range-fee-USD')?.textContent).toContain('26.8500 USD')
    expect(byTestId('oms-home-range-card')?.textContent).toContain('本客户')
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

describe('OMS 首页统计卡 testid · real 模式', () => {
  beforeEach(() => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
    if (session.result) session.result.profile.customerId = 11
  })

  it('库存卡 testid 呈现服务端回读数字，可用 SKU 接 approvedProductCount（盘点 #1）', async () => {
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/billing/balance-warning')) {
        return jsonResponse(
          ok([
            {
              currency: 'USD',
              balance: 123.45,
              creditLimit: 100,
              orderableAmount: 223.45,
              warningBalance: null,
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
      if (url.includes('/api/oms/outbound-orders/exceptions')) return jsonResponse(ok([]))
      if (url.includes('/api/oms/home/range')) {
        const settled = url.includes('feeCaliber=SETTLED')
        return jsonResponse(
          ok({
            scope: 'CUSTOMER',
            warehouseId: null,
            customerId: 11,
            from: '2026-12-08',
            to: '2026-12-14',
            serverTimezone: 'Asia/Shanghai',
            dayAttribution: 'SERVER_DATE',
            inboundOrderCount: 1,
            outboundOrderCount: 5,
            feeCaliber: settled ? 'SETTLED' : 'INCURRED',
            feeCaliberLabel: settled ? '已结算费用（已出账）' : '已产生费用',
            feesByCurrency: [
              { currency: 'EUR', amount: settled ? 1.25 : 3.75, documentCount: 1 },
              { currency: 'USD', amount: settled ? 6 : 10, documentCount: settled ? 1 : 2 },
            ],
            warehouseBreakdowns: [],
          }),
        )
      }
      if (url.includes('/api/oms/announcements')) return jsonResponse(ok([]))
      return jsonResponse(ok(null), 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(HomeView)
    await settle()
    expect(byTestId('oms-home-asset-card')?.textContent).toContain('123.4500 USD')
    expect(byTestId('oms-home-stock-total')?.textContent).toContain('在库总数：14')
    expect(byTestId('oms-home-stock-total')?.textContent).toContain('OMS 口径 = 在库 10 + 在途')
    expect(byTestId('oms-home-stock-in-transit')?.textContent).toContain('在途：4')
    // real 可用 SKU 接 /report/stock approvedProductCount（已审核在册，盘点 #1）
    expect(byTestId('oms-home-stock-available-sku')?.textContent).toContain('可用 SKU：6')
    expect(byTestId('oms-home-stock-available-sku')?.textContent).toContain('含系统自动生成产品')
    expect(byTestId('oms-home-stock-caliber-note')?.textContent).toContain('OMS 在库总数含在途')
    expect(byTestId('oms-home-exceptions-count')?.textContent).toContain('待处置异常：0 单')
    expect(byTestId('oms-home-range-inbound-count')?.textContent).toContain('入库单量：1')
    expect(byTestId('oms-home-range-outbound-count')?.textContent).toContain('出库单量：5')
    expect(byTestId('oms-home-range-fee-EUR')?.textContent).toContain('3.7500 EUR')
    expect(byTestId('oms-home-range-fee-USD')?.textContent).toContain('10.0000 USD')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/oms/home/range?account=musetest&feeCaliber=INCURRED',
    )
    await pickFeeCaliber('已结算')
    byTestId('oms-home-range-query')?.click()
    await settle()
    expect(byTestId('oms-home-range-fee-EUR')?.textContent).toContain('1.2500 EUR')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/oms/home/range?account=musetest&from=2026-12-08&to=2026-12-14&feeCaliber=SETTLED',
    )
  })
})
