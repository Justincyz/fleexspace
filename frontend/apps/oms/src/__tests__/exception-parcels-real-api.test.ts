import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ExceptionParcelsView from '../views/ExceptionParcelsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 异常件只读页 · real 模式（OMS 异常件只读页接线包 2026-12-10，契约
 * OMS v1.0.16，后端 §60）：列表切客户维度服务端分页（account 定范围、
 * 筛选四件参数逐字、服务端执行）；详情切客户维度详情端点（落点编码直传、
 * 留痕时间线回读为准）；他人件详情 404 原文落详情错误区。
 * 状态名解析接线包（2026-12-10，契约 OMS v1.0.17，后端 §61）追加：关闭
 * 去向名称经 OMS 处置状态配置只读面回读解析——内置态/自定义态统一路径、
 * scope 参数逐字、回读失败与代码不在集内均回落代码原文。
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
      '[data-testid="oms-exception-parcels-table"] tbody tr',
    ),
  ].map((r) => r.textContent ?? '')
}

interface StubCall {
  url: string
  method: string
}

const PARCEL_31 = {
  source: 'SITE_PARCEL',
  sourceId: 31,
  docNo: 'EX2612100031',
  type: 'DAMAGED',
  status: 'PENDING',
  queue: 'WMS_EXCEPTION',
  warehouseId: 21,
  customerId: 11,
  trackingNo: 'TRK-31',
  productId: 41,
  qty: 2,
  locationId: 51,
  locationCode: 'DEVWH01-KW01',
  refDocNo: 'IB2612090007',
  registeredAt: '2026-12-09T03:00:00Z',
  dispositionCode: null,
}
const PARCEL_32 = {
  ...PARCEL_31,
  sourceId: 32,
  docNo: 'EX2612100032',
  type: 'SHORTAGE',
  status: 'CLOSED',
  trackingNo: 'TRK-32',
  qty: 1,
  locationId: 99,
  locationCode: 'Virtual_Location',
  refDocNo: null,
  registeredAt: '2026-12-08T03:00:00Z',
  dispositionCode: 'EXC_RETURNED',
}

function parcelEntity(item: {
  sourceId: number
  docNo: string
  warehouseId: number
  customerId: number
  trackingNo: string
  productId: number
  qty: number
  type: string
  status: string
  locationId: number
  refDocNo: string | null
  dispositionCode: string | null
  registeredAt: string
}) {
  return {
    id: item.sourceId,
    docNo: item.docNo,
    warehouseId: item.warehouseId,
    customerId: item.customerId,
    trackingNo: item.trackingNo,
    productId: item.productId,
    qty: item.qty,
    type: item.type,
    sourceDocNo: item.refDocNo,
    locationId: item.locationId,
    status: item.status,
    dispositionCode: item.dispositionCode,
    dispositionDestination: null,
    defectiveLocationId: null,
    convertedClaimDocNo: null,
    remark: item.sourceId === 31 ? '外箱破损' : null,
    closedAt: item.status === 'CLOSED' ? '2026-12-09T08:00:00Z' : null,
    createdAt: item.registeredAt,
  }
}

/** OMS 配置只读面回读夹具：异常件面内置四态（六字段子集，与后端 §61 同形） */
const BUILTIN_STATES = [
  {
    code: 'EXC_TO_DEFECTIVE',
    name: '转次品',
    scope: 'EXCEPTION_PARCEL',
    actionType: 'PUTAWAY_DEFECTIVE',
    enabled: true,
    sortOrder: 11,
  },
  {
    code: 'EXC_RETURNED',
    name: '退回',
    scope: 'EXCEPTION_PARCEL',
    actionType: 'RETURN_TO_MERCHANT',
    enabled: true,
    sortOrder: 12,
  },
  {
    code: 'EXC_DISPOSE',
    name: '销毁',
    scope: 'EXCEPTION_PARCEL',
    actionType: 'DISPOSE',
    enabled: true,
    sortOrder: 13,
  },
  {
    code: 'EXC_RESTORED',
    name: '移除异常恢复',
    scope: 'EXCEPTION_PARCEL',
    actionType: 'RESTORE',
    enabled: true,
    sortOrder: 14,
  },
]
/** 租户自建自定义态（WMS 配置面所建，OMS 只读面同源回读） */
const CUSTOM_STATE = {
  code: 'EXC_HOLD',
  name: '暂存待确认',
  scope: 'EXCEPTION_PARCEL',
  actionType: 'PUTAWAY_DEFECTIVE',
  enabled: true,
  sortOrder: 15,
}

interface StubOptions {
  /** 配置只读面回读集（缺省内置四态）；'error' = 回读失败（500） */
  dispositionStates?: unknown[] | 'error'
  /** 已关闭件 32 的关闭去向代码覆盖（缺省 EXC_RETURNED） */
  closedCode?: string
}

function stubBackend(opts: StubOptions = {}) {
  const calls: StubCall[] = []
  const parcel32 = { ...PARCEL_32, dispositionCode: opts.closedCode ?? PARCEL_32.dispositionCode }
  const items = [PARCEL_31, parcel32]
  const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const u = new URL(url)
    const path = u.pathname
    if (path === '/api/oms/disposition-states') {
      if (opts.dispositionStates === 'error') {
        return jsonResponse({ code: 'INTERNAL', message: '服务异常', data: null }, 500)
      }
      return jsonResponse(ok(opts.dispositionStates ?? BUILTIN_STATES))
    }
    if (path === '/api/oms/warehouses/business') {
      return jsonResponse(ok([{ id: 21, code: 'DEVWH01', name: '开发仓', enabled: true }]))
    }
    if (path === '/api/oms/products') {
      return jsonResponse(ok([{ id: 41, sku: 'DEV-SKU-001' }]))
    }
    if (path === '/api/oms/exception-parcels') {
      const status = u.searchParams.get('status')
      const type = u.searchParams.get('type')
      const warehouseId = u.searchParams.get('warehouseId')
      const from = u.searchParams.get('createdFrom')
      const to = u.searchParams.get('createdTo')
      const page = Number(u.searchParams.get('page') ?? '0')
      const size = Number(u.searchParams.get('size') ?? '20')
      const filtered = items
        .filter((i) => !status || i.status === status)
        .filter((i) => !type || i.type === type)
        .filter((i) => !warehouseId || i.warehouseId === Number(warehouseId))
        .filter((i) => !from || i.registeredAt >= from)
        .filter((i) => !to || i.registeredAt <= to)
        .sort((a, b) => b.sourceId - a.sourceId)
      return jsonResponse(
        ok({
          items: filtered.slice(page * size, page * size + size),
          total: filtered.length,
          page,
          size,
        }),
      )
    }
    const detailMatch = path.match(/^\/api\/oms\/exception-parcels\/(\d+)$/)
    if (detailMatch) {
      const item = items.find((i) => i.sourceId === Number(detailMatch[1]))
      if (!item) {
        return jsonResponse({ code: 'NOT_FOUND', message: '异常件不存在', data: null }, 404)
      }
      const actions =
        item.sourceId === 31
          ? [
              {
                id: 61,
                parcelId: 31,
                action: 'REGISTER',
                fromStatus: null,
                toStatus: 'PENDING',
                detail: '落点 DEVWH01-KW01，件数 2',
                remark: '外箱破损',
                createdBy: '仓库操作员A',
                createdAt: '2026-12-09T03:00:00Z',
              },
              {
                id: 62,
                parcelId: 31,
                action: 'MOVE_TO_ABNORMAL_ZONE',
                fromStatus: 'PENDING',
                toStatus: 'PENDING',
                detail: 'DEVWH01-KW01 → Virtual_Location',
                remark: null,
                createdBy: '仓库操作员A',
                createdAt: '2026-12-09T04:00:00Z',
              },
            ]
          : [
              {
                id: 63,
                parcelId: 32,
                action: 'REGISTER',
                fromStatus: null,
                toStatus: 'PENDING',
                detail: '落点 Virtual_Location，件数 1',
                remark: null,
                createdBy: '仓库操作员A',
                createdAt: '2026-12-08T03:00:00Z',
              },
              {
                id: 64,
                parcelId: 32,
                action: 'CONFIRM_DISPOSITION',
                fromStatus: 'PENDING',
                toStatus: 'CLOSED',
                detail: `dispositionCode=${item.dispositionCode}`,
                remark: null,
                createdBy: '仓库主管B',
                createdAt: '2026-12-09T08:00:00Z',
              },
            ]
      return jsonResponse(
        ok({
          parcel: parcelEntity(item),
          locationCode: item.locationCode,
          defectiveLocationCode: null,
          actions,
        }),
      )
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
}

function listCalls(calls: StubCall[]): URL[] {
  return calls
    .filter((c) => new URL(c.url).pathname === '/api/oms/exception-parcels')
    .map((c) => new URL(c.url))
}

function dispositionCalls(calls: StubCall[]): URL[] {
  return calls
    .filter((c) => new URL(c.url).pathname === '/api/oms/disposition-states')
    .map((c) => new URL(c.url))
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '1',
  })
  seedSession({ account: 'devcust', customerCode: '5PAE001' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe(
  'OMS 异常件只读页 · real 模式（v1.0.16 服务端分页/客户维度详情）',
  { timeout: 30000 },
  () => {
    it('挂载即服务端分页回读：参数逐字（account 定范围、page/size 缺省）、两件降序呈现', async () => {
      const { calls } = stubBackend()
      await mountPage(ExceptionParcelsView)
      await settle()
      const rows = tableRowTexts()
      expect(rows.length).toBe(2)
      // 服务端 id 降序：32 在前、31 在后
      expect(rows[0]).toContain('EX2612100032')
      expect(rows[0]).toContain('DEVWH01')
      expect(rows[0]).toContain('Virtual_Location')
      expect(rows[0]).toContain('退回（EXC_RETURNED）')
      expect(rows[1]).toContain('EX2612100031')
      expect(rows[1]).toContain('DEVWH01-KW01')
      const first = listCalls(calls)[0]!
      expect(first.searchParams.get('account')).toBe('devcust')
      expect(first.searchParams.get('page')).toBe('0')
      expect(first.searchParams.get('size')).toBe('20')
      expect(first.searchParams.get('customerId')).toBeNull()
      expect(first.searchParams.get('status')).toBeNull()
    })

    it('状态/类型/仓库筛选参数逐字下发、服务端执行', async () => {
      const { calls } = stubBackend()
      await mountPage(ExceptionParcelsView)
      await settle()
      await pickSelectOption('oms-exception-parcels-filter-status', '已关闭')
      await pickSelectOption('oms-exception-parcels-filter-warehouse', 'DEVWH01')
      byTestId('oms-exception-parcels-query').click()
      await settle()
      const last = listCalls(calls).at(-1)!
      expect(last.searchParams.get('status')).toBe('CLOSED')
      expect(last.searchParams.get('warehouseId')).toBe('21')
      expect(last.searchParams.get('page')).toBe('0')
      const rows = tableRowTexts()
      expect(rows.length).toBe(1)
      expect(rows[0]).toContain('EX2612100032')
      await pickSelectOption('oms-exception-parcels-filter-type', '破损')
      byTestId('oms-exception-parcels-query').click()
      await settle()
      expect(listCalls(calls).at(-1)!.searchParams.get('type')).toBe('DAMAGED')
      expect(tableRowTexts().length).toBe(0)
    })

    it('详情回读：落点编码直传 + SKU 目录回填 + 留痕时间线（移入异常区）', async () => {
      const { calls } = stubBackend()
      await mountPage(ExceptionParcelsView)
      await settle()
      byTestId('oms-exception-parcels-row-detail-EX2612100031').click()
      await settle()
      const detailCall = calls.find((c) => c.url.includes('/api/oms/exception-parcels/31'))
      expect(detailCall).toBeTruthy()
      expect(new URL(detailCall!.url).searchParams.get('account')).toBe('devcust')
      const drawer = byTestId('oms-exception-parcels-detail-drawer')
      expect(drawer.textContent).toContain('DEVWH01-KW01')
      expect(drawer.textContent).toContain('DEV-SKU-001')
      expect(drawer.textContent).toContain('外箱破损')
      const actions = byTestId('oms-exception-parcels-detail-actions-table')
      expect(actions.textContent).toContain('登记')
      expect(actions.textContent).toContain('移入异常区')
      expect(actions.textContent).toContain('DEVWH01-KW01 → Virtual_Location')
      expect(maybeTestId('oms-exception-parcels-detail-error')).toBeNull()
    })

    it('状态名解析：挂载回读配置只读面（scope=EXCEPTION_PARCEL 逐字），内置态名呈现', async () => {
      const { calls } = stubBackend()
      await mountPage(ExceptionParcelsView)
      await settle()
      const stateCalls = dispositionCalls(calls)
      expect(stateCalls.length).toBe(1)
      expect(stateCalls[0]!.searchParams.get('scope')).toBe('EXCEPTION_PARCEL')
      // 内置态 EXC_RETURNED 经回读集解析为配置名（名称（代码）形）
      expect(tableRowTexts()[0]).toContain('退回（EXC_RETURNED）')
    })

    it('自定义态名称解析：配置集含 EXC_HOLD 且已关闭件去向为该态 → 列表与详情均呈配置名', async () => {
      const { calls } = stubBackend({
        dispositionStates: [...BUILTIN_STATES, CUSTOM_STATE],
        closedCode: 'EXC_HOLD',
      })
      await mountPage(ExceptionParcelsView)
      await settle()
      expect(dispositionCalls(calls).length).toBe(1)
      const rows = tableRowTexts()
      expect(rows[0]).toContain('EX2612100032')
      expect(rows[0]).toContain('暂存待确认（EXC_HOLD）')
      byTestId('oms-exception-parcels-row-detail-EX2612100032').click()
      await settle()
      const drawer = byTestId('oms-exception-parcels-detail-drawer')
      expect(drawer.textContent).toContain('暂存待确认（EXC_HOLD）')
      expect(maybeTestId('oms-exception-parcels-detail-error')).toBeNull()
    })

    it('配置面回读失败：名称解析回落代码原文，列表照常呈现（不空白、不臆造）', async () => {
      stubBackend({ dispositionStates: 'error' })
      await mountPage(ExceptionParcelsView)
      await settle()
      const rows = tableRowTexts()
      expect(rows.length).toBe(2)
      expect(rows[0]).toContain('EX2612100032')
      expect(rows[0]).toContain('EXC_RETURNED')
      expect(rows[0]).not.toContain('退回（EXC_RETURNED）')
      // 深挖二十二轮：配置面回读失败不再吞错，原文并入 list-error 明示
      expect(byTestId('oms-exception-parcels-list-error').textContent).toContain(
        '处置状态集目录加载失败',
      )
      expect(byTestId('oms-exception-parcels-list-error').textContent).toContain('服务异常')
    })

    it('代码不在配置集内：回落代码原文呈现', async () => {
      stubBackend({ closedCode: 'EXC_UNLISTED' })
      await mountPage(ExceptionParcelsView)
      await settle()
      const rows = tableRowTexts()
      expect(rows[0]).toContain('EXC_UNLISTED')
      expect(rows[0]).not.toContain('（EXC_UNLISTED）')
    })
  },
)
