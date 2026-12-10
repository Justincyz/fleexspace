import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 盘点链前端接线包 · WMS 侧 real 模式组件测试（契约 WMS v1.0.17）：
 * 盘点单 tab——发起（客户 / 产品经目录选择、请求体逐字下发、发起后以
 * 新单 ID 回读详情）、进行中单实盘录入提交（映射载荷逐字、差异落账后
 * 回读已完成 + 差异留痕）、D0002 盘亏超可用量回后端原文落错误区、
 * 取消后回读已取消。以 stub fetch 在客户端边界断言（状态机与服务层
 * 守卫同源）；真后端联合实跑见本包抽验记录。
 * StockView real 列表接线小包增（契约 WMS v1.0.19）：列表端点回读
 * （首切 tab 自动加载、参数逐字）、状态 / 范围 / 客户 / 创建时间窗筛选、
 * 服务端分页、空集呈现、发起后自动刷新、行「查看」进既有详情面。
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

/** 分页总数文本（el-pagination total 段；默认英文 locale 呈 Total N） */
function listTotalText(): string {
  return (
    byTestId('wms-stocktake-list-pagination').querySelector('.el-pagination__total')?.textContent ??
    ''
  )
}

/**
 * 列表创建时间窗（daterange）：逐格键入起止日 + 回车确认（value-format YYYY-MM-DD）。
 * el-date-picker 不把 data-testid 转发到 DOM 根（OMS 入库筛选同况），按结构类定位。
 */
async function setCreatedRange(start: string, end: string) {
  const picker = document.body.querySelector<HTMLElement>('.el-date-editor--daterange')
  if (!picker) throw new Error('未找到创建时间窗选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  const startInput = inputs[0] as HTMLInputElement
  const endInput = inputs[1] as HTMLInputElement
  setInputValue(startInput, start)
  setInputValue(endInput, end)
  endInput.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
  await settle()
}

/** 盘点单列表 GET 调用（按发生顺序） */
function listCalls() {
  return calls.filter(
    (c) =>
      c.method === 'GET' &&
      new URL(c.url).pathname.endsWith('/api/wms/inventory/stocktakes') &&
      !/\/stocktakes\/\d+$/.test(new URL(c.url).pathname),
  )
}

function lastListParams(): URLSearchParams {
  const list = listCalls()
  return new URL(list[list.length - 1]!.url).searchParams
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

interface StockRowState {
  id: number
  locationId: number
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
}

interface StocktakeState {
  id: number
  status: string
  lines: {
    id: number
    inventoryId: number
    bookQty: number
    countedQty: number | null
    diffQty: number | null
  }[]
}

/** 列表端点夹具（单头集；与状态机 stocktakes 分开维护，发起时同步追加） */
interface ListOrderState {
  id: number
  scopeType: string
  customerId: number
  warehouseId: number
  productId: number | null
  locationId: number | null
  status: string
  createdAt: string
}

let stockRows: StockRowState[]
let stocktakes: StocktakeState[]
let listOrders: ListOrderState[]
let nextStocktakeId: number
const calls: { url: string; method: string; body?: unknown }[] = []

function orderDto(st: StocktakeState) {
  return {
    id: st.id,
    scopeType: 'PRODUCT',
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: null,
    status: st.status,
    createdAt: '2026-12-09T01:00:00',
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
        ]),
      )
    }
    // 盘点单列表（契约 v1.0.19）：仓库维度 + 四件筛选 + 时间窗双闭 + id 降序分页，
    // 与后端 pageStocktakes 同语义在夹具集上执行
    const parsedUrl = new URL(url)
    if (parsedUrl.pathname.endsWith('/api/wms/inventory/stocktakes') && method === 'GET') {
      const q = parsedUrl.searchParams
      const warehouseId = Number(q.get('warehouseId'))
      const status = q.get('status')
      const scopeType = q.get('scopeType')
      const customerId = q.get('customerId') ? Number(q.get('customerId')) : null
      const from = q.get('from')
      const to = q.get('to')
      const page = Number(q.get('page') ?? 0)
      const size = Number(q.get('size') ?? 50)
      const filtered = listOrders
        .filter((o) => o.warehouseId === warehouseId)
        .filter((o) => !status || o.status === status)
        .filter((o) => !scopeType || o.scopeType === scopeType)
        .filter((o) => customerId === null || o.customerId === customerId)
        .filter((o) => !from || Date.parse(o.createdAt) >= Date.parse(from))
        .filter((o) => !to || Date.parse(o.createdAt) <= Date.parse(to))
        .sort((a, b) => b.id - a.id)
      const items = filtered.slice(page * size, page * size + size).map((o) => ({ ...o }))
      return jsonResponse(ok({ items, total: filtered.length, page, size }))
    }
    // 发起盘点：范围内（产品 31）全部行快照为盘点行（守卫与服务层同源简化：
    // 交叠 / 空范围不在本 stub 造景，本地规则已在 shared 层钉住）
    if (url.endsWith('/api/wms/inventory/stocktakes') && method === 'POST') {
      const st: StocktakeState = {
        id: nextStocktakeId++,
        status: 'IN_PROGRESS',
        lines: stockRows.map((r, i) => ({
          id: st_id_line(i),
          inventoryId: r.id,
          bookQty: r.qtyTotal,
          countedQty: null,
          diffQty: null,
        })),
      }
      stocktakes.push(st)
      listOrders.push({
        id: st.id,
        scopeType: 'PRODUCT',
        customerId: 11,
        warehouseId: 21,
        productId: 31,
        locationId: null,
        status: 'IN_PROGRESS',
        createdAt: '2026-12-09T02:00:00Z',
      })
      return jsonResponse(ok(orderDto(st)))
    }
    const submitMatch = url.match(/\/api\/wms\/inventory\/stocktakes\/(\d+)\/submit$/)
    if (submitMatch && method === 'POST') {
      const st = stocktakes.find((s) => s.id === Number(submitMatch[1]))!
      const body = JSON.parse(String(init?.body)) as Record<string, number>
      // 守卫顺序与服务层同源：逐行缺实盘 → D0002 盘亏超可用
      for (const line of st.lines) {
        const counted = body[String(line.inventoryId)]
        if (counted === undefined || counted < 0) {
          return jsonResponse(
            {
              code: 'VALIDATION_FAILED',
              message: `缺合法实盘数（inventory=${line.inventoryId}）`,
              data: null,
            },
            400,
          )
        }
        const row = stockRows.find((r) => r.id === line.inventoryId)!
        if (row.qtyAvailable + (counted - line.bookQty) < 0) {
          return jsonResponse(
            {
              code: 'VALIDATION_FAILED',
              message: `盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=${row.id}）`,
              data: null,
            },
            400,
          )
        }
      }
      for (const line of st.lines) {
        const counted = body[String(line.inventoryId)]!
        const row = stockRows.find((r) => r.id === line.inventoryId)!
        const diff = counted - line.bookQty
        row.qtyTotal += diff
        row.qtyAvailable += diff
        line.countedQty = counted
        line.diffQty = diff
      }
      st.status = 'COMPLETED'
      const listed = listOrders.find((o) => o.id === st.id)
      if (listed) listed.status = 'COMPLETED'
      return jsonResponse(ok(orderDto(st)))
    }
    const cancelMatch = url.match(/\/api\/wms\/inventory\/stocktakes\/(\d+)\/cancel$/)
    if (cancelMatch && method === 'POST') {
      const st = stocktakes.find((s) => s.id === Number(cancelMatch[1]))!
      st.status = 'CANCELLED'
      const listed = listOrders.find((o) => o.id === st.id)
      if (listed) listed.status = 'CANCELLED'
      return jsonResponse(ok(orderDto(st)))
    }
    const detailMatch = url.match(/\/api\/wms\/inventory\/stocktakes\/(\d+)$/)
    if (detailMatch && method === 'GET') {
      const st = stocktakes.find((s) => s.id === Number(detailMatch[1]))
      if (!st) {
        return jsonResponse(
          { code: 'NOT_FOUND', message: `盘点单不存在: ${detailMatch[1]}`, data: null },
          404,
        )
      }
      return jsonResponse(
        ok({ order: orderDto(st), lines: st.lines.map((l) => ({ ...l, stocktakeId: st.id })) }),
      )
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function st_id_line(i: number): number {
  return 100 + i
}

beforeEach(() => {
  stockRows = [
    { id: 5, locationId: 101, qtyTotal: 10, qtyAvailable: 6, qtyLocked: 4 },
    { id: 6, locationId: 101, qtyTotal: 3, qtyAvailable: 3, qtyLocked: 0 },
  ]
  stocktakes = []
  listOrders = [
    {
      id: 61,
      scopeType: 'PRODUCT',
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      locationId: null,
      status: 'IN_PROGRESS',
      createdAt: '2026-12-08T01:00:00Z',
    },
    {
      id: 62,
      scopeType: 'LOCATION',
      customerId: 11,
      warehouseId: 21,
      productId: null,
      locationId: 101,
      status: 'COMPLETED',
      createdAt: '2026-12-07T01:00:00Z',
    },
    {
      id: 63,
      scopeType: 'PRODUCT',
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      locationId: null,
      status: 'CANCELLED',
      createdAt: '2026-12-06T01:00:00Z',
    },
  ]
  nextStocktakeId = 51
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

async function startProductStocktake() {
  await mountPage(StockView)
  await openTab('盘点单')
  await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
  await pickSelectOption('wms-stocktake-start-product-select', 'MUSETESTSKU31')
  byTestId('wms-stocktake-start-submit').click()
  await settle()
}

describe('WMS 盘点链 · real 模式（契约 v1.0.17）', { timeout: 30000 }, () => {
  it('发起：请求体逐字下发、发起后以新单 ID 回读详情（进行中 + 账面快照）', async () => {
    stubFetch()
    await startProductStocktake()
    const post = calls.find(
      (c) => c.method === 'POST' && c.url.endsWith('/api/wms/inventory/stocktakes'),
    )
    expect(post?.body).toEqual({
      customerId: 11,
      warehouseId: 21,
      scopeType: 'PRODUCT',
      productId: 31,
      locationId: null,
    })
    expect(byTestId('wms-stocktake-start-result').textContent).toContain('盘点单 #51 已发起')
    const detail = byTestId('wms-stocktake-detail').textContent ?? ''
    expect(detail).toContain('进行中')
    expect(detail).toContain('MUSETESTSKU31')
    const lines = byTestId('wms-stocktake-lines-table').textContent ?? ''
    expect(lines).toContain('10')
    expect(lines).toContain('3')
  })

  it('提交：D0002 盘亏超可用回原文落错误区；修正后落账、回读已完成 + 差异留痕', async () => {
    stubFetch()
    await startProductStocktake()
    // 行 5：账面 10 / 可用 6（锁定 4）；实盘 3 → 盘亏 7 超可用 → D0002 拒绝
    setInputValue(byTestId('wms-stocktake-counted-input-5'), '3')
    setInputValue(byTestId('wms-stocktake-counted-input-6'), '3')
    await settle()
    byTestId('wms-stocktake-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-error').textContent).toContain(
      '盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=5）',
    )
    // 修正行 5 实盘为 8（盘亏 −2 ≤ 可用 6）后提交成功
    setInputValue(byTestId('wms-stocktake-counted-input-5'), '8')
    await settle()
    byTestId('wms-stocktake-submit').click()
    await settle()
    const submits = calls.filter((c) => c.method === 'POST' && c.url.includes('/submit'))
    expect(submits).toHaveLength(2)
    expect(submits[0]?.body).toEqual({ '5': 3, '6': 3 })
    const submit = submits[1]
    expect(submit?.url).toContain('/api/wms/inventory/stocktakes/51/submit')
    expect(submit?.body).toEqual({ '5': 8, '6': 3 })
    expect(byTestId('wms-stocktake-action-result').textContent).toContain(
      '盘点单 #51 已提交，差异即时落账',
    )
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已完成')
    expect(byTestId('wms-stocktake-lines-table').textContent).toContain('-2')
  })

  it('取消：POST /{id}/cancel 后回读已取消', async () => {
    stubFetch()
    await startProductStocktake()
    byTestId('wms-stocktake-cancel').click()
    await settle()
    const cancel = calls.find((c) => c.method === 'POST' && c.url.includes('/cancel'))
    expect(cancel?.url).toContain('/api/wms/inventory/stocktakes/51/cancel')
    expect(byTestId('wms-stocktake-action-result').textContent).toContain('盘点单 #51 已取消')
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已取消')
  })
})

describe('WMS 盘点单列表 · real 模式（契约 v1.0.19）', { timeout: 30000 }, () => {
  it('首切 tab 自动回读：参数逐字（warehouseId 必填 + 首页分页、无筛选），单头按 id 降序呈现', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    expect(listCalls()).toHaveLength(1)
    const params = lastListParams()
    expect(params.get('warehouseId')).toBe('21')
    expect(params.get('page')).toBe('0')
    expect(params.get('size')).toBe('10')
    expect(params.has('status')).toBe(false)
    expect(params.has('scopeType')).toBe(false)
    expect(params.has('customerId')).toBe(false)
    expect(params.has('from')).toBe(false)
    expect(params.has('to')).toBe(false)
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#61')
    expect(table).toContain('进行中')
    expect(table).toContain('MUSETESTSKU31')
    expect(table).toContain('#62')
    expect(table).toContain('已完成')
    expect(table).toContain('MUSEKW01')
    expect(table).toContain('#63')
    expect(table).toContain('已取消')
    expect(table.indexOf('#63')).toBeLessThan(table.indexOf('#62'))
    expect(table.indexOf('#62')).toBeLessThan(table.indexOf('#61'))
    expect(listTotalText()).toContain('3')
  })

  it('状态筛选：status=COMPLETED 逐字下发、列表仅剩 #62', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-status-select', '已完成')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const params = lastListParams()
    expect(params.get('status')).toBe('COMPLETED')
    expect(params.get('page')).toBe('0')
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#62')
    expect(table).not.toContain('#61')
    expect(table).not.toContain('#63')
    expect(listTotalText()).toContain('1')
  })

  it('范围 + 客户筛选：scopeType / customerId 逐字下发、组合过滤仅剩 #62', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-scope-select', '按库位')
    await pickSelectOption('wms-stocktake-list-customer-select', '5PAE001')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const params = lastListParams()
    expect(params.get('scopeType')).toBe('LOCATION')
    expect(params.get('customerId')).toBe('11')
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#62')
    expect(table).not.toContain('#61')
    expect(table).not.toContain('#63')
  })

  it('创建时间窗：按日双闭下发 from / to（当日 00:00:00.000Z ~ 23:59:59.999Z）、仅 #61 命中', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    await setCreatedRange('2026-12-08', '2026-12-08')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const params = lastListParams()
    expect(params.get('from')).toBe('2026-12-08T00:00:00.000Z')
    expect(params.get('to')).toBe('2026-12-08T23:59:59.999Z')
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#61')
    expect(table).not.toContain('#62')
    expect(table).not.toContain('#63')
  })

  it('服务端分页：12 单分两页，第二页参数 page=1 且仅剩最旧两单', async () => {
    listOrders = Array.from({ length: 12 }, (_, i) => ({
      id: 61 + i,
      scopeType: 'PRODUCT',
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      locationId: null,
      status: 'COMPLETED',
      createdAt: '2026-12-01T01:00:00Z',
    }))
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    let table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#72')
    expect(table).not.toContain('#62')
    expect(listTotalText()).toContain('12')
    const pager = byTestId('wms-stocktake-list-pagination')
    const page2 = [...pager.querySelectorAll<HTMLElement>('.el-pager li')].find(
      (li) => li.textContent?.trim() === '2',
    )
    if (!page2) throw new Error('未找到第二页页码')
    page2.click()
    await settle()
    expect(lastListParams().get('page')).toBe('1')
    table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#62')
    expect(table).toContain('#61')
    expect(table).not.toContain('#72')
  })

  it('空集呈现：已取消 × 按库位组合无命中时回「暂无盘点单」、总数 0', async () => {
    stubFetch()
    await mountPage(StockView)
    await openTab('盘点单')
    await pickSelectOption('wms-stocktake-list-status-select', '已取消')
    await pickSelectOption('wms-stocktake-list-scope-select', '按库位')
    byTestId('wms-stocktake-list-query').click()
    await settle()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('暂无盘点单')
    expect(listTotalText()).toContain('0')
  })

  it('发起后列表自动刷新呈现新单 #51（id 降序落位）；行「查看」进详情', async () => {
    stubFetch()
    await startProductStocktake()
    const table = byTestId('wms-stocktake-list-table').textContent ?? ''
    expect(table).toContain('#51')
    // 夹具新单 id 51 小于存量 61~63，降序落末位（真实环境新单 id 最大居首，同口径）
    expect(table.indexOf('#51')).toBeGreaterThan(table.indexOf('#61'))
    expect(listTotalText()).toContain('4')
    byTestId('wms-stocktake-list-row-detail-51').click()
    await settle()
    const detailCalls = calls.filter(
      (c) => c.method === 'GET' && c.url.endsWith('/api/wms/inventory/stocktakes/51'),
    )
    expect(detailCalls.length).toBeGreaterThanOrEqual(2)
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
  })
})
