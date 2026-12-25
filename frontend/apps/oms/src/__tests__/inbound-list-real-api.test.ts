import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InboundView from '../views/InboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 入库页 real 升级小包 · real 模式（契约 OMS v1.0.14，后端 §55 三缺口补齐）：
 * 列表切客户维度服务端分页（account 定范围、筛选四件服务端执行、范围注记
 * 退役）；详情切行级详情端点（行三量/箱明细/差异行回读为准、「—」占位退役）；
 * 差异确认接 confirm 端点（PENDING_CONFIRM 可确认、确认后状态跟随服务端、
 * 409 原文落详情错误区）；建单回执 DRAFT 与提交/取消动作不回归。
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
  const root = byTestId(testId)
  const input = (root.querySelector('input') ?? root) as HTMLInputElement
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

async function selectRowByText(text: string) {
  const rows = [
    ...document.body.querySelectorAll<HTMLElement>('[data-testid="oms-inbound-table"] tbody tr'),
  ]
  const row = rows.find((r) => r.textContent?.includes(text))
  if (!row) throw new Error(`列表未出现行：${text}`)
  row.click()
  await settle()
}

function tableRowTexts(): string[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>('[data-testid="oms-inbound-table"] tbody tr'),
  ].map((r) => r.textContent ?? '')
}

interface Call {
  url: string
  method: string
  body: unknown
}

interface ServerOrder {
  id: number
  docNo: string
  status: string
  trackingNo: string
  createdAt: string
  lines: {
    id: number
    productId: number
    forecastQty: number
    receivedQty: number
    putawayQty: number
  }[]
  boxes: Record<string, unknown>[]
  discrepancies: Record<string, unknown>[]
}

function orderDto(o: ServerOrder) {
  return {
    id: o.id,
    docNo: o.docNo,
    customerId: 11,
    warehouseId: 21,
    arrivalType: 'CARTON',
    loadingType: 'PALLETIZED',
    trackingNo: o.trackingNo,
    stagingLocationId: null,
    status: o.status,
    hasAbnormal: o.discrepancies.length > 0,
    blockedReason: null,
    createdAt: o.createdAt,
  }
}

function stubBackend(opts: { listFails?: boolean; confirmFails?: boolean } = {}) {
  const calls: Call[] = []
  const orders: ServerOrder[] = [
    {
      id: 42,
      docNo: 'IB2612090002',
      status: 'DRAFT',
      trackingNo: 'MUSETEST-IN-REAL-2',
      createdAt: '2026-12-09T02:00:00Z',
      lines: [{ id: 52, productId: 31, forecastQty: 4, receivedQty: 0, putawayQty: 0 }],
      boxes: [],
      discrepancies: [],
    },
    {
      id: 41,
      docNo: 'IB2612090001',
      status: 'RECEIVED',
      trackingNo: 'MUSETEST-IN-REAL-1',
      createdAt: '2026-12-09T01:00:00Z',
      lines: [{ id: 51, productId: 31, forecastQty: 10, receivedQty: 7, putawayQty: 3 }],
      boxes: [
        {
          id: 61,
          inboundOrderId: 41,
          boxMarkNo: 'BOX-MARK-1',
          boxBarcode: null,
          productId: 31,
          qty: 7,
          asBox: false,
          putawayOrderId: 91,
        },
      ],
      discrepancies: [
        {
          id: 71,
          inboundOrderId: 41,
          inboundLineId: 51,
          customerId: 11,
          warehouseId: 21,
          type: 'SHORTAGE',
          forecastQty: 10,
          receivedQty: 7,
          diffQty: 3,
          status: 'PENDING_CONFIRM',
        },
      ],
    },
  ]
  let nextId = 43
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as unknown) : undefined
    calls.push({ url, method, body })
    const u = new URL(url)
    const path = u.pathname
    if (path === '/api/oms/warehouses/business') {
      return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓', enabled: true }]))
    }
    if (path === '/api/oms/outbound-orders/selectable-products') {
      return jsonResponse(ok([{ productId: 31, sku: 'MUSETESTSKU01', availableQty: 100 }]))
    }
    if (path === '/api/oms/products') {
      return jsonResponse(
        ok([
          {
            id: 31,
            customerId: 11,
            sku: 'MUSETESTSKU01',
            barcode: null,
            name: '测试产品',
            lengthCm: null,
            widthCm: null,
            heightCm: null,
            weightKg: null,
            declaredPrice: null,
            origin: null,
            type: null,
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
            reviewReason: null,
          },
        ]),
      )
    }
    if (path === '/api/oms/inbound-orders/discrepancies/71/confirm' && method === 'POST') {
      if (opts.confirmFails) {
        return jsonResponse(
          { code: 'ILLEGAL_STATE_TRANSITION', message: '差异记录已处理，不可重复确认', data: null },
          409,
        )
      }
      const disc = orders[1]!.discrepancies[0]!
      disc.status = 'CONFIRMED'
      return jsonResponse(ok(disc))
    }
    const detailMatch = path.match(/^\/api\/oms\/inbound-orders\/(\d+)$/)
    if (detailMatch && method === 'GET') {
      const order = orders.find((o) => o.id === Number(detailMatch[1]))
      if (!order) {
        return jsonResponse({ code: 'NOT_FOUND', message: '入库单不存在', data: null }, 404)
      }
      return jsonResponse(
        ok({
          order: orderDto(order),
          lines: order.lines.map((l) => ({ ...l, inboundOrderId: order.id })),
          boxes: order.boxes,
          discrepancies: order.discrepancies,
        }),
      )
    }
    const actionMatch = path.match(/^\/api\/oms\/inbound-orders\/(\d+)\/(status|submit|cancel)$/)
    if (actionMatch) {
      const order = orders.find((o) => o.id === Number(actionMatch[1]))
      if (!order) {
        return jsonResponse({ code: 'NOT_FOUND', message: '入库单不存在', data: null }, 404)
      }
      if (actionMatch[2] === 'status') return jsonResponse(ok(order.status))
      if (actionMatch[2] === 'submit') order.status = 'PENDING_REVIEW'
      if (actionMatch[2] === 'cancel') order.status = 'CANCELLING'
      return jsonResponse(ok(orderDto(order)))
    }
    if (path === '/api/oms/inbound-orders' && method === 'GET') {
      if (opts.listFails) {
        return jsonResponse(
          { code: 'ACCOUNT_NOT_FOUND', message: '账号不存在: musetest', data: null },
          404,
        )
      }
      const status = u.searchParams.get('status')
      const keyword = u.searchParams.get('keyword')?.toLowerCase()
      const page = Number(u.searchParams.get('page') ?? '0')
      const size = Number(u.searchParams.get('size') ?? '20')
      const filtered = orders.filter((o) => {
        if (status && o.status !== status) return false
        if (
          keyword &&
          !o.docNo.toLowerCase().includes(keyword) &&
          !o.trackingNo.toLowerCase().includes(keyword)
        ) {
          return false
        }
        return true
      })
      return jsonResponse(
        ok({
          items: filtered.slice(page * size, page * size + size).map(orderDto),
          total: filtered.length,
          page,
          size,
        }),
      )
    }
    if (path === '/api/oms/inbound-orders' && method === 'POST') {
      const payload = body as {
        loadingType: string | null
        trackingNo: string
        lines: { productId: number; forecastQty: number }[]
      }
      const order: ServerOrder = {
        id: nextId,
        docNo: `IB261209${String(nextId).padStart(4, '0')}`,
        status: 'DRAFT',
        trackingNo: payload.trackingNo,
        createdAt: '2026-12-09T03:00:00Z',
        lines: payload.lines.map((l, i) => ({
          id: 60 + i,
          productId: l.productId,
          forecastQty: l.forecastQty,
          receivedQty: 0,
          putawayQty: 0,
        })),
        boxes: [],
        discrepancies: [],
      }
      nextId += 1
      orders.unshift(order)
      return jsonResponse(ok({ ...orderDto(order), loadingType: payload.loadingType }))
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
}

async function createOrderViaDialog(trackingNo: string) {
  byTestId('oms-inbound-create').click()
  await settle()
  await setInputValue('oms-inbound-tracking-input', trackingNo)
  await pickSelectOption('oms-inbound-product-select', 'MUSETESTSKU01')
  byTestId('oms-inbound-dialog-confirm').click()
  await settle()
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
  })
  seedSession({ account: 'musetest' })
  // 管理员会话菜单装配全量直通（D-48-01 页面门 real 读装配集，夹具须含本页节点）
  session.result!.menus = [
    { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
  ]
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe(
  'OMS 入库页 · real 模式（v1.0.14 服务端分页/行级详情/差异确认）',
  {
    timeout: 30000,
  },
  () => {
    it('挂载即客户维度服务端分页：两单全量呈现、范围注记退役、请求参数逐项对齐', async () => {
      const { calls } = stubBackend()
      await mountPage(InboundView)
      await settle()
      expect(maybeTestId('oms-inbound-real-scope-note')).toBeNull()
      const rows = tableRowTexts()
      expect(rows.length).toBe(2)
      expect(rows[0]).toContain('IB2612090002')
      expect(rows[0]).toContain('新建')
      expect(rows[1]).toContain('IB2612090001')
      expect(rows[1]).toContain('已收货')
      const listCall = calls.find((c) => c.method === 'GET' && c.url.includes('/inbound-orders?'))
      expect(listCall).toBeTruthy()
      const listUrl = new URL(listCall!.url)
      expect(listUrl.searchParams.get('account')).toBe('musetest')
      expect(listUrl.searchParams.get('page')).toBe('0')
      expect(listUrl.searchParams.get('size')).toBe('10')
      expect(listUrl.searchParams.has('customerId')).toBe(false)
      expect(maybeTestId('oms-inbound-list-error')).toBeNull()
    })

    it('筛选走服务端：关键字与状态筛选参数下发、结果以服务端回读为准', async () => {
      const { calls } = stubBackend()
      await mountPage(InboundView)
      await settle()
      await setInputValue('oms-inbound-filter-keyword', 'real-1')
      let listCalls = calls.filter((c) => c.method === 'GET' && c.url.includes('/inbound-orders?'))
      expect(new URL(listCalls.at(-1)!.url).searchParams.get('keyword')).toBe('real-1')
      let rows = tableRowTexts()
      expect(rows.length).toBe(1)
      expect(rows[0]).toContain('IB2612090001')
      byTestId('oms-inbound-filter-reset').click()
      await settle()
      await pickSelectOption('oms-inbound-filter-status', '已收货')
      listCalls = calls.filter((c) => c.method === 'GET' && c.url.includes('/inbound-orders?'))
      expect(new URL(listCalls.at(-1)!.url).searchParams.get('status')).toBe('RECEIVED')
      rows = tableRowTexts()
      expect(rows.length).toBe(1)
      expect(rows[0]).toContain('IB2612090001')
    })

    it('详情切行级端点：行三量真实呈现、箱明细回读、差异 SKU 经行解析', async () => {
      const { calls } = stubBackend()
      await mountPage(InboundView)
      await settle()
      await selectRowByText('IB2612090001')
      const detailCall = calls.find(
        (c) => c.method === 'GET' && c.url.includes('/inbound-orders/41?'),
      )
      expect(detailCall).toBeTruthy()
      const detailTable = byTestId('oms-inbound-detail-table')
      expect(detailTable.textContent).toContain('MUSETESTSKU01')
      expect(detailTable.textContent).toContain('10')
      expect(detailTable.textContent).toContain('7')
      expect(detailTable.textContent).toContain('3')
      expect(detailTable.textContent).not.toContain('—')
      const boxes = byTestId('oms-inbound-detail-boxes-table')
      expect(boxes.textContent).toContain('BOX-MARK-1')
      expect(boxes.textContent).toContain('散件')
      expect(boxes.textContent).toContain('91')
      const discTable = byTestId('oms-inbound-discrepancy-table')
      expect(discTable.textContent).toContain('MUSETESTSKU01')
      expect(discTable.textContent).toContain('待补收（队列中）')
      expect(maybeTestId('oms-inbound-row-confirm-shortage-71')).not.toBeNull()
      expect(maybeTestId('oms-inbound-discrepancy-readonly-note')).toBeNull()
    })

    it('差异确认：POST confirm 后按钮退场、状态跟随服务端（少收 CONFIRMED 仍待补收）', async () => {
      const { calls } = stubBackend()
      const wrapper = await mountPage(InboundView)
      await settle()
      await selectRowByText('IB2612090001')
      byTestId('oms-inbound-row-confirm-shortage-71').click()
      await settle()
      const confirmCall = calls.find((c) => c.method === 'POST' && c.url.includes('/confirm'))
      expect(confirmCall?.url).toContain('/discrepancies/71/confirm')
      expect(confirmCall?.url).toContain('account=musetest')
      expect(maybeTestId('oms-inbound-row-confirm-shortage-71')).toBeNull()
      expect(wrapper.text()).toContain('待补收（队列中）')
      expect(maybeTestId('oms-inbound-detail-error')).toBeNull()
    })

    it('差异确认 409：服务层原文落详情错误区、按钮保留可重试', async () => {
      stubBackend({ confirmFails: true })
      await mountPage(InboundView)
      await settle()
      await selectRowByText('IB2612090001')
      byTestId('oms-inbound-row-confirm-shortage-71').click()
      await settle()
      const error = maybeTestId('oms-inbound-detail-error')
      expect(error?.textContent).toContain('差异确认失败')
      expect(error?.textContent).toContain('差异记录已处理，不可重复确认')
      expect(maybeTestId('oms-inbound-row-confirm-shortage-71')).not.toBeNull()
    })

    it('建单回执 DRAFT 不回归：列表重查见新单、提交→待审核、取消→取消中', async () => {
      const { calls } = stubBackend()
      const wrapper = await mountPage(InboundView)
      await settle()
      await createOrderViaDialog('MUSETEST-IN-REAL-3')
      const post = calls.find(
        (c) => c.method === 'POST' && c.url.endsWith('/inbound-orders?account=musetest'),
      )
      expect(post?.body).toMatchObject({
        customerId: 11,
        warehouseId: 21,
        loadingType: null,
        trackingNo: 'MUSETEST-IN-REAL-3',
        lines: [{ productId: 31, forecastQty: 1 }],
      })
      const rows = tableRowTexts()
      expect(rows[0]).toContain('IB2612090043')
      expect(rows[0]).toContain('新建')
      await selectRowByText('IB2612090043')
      expect(maybeTestId('oms-inbound-detail-submit')).not.toBeNull()
      byTestId('oms-inbound-detail-submit').click()
      await settle()
      expect(wrapper.text()).toContain('待审核')
      byTestId('oms-inbound-detail-cancel').click()
      await settle()
      expect(wrapper.text()).toContain('取消中')
    })

    it('列表回读失败：后端原文落列表错误区，不以空列表冒充成功', async () => {
      stubBackend({ listFails: true })
      await mountPage(InboundView)
      await settle()
      const error = maybeTestId('oms-inbound-list-error')
      expect(error?.textContent).toContain('列表回读失败')
      expect(error?.textContent).toContain('账号不存在: musetest')
    })
  },
)
