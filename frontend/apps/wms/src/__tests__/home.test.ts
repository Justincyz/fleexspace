import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import HomeView from '../views/HomeView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * WMS 首页概览卡 data-testid（B10 收尾补标；WP-10 盘点 #2/#3/#5 队列
 * 真实数值 + 库存两值，骨架/建设进度文案退役）：当前仓库/待处理队列/
 * 库存概览三卡有稳定 testid，供 QA 页面腿只用 testid 定位。
 */

afterEach(() => {
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
  resetApiConfig()
})

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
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

async function setHomeRange(start: string, end: string) {
  const picker = byTestId('wms-home-range-picker')?.querySelector<HTMLElement>(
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
  const select = byTestId('wms-home-range-fee-caliber-select')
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

describe('WMS 首页 · 本仓作业概览', () => {
  it('三张概览卡可按 testid 定位，当前仓与时区口径随卡呈现', async () => {
    seedSession()
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard?.textContent).toContain('当前仓库')
    expect(warehouseCard?.textContent).toContain('MUSETEST自营仓（MUSEZIYING）')
    expect(warehouseCard?.textContent).toContain('America/Los_Angeles')
    expect(byTestId('wms-home-queue-card')?.textContent).toContain('待处理队列')
    // mock 队列真实数值（盘点 #5）：待收货 2/待上架 1/待出库 8/截单 1/换标 2
    expect(byTestId('wms-home-queue-pending-receiving')?.textContent).toContain('待收货：2 单')
    expect(byTestId('wms-home-queue-pending-putaway')?.textContent).toContain('待上架：1 单')
    expect(byTestId('wms-home-queue-pending-outbound')?.textContent).toContain('待出库：8 单')
    expect(byTestId('wms-home-queue-pending-interception')?.textContent).toContain(
      '截单待处理：1 单',
    )
    expect(byTestId('wms-home-queue-pending-relabel')?.textContent).toContain('换标待处理：2 单')
    // 库存两值（盘点 #2/#3）与口径名；建设进度卡退役
    expect(byTestId('wms-home-stock-available-sku')?.textContent).toContain(
      '有可用库存的SKU数（当前仓库）：3',
    )
    expect(byTestId('wms-home-stock-total')?.textContent).toContain(
      '在库总数（不含在途，当前仓库）：20',
    )
    expect(byTestId('wms-home-progress-card')).toBeNull()
  })

  it('real 模式队列+两值接 /api/wms/home/summary?warehouseId=', async () => {
    seedSession()
    if (session.result?.warehouses[0]) session.result.warehouses[0].id = 7
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/wms/home/summary')) {
        return jsonResponse({
          code: '0',
          message: 'ok',
          data: {
            scope: 'WAREHOUSE',
            warehouseId: 7,
            availableSkuCount: 5,
            availableSkuCaliber: '有可用库存的SKU数（当前仓库）',
            stockInWarehouseTotal: 66,
            stockInWarehouseCaliber: '在库总数（不含在途，当前仓库）',
            pendingReceivingCount: 3,
            pendingPutawayCount: 2,
            pendingOutboundCount: 9,
            pendingInterceptionCount: 1,
            pendingRelabelCount: 4,
          },
        })
      }
      if (url.includes('/api/wms/home/range')) {
        const settled = url.includes('feeCaliber=SETTLED')
        return jsonResponse({
          code: '0',
          message: 'ok',
          data: {
            scope: 'WAREHOUSE',
            warehouseId: 7,
            customerId: null,
            from: '2026-12-08',
            to: '2026-12-14',
            serverTimezone: 'Asia/Shanghai',
            dayAttribution: 'SERVER_DATE',
            inboundOrderCount: 2,
            outboundOrderCount: 6,
            feeCaliber: settled ? 'SETTLED' : 'INCURRED',
            feeCaliberLabel: settled ? '已结算费用（已出账）' : '已产生费用',
            feesByCurrency: [{ currency: 'USD', amount: settled ? 4 : 9, documentCount: 1 }],
            warehouseBreakdowns: [],
          },
        })
      }
      return jsonResponse({ code: 'NOT_FOUND', message: 'not found', data: null }, 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(HomeView)
    await settle()
    expect(byTestId('wms-home-queue-pending-receiving')?.textContent).toContain('待收货：3 单')
    expect(byTestId('wms-home-queue-pending-outbound')?.textContent).toContain('待出库：9 单')
    expect(byTestId('wms-home-queue-pending-relabel')?.textContent).toContain('换标待处理：4 单')
    expect(byTestId('wms-home-stock-total')?.textContent).toContain('：66')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/wms/home/summary?warehouseId=7',
    )
    expect(byTestId('wms-home-range-inbound-count')?.textContent).toContain('入库单量：2')
    expect(byTestId('wms-home-range-fee-USD')?.textContent).toContain('9.0000 USD')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/wms/home/range?warehouseId=7&feeCaliber=INCURRED',
    )
    await pickFeeCaliber('已结算')
    byTestId('wms-home-range-query')?.click()
    await settle()
    expect(byTestId('wms-home-range-fee-USD')?.textContent).toContain('4.0000 USD')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/wms/home/range?warehouseId=7&from=2026-12-08&to=2026-12-14&feeCaliber=SETTLED',
    )
  })

  it('区间卡自定义单量双值与逐币种费用，已结算可切换', async () => {
    seedSession()
    await mountPage(HomeView)
    await settle()
    await setHomeRange('2026-12-03', '2026-12-06')
    byTestId('wms-home-range-query')?.click()
    await settle()
    expect(byTestId('wms-home-range-inbound-count')?.textContent).toContain('入库单量：4')
    expect(byTestId('wms-home-range-outbound-count')?.textContent).toContain('出库单量：12')
    expect(byTestId('wms-home-range-fees-empty')?.textContent).toContain('暂无费用')
    await setHomeRange('2026-11-21', '2026-11-25')
    byTestId('wms-home-range-query')?.click()
    await settle()
    expect(byTestId('wms-home-range-fee-USD')?.textContent).toContain('93.7600 USD')
    await pickFeeCaliber('已结算')
    byTestId('wms-home-range-query')?.click()
    await settle()
    expect(byTestId('wms-home-range-fee-USD')?.textContent).toContain('26.8500 USD')
  })

  it('D-53-02：空时区整卡不消失，明示未配置按 UTC 显示', async () => {
    seedSession()
    if (session.result?.warehouses[0]) session.result.warehouses[0].timeZone = ''
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard).not.toBeNull()
    expect(warehouseCard?.textContent).toContain('当前仓库')
    expect(warehouseCard?.textContent).toContain('时区未配置，按 UTC 显示')
  })

  it('D-53-02：非法时区整卡不消失，明示未配置按 UTC 显示', async () => {
    seedSession()
    if (session.result?.warehouses[0]) session.result.warehouses[0].timeZone = 'Not/AZone'
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard).not.toBeNull()
    expect(warehouseCard?.textContent).toContain('时区未配置，按 UTC 显示')
    expect(warehouseCard?.textContent).not.toContain('Not/AZone')
  })
})
