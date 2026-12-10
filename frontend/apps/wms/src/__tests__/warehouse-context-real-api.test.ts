import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises, type VueWrapper } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ReceivingView from '../views/ReceivingView.vue'
import OutboundPendingView from '../views/OutboundPendingView.vue'
import SettingsView from '../views/SettingsView.vue'
import ExceptionsView from '../views/ExceptionsView.vue'
import DefectiveDisposalView from '../views/DefectiveDisposalView.vue'
import StockView from '../views/StockView.vue'
import TransshipmentView from '../views/TransshipmentView.vue'
import ReturnsView from '../views/ReturnsView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 各页 real 模式仓库上下文统一包 · 组件钉（§48 换标页同口径推广）：
 * 逐页断言——首载以会话装配下发的当前仓 WarehouseOption.id 定仓（联调
 * 静态上下文故意设为第三值 999，断言其不被使用）；壳层切仓后以新仓 ID
 * 重载该页仓库维度请求。另以设置页钉装配缺失口径：装配无 id 时回落静态
 * 上下文（既有壳层口径），皆无则落既有「联调上下文缺失」错误区。
 * 以 stub fetch 在客户端边界断言；真后端联合实跑见本包抽验记录
 * （frontend/README 仓库上下文统一包一节）。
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

const calls: { url: string; method: string }[] = []
let wrapper: VueWrapper | null = null

/** 通用 stub：各页仓库维度端点一律回空集/空页，设置面按请求仓回显 */
function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const parsed = new URL(url)
    const path = parsed.pathname
    if (path.endsWith('/api/wms/inbound-settings')) {
      return jsonResponse(
        ok({
          warehouseId: Number(parsed.searchParams.get('warehouseId')),
          allowOverReceipt: false,
        }),
      )
    }
    if (path.endsWith('/api/wms/inventory/location-stock')) {
      return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
    }
    return jsonResponse(ok([]))
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

/** 指定路径的 GET 请求按发生序携带的 warehouseId 序列 */
function warehouseIdsFor(pathSuffix: string): string[] {
  return calls
    .filter((c) => c.method === 'GET' && new URL(c.url).pathname.endsWith(pathSuffix))
    .map((c) => new URL(c.url).searchParams.get('warehouseId') ?? '')
}

function expectStaticContextUnused() {
  expect(calls.every((c) => !c.url.includes('warehouseId=999'))).toBe(true)
}

async function switchWarehouse(code: string) {
  session.currentWarehouseCode = code
  await settle()
}

beforeEach(() => {
  calls.length = 0
  wrapper = null
  stubFetch()
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 999 },
  })
  seedSession()
  // 会话装配两仓（real /me 下发形状：WarehouseOption 带数字 ID）
  if (session.result) {
    session.result.warehouses = [
      { id: 11, code: 'WH-A', name: '甲仓', timeZone: 'UTC', currency: 'USD' },
      { id: 22, code: 'WH-B', name: '乙仓', timeZone: 'UTC', currency: 'USD' },
    ]
  }
  session.currentWarehouseCode = 'WH-A'
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = null
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 各页 real 模式仓库上下文统一', () => {
  it('收货页：列表按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(ReceivingView)
    await settle()
    expect(warehouseIdsFor('/api/wms/inbound-orders')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/inbound-orders')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('出库待处理页：处理队列按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(OutboundPendingView)
    await settle()
    expect(warehouseIdsFor('/api/wms/outbound-orders/processing-queue')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/outbound-orders/processing-queue')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('设置页：入库设置按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(SettingsView)
    await settle()
    expect(warehouseIdsFor('/api/wms/inbound-settings')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/inbound-settings')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('异常件页：队列按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(ExceptionsView)
    await settle()
    expect(warehouseIdsFor('/api/wms/exception-parcels')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/exception-parcels')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('次品处理页：弃置队列按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(DefectiveDisposalView)
    await settle()
    expect(warehouseIdsFor('/api/wms/inventory/defective-disposals')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/inventory/defective-disposals')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('库存页：产品/库位目录按装配 ID 定仓、切仓以新仓 ID 重载目录', async () => {
    wrapper = await mountPage(StockView)
    await settle()
    expect(warehouseIdsFor('/api/wms/products')).toEqual(['11'])
    expect(warehouseIdsFor('/api/wms/locations')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/products')).toEqual(['11', '22'])
    expect(warehouseIdsFor('/api/wms/locations')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('转运页：台账按装配 ID 定仓、切仓以新仓 ID 重载', async () => {
    wrapper = await mountPage(TransshipmentView)
    await settle()
    expect(warehouseIdsFor('/api/wms/transshipment-orders')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/transshipment-orders')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('退件页：库位目录按装配 ID 定仓、切仓以新仓 ID 重载目录', async () => {
    wrapper = await mountPage(ReturnsView)
    await settle()
    expect(warehouseIdsFor('/api/wms/locations')).toEqual(['11'])
    expectStaticContextUnused()

    await switchWarehouse('WH-B')
    expect(warehouseIdsFor('/api/wms/locations')).toEqual(['11', '22'])
    expectStaticContextUnused()
  })

  it('设置页：装配无仓库 ID 时回落联调静态上下文定仓（既有壳层口径）', async () => {
    // 装配仓库不带 id（mock 形状的装配落盘会话）：回落静态上下文 999
    if (session.result) {
      session.result.warehouses = [{ code: 'WH-A', name: '甲仓', timeZone: 'UTC', currency: 'USD' }]
    }
    session.currentWarehouseCode = 'WH-A'
    wrapper = await mountPage(SettingsView)
    await settle()
    expect(warehouseIdsFor('/api/wms/inbound-settings')).toEqual(['999'])
  })

  it('设置页：装配与静态上下文皆无仓库 ID 时落既有「联调上下文缺失」错误区、不发请求', async () => {
    if (session.result) {
      session.result.warehouses = [{ code: 'WH-A', name: '甲仓', timeZone: 'UTC', currency: 'USD' }]
    }
    session.currentWarehouseCode = 'WH-A'
    configureApi({ context: { warehouseId: undefined } })
    wrapper = await mountPage(SettingsView)
    await settle()
    expect(warehouseIdsFor('/api/wms/inbound-settings')).toEqual([])
    const error = document.body.querySelector('[data-testid="wms-settings-error"]')
    expect(error?.textContent ?? '').toContain('联调上下文缺失')
  })
})
