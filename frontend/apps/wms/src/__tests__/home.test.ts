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
