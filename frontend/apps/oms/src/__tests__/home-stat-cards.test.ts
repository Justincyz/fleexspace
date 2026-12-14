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
  })
})
