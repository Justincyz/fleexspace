import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * waveCode 销项 + 库存调整/盘点详情接线包 · WMS 侧 real 模式组件测试
 * （契约 WMS v1.0.13，后端 backend/README §36）：库存调整 tab——行选择
 * 经库位库存列表供行、提交即时生效回显、服务层三守卫原文落错误区、
 * 调整记录列表回读；盘点单 tab——按 ID 直查详情，单头与行级留痕
 * （账面/实盘/差异）呈现，不存在回 404 原文。
 * 以 stub fetch 在客户端边界断言；真后端联合实跑由 QA 下一轮做。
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
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}

async function openTab(label: string) {
  const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
    el.textContent?.includes(label),
  )
  if (!header) throw new Error(`未找到页签：${label}`)
  header.click()
  await settle()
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
    warningBalance: 0,
    orderLimitAmount: 0,
    frozenAmount: 0,
  }
}

interface RowState {
  id: number
  locationId: number
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
  ghost: boolean
}
let rows: RowState[]
let adjustRecords: Record<string, unknown>[]
const calls: { url: string; method: string; body?: unknown }[] = []

function rowDto(row: RowState) {
  return {
    id: row.id,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: row.locationId,
    batchNo: '2026-12-04',
    expiryDate: null,
    quality: 'POSITIVE',
    qtyTotal: row.qtyTotal,
    qtyAvailable: row.qtyAvailable,
    qtyLocked: row.qtyLocked,
    qtyInTransit: 0,
  }
}

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined })
    if (url.includes('/api/wms/customers')) {
      return jsonResponse(ok([customerDto(11, '5PAE001')]))
    }
    if (url.includes('/api/wms/products')) {
      return jsonResponse(
        ok([
          {
            id: 31,
            customerId: 11,
            sku: 'MUSETESTSKU31',
            barcode: null,
            name: '测试产品31',
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          },
        ]),
      )
    }
    if (url.includes('/api/wms/locations')) {
      return jsonResponse(
        ok([
          {
            id: 101,
            code: 'MUSEKW01',
            zoneId: 1,
            zoneCode: 'MUSEAQ01',
            zoneType: 'POSITIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: false,
          },
          {
            id: 102,
            code: 'MUSEKW02',
            zoneId: 2,
            zoneCode: 'MUSEAQ02',
            zoneType: 'DEFECTIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: false,
          },
        ]),
      )
    }
    if (url.includes('/api/wms/inventory/location-stock')) {
      return jsonResponse(ok({ items: rows.map(rowDto), total: rows.length, page: 0, size: 200 }))
    }
    if (url.includes('/api/wms/inventory/adjustments') && method === 'POST') {
      const body = JSON.parse(String(init?.body)) as {
        inventoryId: number
        delta: number
        docNo?: string
      }
      // 守卫顺序与服务层同源：0 量 → 行不存在 → 幽灵行 → 击穿可用
      if (body.delta === 0) {
        return jsonResponse(
          { code: 'VALIDATION_FAILED', message: '调整量不可为 0', data: null },
          400,
        )
      }
      const row = rows.find((r) => r.id === body.inventoryId)
      if (!row) {
        return jsonResponse(
          { code: 'NOT_FOUND', message: `库存行不存在: ${body.inventoryId}`, data: null },
          404,
        )
      }
      if (row.ghost) {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: `仅可调整产生过流水的库存（inventory=${body.inventoryId}）`,
            data: null,
          },
          400,
        )
      }
      if (row.qtyAvailable + body.delta < 0) {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: `调整后可用库存为负（available=${row.qtyAvailable}, delta=${body.delta}）`,
            data: null,
          },
          400,
        )
      }
      row.qtyTotal += body.delta
      row.qtyAvailable += body.delta
      adjustRecords.unshift({
        id: 9000 + adjustRecords.length,
        inventoryId: row.id,
        customerId: 11,
        warehouseId: 21,
        productId: 31,
        type: 'ADJUST',
        docType: 'ADJUST',
        docNo: body.docNo ?? `ADJ-${row.id}-1765000000000`,
        deltaTotal: body.delta,
        deltaAvailable: body.delta,
        deltaLocked: 0,
        beforeTotal: row.qtyTotal - body.delta,
        beforeAvailable: row.qtyAvailable - body.delta,
        beforeLocked: row.qtyLocked,
        afterTotal: row.qtyTotal,
        afterAvailable: row.qtyAvailable,
        afterLocked: row.qtyLocked,
        operator: 'wms-operator',
        remark: null,
        occurredAt: '2026-12-08T01:00:00Z',
        warehouseLocalTime: '2026-12-07T17:00:00',
      })
      return jsonResponse(ok(rowDto(row)))
    }
    if (url.includes('/api/wms/inventory/adjustments')) {
      return jsonResponse(
        ok({ items: adjustRecords, total: adjustRecords.length, page: 0, size: 50 }),
      )
    }
    if (url.includes('/api/wms/inventory/stocktakes/42')) {
      return jsonResponse(
        ok({
          order: {
            id: 42,
            scopeType: 'PRODUCT',
            customerId: 11,
            warehouseId: 21,
            productId: 31,
            locationId: null,
            status: 'COMPLETED',
            createdAt: '2026-12-07T01:00:00',
          },
          lines: [
            { id: 1, stocktakeId: 42, inventoryId: 5, bookQty: 8, countedQty: 7, diffQty: -1 },
            { id: 2, stocktakeId: 42, inventoryId: 7, bookQty: 0, countedQty: null, diffQty: null },
          ],
        }),
      )
    }
    if (url.includes('/api/wms/inventory/stocktakes/')) {
      return jsonResponse({ code: 'NOT_FOUND', message: '盘点单不存在: 99', data: null }, 404)
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

beforeEach(() => {
  rows = [
    { id: 5, locationId: 101, qtyTotal: 10, qtyAvailable: 6, qtyLocked: 4, ghost: false },
    { id: 7, locationId: 101, qtyTotal: 0, qtyAvailable: 0, qtyLocked: 0, ghost: true },
  ]
  adjustRecords = []
  calls.length = 0
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 库存调整 · real 模式（契约 v1.0.13）', { timeout: 30000 }, () => {
  it('提交调整：行经库位库存列表供选、请求体逐字下发、生效回显 + 记录回读', async () => {
    stubFetch()
    const wrapper = await mountPage(StockView)
    await openTab('库存调整')
    // 行选项来自 location-stock（size=200 拉取）：含 SKU / 库位 / 可用
    const rowLoad = calls.find((c) => c.url.includes('/api/wms/inventory/location-stock'))
    expect(rowLoad?.url).toContain('size=200')
    await pickSelectOption('wms-stock-adjust-row-select', 'MUSEKW01')
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '2')
    setInputValue(byTestId('wms-stock-adjust-docno-input'), 'ADJ-T-1')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    const post = calls.find(
      (c) => c.method === 'POST' && c.url.includes('/api/wms/inventory/adjustments'),
    )
    expect(post?.body).toEqual({ inventoryId: 5, delta: 2, docNo: 'ADJ-T-1' })
    // 生效回显：总量 10 → 12、可用 6 → 8
    const result = byTestId('wms-stock-adjust-result').textContent ?? ''
    expect(result).toContain('总量 10 → 12')
    expect(result).toContain('可用 6 → 8')
    expect(result).toContain('ADJ-T-1')
    // 调整记录自动回读：新记录落表
    const table = byTestId('wms-stock-adjustments-table').textContent ?? ''
    expect(table).toContain('ADJ-T-1')
    expect(table).toContain('MUSETESTSKU31')
    expect(byTestId('wms-stock-adjustments-total').textContent).toContain('共 1 条')
    expect(wrapper.find('[data-testid="wms-stock-adjust-error"]').exists()).toBe(false)
  })

  it('守卫原文：调整量为 0 / 负调整击穿可用 / 无流水幽灵行，三文案落错误区', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('库存调整')
    await pickSelectOption('wms-stock-adjust-row-select', 'MUSEKW01')
    // ① delta = 0
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '0')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '[VALIDATION_FAILED] 调整量不可为 0',
    )
    // ② 负调整击穿可用（可用 6，delta −99）
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '-99')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '调整后可用库存为负（available=6, delta=-99）',
    )
    // ③ 幽灵行（行 id 7，可用 0 的第二行）：重选行后提交
    await pickSelectOption('wms-stock-adjust-row-select', '可用 0')
    setInputValue(byTestId('wms-stock-adjust-delta-input'), '1')
    await settle()
    byTestId('wms-stock-adjust-submit').click()
    await settle()
    expect(byTestId('wms-stock-adjust-error').textContent).toContain(
      '仅可调整产生过流水的库存（inventory=7）',
    )
  })

  it('调整记录查询：docNo 筛选参数下发、列表呈现变动后三量', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('库存调整')
    setInputValue(byTestId('wms-stock-adjustments-docno-input'), 'ADJ-T-1')
    await settle()
    byTestId('wms-stock-adjustments-query').click()
    await settle()
    const get = calls.find(
      (c) => c.method === 'GET' && c.url.includes('/api/wms/inventory/adjustments'),
    )
    expect(get?.url).toContain('warehouseId=21')
    expect(get?.url).toContain('docNo=ADJ-T-1')
  })
})

describe('WMS 盘点单详情 · real 模式（契约 v1.0.13）', { timeout: 30000 }, () => {
  it('按 ID 直查：单头（状态/范围/目录回填）+ 行级账面/实盘/差异留痕呈现', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    setInputValue(byTestId('wms-stocktake-id-input'), '42')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('已完成')
    expect(detail).toContain('按产品')
    expect(detail).toContain('5PAE001')
    expect(detail).toContain('MUSETESTSKU31')
    const lines = byTestId('wms-stocktake-lines-table').textContent ?? ''
    expect(lines).toContain('8')
    expect(lines).toContain('7')
    expect(lines).toContain('-1')
    // 未提交行：实盘 / 差异呈现 —
    expect(lines).toContain('—')
  })

  it('不存在：404 原文落错误区（错误码 + 后端文案）', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    setInputValue(byTestId('wms-stocktake-id-input'), '99')
    await settle()
    byTestId('wms-stocktake-query').click()
    await settle()
    expect(byTestId('wms-stocktake-error').textContent).toContain('[NOT_FOUND] 盘点单不存在: 99')
  })
})
