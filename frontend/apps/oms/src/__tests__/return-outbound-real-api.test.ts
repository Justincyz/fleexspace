import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ReturnOutboundView from '../views/ReturnOutboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 退货出库页 · real 模式（退货出库页 real 列表接线小包 2026-12-10，
 * 契约 OMS v1.0.20，后端 OmsReturnController / ReturnQueryService）：
 * 列表端点客户维度服务端分页为主面——挂载即回读（account 定范围、参数
 * 逐字）、筛选服务端执行、分页下发；行详情走详情 + 明细行回读（account
 * 必填下发、仓库代码/SKU 目录回填），处置名称经 OMS 处置状态配置只读面
 * （?scope=RETURN_LINE）回读解析；申请退货出库 account 下发逐字、成功后
 * 列表回读刷新；他人单详情 404 原文落直查错误区（定界不泄露存在性）、
 * 非 FBA 400 原文落抽屉错误区（定界先于守卫）。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function setInputValue(testId: string, value: string) {
  const el = byTestId(testId)
  const input = (el.tagName === 'INPUT' ? el : el.querySelector('input')) as HTMLInputElement | null
  if (!input) throw new Error(`未找到输入框：${testId}`)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
  await settle()
}

function tableRowTexts(): string[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      '[data-testid="oms-return-outbound-table"] tbody tr',
    ),
  ].map((r) => r.textContent ?? '')
}

interface StubCall {
  url: string
  method: string
}

const RETURN_LINE_STATES = [
  {
    code: 'BRAND_NEW',
    name: '全新入库',
    scope: 'RETURN_LINE',
    actionType: 'PUTAWAY_POSITIVE',
    enabled: true,
    sortOrder: 1,
  },
  {
    code: 'REPAIR_RETURN',
    name: '返修商家',
    scope: 'RETURN_LINE',
    actionType: 'RETURN_TO_MERCHANT',
    enabled: true,
    sortOrder: 2,
  },
  {
    code: 'DISPOSE',
    name: '弃置',
    scope: 'RETURN_LINE',
    actionType: 'DISPOSE',
    enabled: true,
    sortOrder: 3,
  },
]

const ORDER_501 = {
  id: 501,
  tenantId: 1,
  docNo: 'RT2612080501',
  type: 'BUYER',
  customerId: 11,
  warehouseId: 21,
  trackingNo: 'MUSETEST-RTN-FBA-001',
  removalOrderNo: null,
  fba: true,
  status: 'COUNTED',
  arrivalStatus: 'ARRIVED',
  returnOutboundRequested: false,
  createdAt: '2026-12-08T02:00:00Z',
  updatedAt: '2026-12-08T03:00:00Z',
}

const ORDER_502 = {
  ...ORDER_501,
  id: 502,
  docNo: 'RT2612080502',
  type: 'PLATFORM',
  trackingNo: 'MUSETEST-RTN-FBA-002',
  removalOrderNo: 'FBA-REM-0502',
  status: 'PROCESSED',
  returnOutboundRequested: true,
  createdAt: '2026-12-07T02:00:00Z',
}

const ORDER_503 = {
  ...ORDER_501,
  id: 503,
  docNo: 'RT2612080503',
  trackingNo: 'MUSETEST-RTN-003',
  fba: false,
  status: 'RECEIVED',
  createdAt: '2026-12-09T02:00:00Z',
}

const LINES_501 = [
  {
    id: 5011,
    returnOrderId: 501,
    productId: 31,
    forecastQty: 3,
    countedGoodQty: 2,
    countedDefectiveQty: 1,
    goodProcessed: false,
    defectiveProcessed: true,
    defectiveDispositionCode: 'REPAIR_RETURN',
    dispositionDocNo: 'RPR00000501',
    dispositionDestination: '商家售后仓',
  },
]

interface StubOptions {
  /** many = 生成 25 单（分页用例）；缺省三单主链 */
  many?: boolean
}

function manyOrder(i: number) {
  const id = 1000 + i
  return {
    ...ORDER_501,
    id,
    docNo: `RT261210${id}`,
    trackingNo: `MUSETEST-RTN-MANY-${i}`,
    status: 'FORECAST',
    createdAt: '2026-12-10T02:00:00Z',
  }
}

function stubBackend(opts: StubOptions = {}) {
  const calls: StubCall[] = []
  // 申请成功后服务端标记翻转（列表回读以此为准）
  const state = new Map<number, boolean>([
    [501, false],
    [502, true],
    [503, false],
  ])
  const baseItems = opts.many
    ? Array.from({ length: 25 }, (_, i) => manyOrder(i + 1))
    : [ORDER_501, ORDER_502, ORDER_503]
  const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const u = new URL(url)
    const path = u.pathname
    if (path === '/api/oms/disposition-states') return jsonResponse(ok(RETURN_LINE_STATES))
    if (path === '/api/oms/warehouses/business') {
      return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓', enabled: true }]))
    }
    if (path === '/api/oms/products') {
      return jsonResponse(ok([{ id: 31, sku: 'MUSETESTSKU01' }]))
    }
    if (path === '/api/oms/return-orders' && (init?.method ?? 'GET') === 'GET') {
      const status = u.searchParams.get('status')
      const requested = u.searchParams.get('requested')
      const warehouseId = u.searchParams.get('warehouseId')
      const keyword = (u.searchParams.get('keyword') ?? '').toLowerCase()
      const from = u.searchParams.get('createdFrom')
      const to = u.searchParams.get('createdTo')
      const page = Number(u.searchParams.get('page') ?? '0')
      const size = Number(u.searchParams.get('size') ?? '20')
      const filtered = baseItems
        .map((o) => ({
          ...o,
          returnOutboundRequested: state.get(o.id) ?? o.returnOutboundRequested,
        }))
        .filter((o) => !status || o.status === status)
        .filter((o) => requested === null || o.returnOutboundRequested === (requested === 'true'))
        .filter((o) => !warehouseId || o.warehouseId === Number(warehouseId))
        .filter(
          (o) =>
            !keyword ||
            o.docNo.toLowerCase().includes(keyword) ||
            (o.trackingNo ?? '').toLowerCase().includes(keyword),
        )
        .filter((o) => !from || o.createdAt >= from)
        .filter((o) => !to || o.createdAt <= to)
        .sort((a, b) => b.id - a.id)
      return jsonResponse(
        ok({
          items: filtered.slice(page * size, page * size + size),
          total: filtered.length,
          page,
          size,
        }),
      )
    }
    if (path === '/api/oms/return-orders/501' && init?.method !== 'POST') {
      return jsonResponse(ok({ ...ORDER_501, returnOutboundRequested: state.get(501) }))
    }
    if (path === '/api/oms/return-orders/501/lines') return jsonResponse(ok(LINES_501))
    if (path === '/api/oms/return-orders/501/request-return-outbound') {
      state.set(501, true)
      return jsonResponse(ok({ ...ORDER_501, returnOutboundRequested: true }))
    }
    if (path === '/api/oms/return-orders/503') return jsonResponse(ok(ORDER_503))
    if (path === '/api/oms/return-orders/503/lines') return jsonResponse(ok([]))
    if (path === '/api/oms/return-orders/503/request-return-outbound') {
      return jsonResponse(
        { code: 'VALIDATION_FAILED', message: '退货出库仅适用于 FBA 退件', data: null },
        400,
      )
    }
    const detailMatch = path.match(/^\/api\/oms\/return-orders\/(\d+)$/)
    if (detailMatch) {
      return jsonResponse(
        { code: 'NOT_FOUND', message: `退件单不存在: ${detailMatch[1]}`, data: null },
        404,
      )
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求: ${path}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
}

function listCalls(calls: StubCall[]): URL[] {
  return calls
    .filter((c) => new URL(c.url).pathname === '/api/oms/return-orders' && c.method === 'GET')
    .map((c) => new URL(c.url))
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '1',
    context: { customerId: 11, warehouseId: 21 },
  })
  seedSession({ account: 'devcust', customerCode: '5PAE001' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 退货出库页 · real 模式（v1.0.20 列表主面 + 定界收口）', { timeout: 30000 }, () => {
  it('挂载即服务端分页回读：参数逐字（account 定范围、page/size 缺省）、三单降序呈现、缺口注记退役', async () => {
    const { calls } = stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    expect(maybeTestId('oms-return-outbound-list-gap-note')).toBeNull()
    const rows = tableRowTexts()
    expect(rows.length).toBe(3)
    expect(rows[0]).toContain('RT2612080503')
    expect(rows[1]).toContain('RT2612080502')
    expect(rows[1]).toContain('已申请')
    expect(rows[2]).toContain('RT2612080501')
    expect(rows[2]).toContain('MUSEZIYING')
    const first = listCalls(calls)[0]!
    expect(first.searchParams.get('account')).toBe('devcust')
    expect(first.searchParams.get('page')).toBe('0')
    expect(first.searchParams.get('size')).toBe('20')
    expect(first.searchParams.get('customerId')).toBeNull()
    expect(first.searchParams.get('status')).toBeNull()
    const stateCall = calls.find((c) => c.url.includes('/api/oms/disposition-states'))
    expect(stateCall?.url).toBe('http://api.test/api/oms/disposition-states?scope=RETURN_LINE')
  })

  it('筛选：状态/申请状态/仓库/关键词参数逐字下发、服务端执行', async () => {
    const { calls } = stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    await pickSelectOption('oms-return-outbound-filter-status', '已清点')
    byTestId('oms-return-outbound-query').click()
    await settle()
    let last = listCalls(calls).at(-1)!
    expect(last.searchParams.get('status')).toBe('COUNTED')
    expect(last.searchParams.get('page')).toBe('0')
    expect(tableRowTexts().map((t) => t.includes('RT2612080501'))).toEqual([true])
    await pickSelectOption('oms-return-outbound-filter-status', '处理完成')
    await pickSelectOption('oms-return-outbound-filter-requested', '已申请')
    await pickSelectOption('oms-return-outbound-filter-warehouse', 'MUSEZIYING')
    await setInputValue('oms-return-outbound-keyword-input', 'fba-002')
    byTestId('oms-return-outbound-query').click()
    await settle()
    last = listCalls(calls).at(-1)!
    expect(last.searchParams.get('status')).toBe('PROCESSED')
    expect(last.searchParams.get('requested')).toBe('true')
    expect(last.searchParams.get('warehouseId')).toBe('21')
    expect(last.searchParams.get('keyword')).toBe('fba-002')
    const rows = tableRowTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('RT2612080502')
  })

  it('分页：25 单第二页下发 page=1、回读 5 单', async () => {
    const { calls } = stubBackend({ many: true })
    await mountPage(ReturnOutboundView)
    await settle()
    expect(tableRowTexts().length).toBe(20)
    const next = document.body.querySelector<HTMLElement>('.el-pagination .btn-next')
    if (!next) throw new Error('未找到分页下一页按钮')
    next.click()
    await settle()
    const last = listCalls(calls).at(-1)!
    expect(last.searchParams.get('page')).toBe('1')
    expect(last.searchParams.get('size')).toBe('20')
    expect(tableRowTexts().length).toBe(5)
  })

  it('行详情：详情 + 明细行回读（account 必填逐字），仓库代码/SKU 目录回填，处置名回读解析', async () => {
    const { calls } = stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-detail-RT2612080501').click()
    await settle()
    const detailCall = calls.find(
      (c) => new URL(c.url).pathname === '/api/oms/return-orders/501' && c.method === 'GET',
    )
    expect(detailCall).toBeTruthy()
    expect(new URL(detailCall!.url).searchParams.get('account')).toBe('devcust')
    const linesCall = calls.find((c) => c.url.includes('/api/oms/return-orders/501/lines'))
    expect(linesCall).toBeTruthy()
    expect(new URL(linesCall!.url).searchParams.get('account')).toBe('devcust')
    const drawer = byTestId('oms-return-outbound-detail-drawer')
    expect(drawer.textContent).toContain('RT2612080501')
    expect(drawer.textContent).toContain('MUSEZIYING')
    expect(drawer.textContent).toContain('MUSETESTSKU01')
    expect(drawer.textContent).toContain('返修商家（REPAIR_RETURN）')
    expect(drawer.textContent).toContain('RPR00000501')
    expect(maybeTestId('oms-return-outbound-detail-request')).not.toBeNull()
  })

  it('行内申请：POST 路径 + account 下发逐字，成功后列表回读刷新、行翻已申请态', async () => {
    const { calls } = stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    const listBefore = listCalls(calls).length
    byTestId('oms-return-outbound-row-request-RT2612080501').click()
    await settle()
    const post = calls.find((c) => c.url.includes('request-return-outbound'))
    expect(post?.method).toBe('POST')
    expect(post?.url).toBe(
      'http://api.test/api/oms/return-orders/501/request-return-outbound?account=devcust',
    )
    expect(listCalls(calls).length).toBeGreaterThan(listBefore)
    const row501 = tableRowTexts().find((t) => t.includes('RT2612080501')) ?? ''
    expect(row501).toContain('已申请')
    expect(maybeTestId('oms-return-outbound-row-request-RT2612080501')).toBeNull()
    expect(byTestId('oms-return-outbound-action-note').textContent).toContain(
      '退件单 RT2612080501 已申请退货出库',
    )
  })

  it('抽屉申请：非 FBA 单 400 原文落抽屉错误区（本人单守卫口径不变）', async () => {
    stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    byTestId('oms-return-outbound-row-detail-RT2612080503').click()
    await settle()
    byTestId('oms-return-outbound-detail-request').click()
    await settle()
    expect(byTestId('oms-return-outbound-detail-error').textContent).toContain(
      '[VALIDATION_FAILED] 退货出库仅适用于 FBA 退件',
    )
  })

  it('直查（辅助入口）：他人单 404 原文落直查错误区；非法 ID 本地拦截不下发；本人单开抽屉', async () => {
    const { calls } = stubBackend()
    await mountPage(ReturnOutboundView)
    await settle()
    await setInputValue('oms-return-outbound-lookup-input', '505')
    byTestId('oms-return-outbound-lookup').click()
    await settle()
    expect(byTestId('oms-return-outbound-lookup-error').textContent).toContain(
      '[NOT_FOUND] 退件单不存在: 505',
    )
    const before = calls.length
    await setInputValue('oms-return-outbound-lookup-input', 'abc')
    byTestId('oms-return-outbound-lookup').click()
    await settle()
    expect(byTestId('oms-return-outbound-lookup-error').textContent).toContain(
      '请输入有效的退件单 ID',
    )
    expect(calls.length).toBe(before)
    await setInputValue('oms-return-outbound-lookup-input', '501')
    byTestId('oms-return-outbound-lookup').click()
    await settle()
    expect(byTestId('oms-return-outbound-detail-drawer').textContent).toContain('RT2612080501')
  })
})
