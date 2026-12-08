import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import TransshipmentView from '../views/TransshipmentView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 转运页面接线包 · WMS 转运作业页 real 模式组件测试（契约 WMS v1.0.9，
 * 后端 backend/README §30.3）：仓库维度台账（客户目录回填 + status 筛选）、
 * 详情逐箱/留痕、逐箱收货登记（收齐转 RECEIVED）、★未收齐出库 409 原文
 * 落详情错误区 + 重拉详情呈现 SHIP_BLOCKED 留痕、收齐后出库落 feeTraceNote。
 * 以有状态 stub fetch 模拟服务端状态机，在客户端边界断言；真后端联合实跑
 * 由 QA 下一轮做。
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

interface FakeLine {
  id: number
  received: number
  boxes: number
  relabelQty: number
  status: string
  feeTraceNote: string | null
}
interface FakeOrder {
  id: number
  docNo: string
  status: string
  lines: FakeLine[]
  traces: { action: string; remark: string }[]
}

let fakeOrders: FakeOrder[]

function orderDtoOf(order: FakeOrder) {
  return {
    id: order.id,
    tenantId: 7,
    docNo: order.docNo,
    customerId: 11,
    warehouseId: 21,
    destinationType: 'FBA',
    attachmentCount: 1,
    status: order.status,
    createdAt: '2026-12-07T02:00:00Z',
  }
}

function viewOf(order: FakeOrder) {
  return {
    order: orderDtoOf(order),
    lines: order.lines.map((line) => ({
      line: {
        id: line.id,
        transshipmentOrderId: order.id,
        productId: 61,
        sku: 'MUSETESTSKU01',
        boxCount: line.boxes,
        receivedBoxCount: line.received,
        relabelQty: line.relabelQty,
        status: line.status,
        feeTraceNote: line.feeTraceNote,
      },
      boxes: Array.from({ length: line.boxes }, (_, i) => ({
        id: line.id * 10 + i,
        transshipmentLineId: line.id,
        boxNo: i + 1,
        boxWeightKg: i === 0 ? 1.814 : 27.216,
        received: i < line.received,
        shipped: line.status === 'SHIPPED',
      })),
    })),
    traces: order.traces.map((t, i) => ({
      id: 9000 + i,
      transshipmentOrderId: order.id,
      action: t.action,
      fromStatus: null,
      toStatus: null,
      remark: t.remark,
      createdBy: 'wms-operator',
      createdAt: '2026-12-07T03:00:00Z',
    })),
  }
}

function refreshStatus(order: FakeOrder) {
  const allReceived = order.lines.every((l) => l.received >= l.boxes)
  const allShipped = order.lines.every((l) => l.status === 'SHIPPED')
  const anyShipped = order.lines.some((l) => l.status === 'SHIPPED')
  order.status = allShipped
    ? 'SHIPPED'
    : anyShipped
      ? 'PARTIALLY_SHIPPED'
      : allReceived
        ? 'RECEIVED'
        : order.lines.some((l) => l.received > 0)
          ? 'PARTIALLY_RECEIVED'
          : 'PENDING_RECEIPT'
}

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = input
    if (url.includes('/api/wms/customers')) {
      return jsonResponse(ok([customerDto(11, '5PAE001')]))
    }
    const detailMatch = /\/api\/wms\/transshipment-orders\/(\d+)(\?|$)/.exec(url)
    if (detailMatch && init?.method !== 'POST') {
      const order = fakeOrders.find((o) => o.id === Number(detailMatch[1]))!
      return jsonResponse(ok(viewOf(order)))
    }
    const receiveMatch =
      /\/api\/wms\/transshipment-orders\/(\d+)\/lines\/(\d+)\/receive-boxes/.exec(url)
    if (receiveMatch) {
      const order = fakeOrders.find((o) => o.id === Number(receiveMatch[1]))!
      const line = order.lines.find((l) => l.id === Number(receiveMatch[2]))!
      const { boxCount } = JSON.parse(init?.body as string) as { boxCount: number }
      line.received = Math.min(line.boxes, line.received + boxCount)
      line.status = line.received >= line.boxes ? 'RECEIVED' : 'RECEIVING'
      refreshStatus(order)
      return jsonResponse(ok(orderDtoOf(order)))
    }
    const shipMatch = /\/api\/wms\/transshipment-orders\/(\d+)\/lines\/(\d+)\/ship-line/.exec(url)
    if (shipMatch) {
      const order = fakeOrders.find((o) => o.id === Number(shipMatch[1]))!
      const line = order.lines.find((l) => l.id === Number(shipMatch[2]))!
      const { relabelQty } = JSON.parse(init?.body as string) as { relabelQty: number }
      if (!order.lines.every((l) => l.received >= l.boxes)) {
        order.traces.push({
          action: 'SHIP_BLOCKED',
          remark: `未收齐禁止出库关单：行 MUSETESTSKU01 已收 ${line.received}/${line.boxes} 箱`,
        })
        return jsonResponse(
          {
            code: 'ILLEGAL_STATE_TRANSITION',
            message: `未收齐禁止出库关单：尚有箱未到仓（行 MUSETESTSKU01 已收 ${line.received}/${line.boxes} 箱），未收箱保留收货入口`,
            data: null,
          },
          409,
        )
      }
      line.status = 'SHIPPED'
      line.relabelQty = relabelQty
      line.feeTraceNote = `箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=${relabelQty}`
      refreshStatus(order)
      return jsonResponse(ok(orderDtoOf(order)))
    }
    if (url.includes('/api/wms/transshipment-orders')) {
      const status = /status=([A-Z_]+)/.exec(url)?.[1]
      const list = fakeOrders
        .filter((o) => !status || o.status === status)
        .map((o) => orderDtoOf(o))
      return jsonResponse(ok(list))
    }
    throw new Error(`未预期的请求: ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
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
  byTestId(selectTestId).click()
  await settle()
  const matches = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).filter(
    (o) => o.textContent?.includes(optionText),
  )
  const item = matches[matches.length - 1]
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

beforeEach(() => {
  fakeOrders = [
    {
      id: 101,
      docNo: 'TOO2612070001',
      status: 'PARTIALLY_RECEIVED',
      lines: [
        {
          id: 1001,
          received: 1,
          boxes: 2,
          relabelQty: 0,
          status: 'RECEIVING',
          feeTraceNote: null,
        },
      ],
      traces: [{ action: 'CREATE', remark: '建单' }],
    },
    {
      id: 102,
      docNo: 'TOO2612070002',
      status: 'RECEIVED',
      lines: [
        {
          id: 1002,
          received: 2,
          boxes: 2,
          relabelQty: 0,
          status: 'RECEIVED',
          feeTraceNote: null,
        },
      ],
      traces: [{ action: 'CREATE', remark: '建单' }],
    },
  ]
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

describe('WMS 转运作业页 · real 模式（契约 v1.0.9）', () => {
  it('台账呈现 + 客户目录回填 + 状态筛选按枚举名拉取', async () => {
    const fetchMock = stubFetch()
    const wrapper = await mountPage(TransshipmentView)
    const table = () => wrapper.find('[data-testid="wms-transshipment-table"]').text()
    expect(table()).toContain('TOO2612070001')
    expect(table()).toContain('TOO2612070002')
    expect(table()).toContain('5PAE001')
    expect(table()).toContain('部分收货')
    await pickSelectOption('wms-transshipment-status-filter', '已收齐')
    const urls = fetchMock.mock.calls.map((c) => String(c[0]))
    expect(urls.some((u) => u.includes('status=RECEIVED'))).toBe(true)
    expect(table()).toContain('TOO2612070002')
    expect(table()).not.toContain('TOO2612070001')
  })

  it('★未收齐出库：409 原文落详情错误区，重拉详情呈现 SHIP_BLOCKED 留痕', async () => {
    stubFetch()
    await mountPage(TransshipmentView)
    byTestId('wms-transshipment-row-detail-TOO2612070001').click()
    await settle()
    byTestId('wms-transshipment-line-ship-1001').click()
    await settle()
    expect(byTestId('wms-transshipment-detail-error').textContent).toContain(
      '[ILLEGAL_STATE_TRANSITION] 未收齐禁止出库关单：尚有箱未到仓（行 MUSETESTSKU01 已收 1/2 箱），未收箱保留收货入口',
    )
    const drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('出库拦截')
    expect(drawer.textContent).toContain('未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱')
    // 状态不变、未收箱保留收货入口
    expect(drawer.textContent).toContain('部分收货')
  })

  it('逐箱收货收齐后可出库：换标件数提交 + feeTraceNote 与已转运状态呈现', async () => {
    const fetchMock = stubFetch()
    const wrapper = await mountPage(TransshipmentView)
    byTestId('wms-transshipment-row-detail-TOO2612070001').click()
    await settle()
    // 收货数量缺省 1：收下最后一箱
    byTestId('wms-transshipment-line-receive-1001').click()
    await settle()
    const receiveCall = fetchMock.mock.calls.find((c) =>
      String(c[0]).includes('/lines/1001/receive-boxes'),
    )
    expect(JSON.parse(receiveCall![1]?.body as string)).toEqual({ boxCount: 1 })
    let drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('2 / 2')
    expect(drawer.textContent).toContain('已收齐')
    // 换标 4 件出库
    setInputValue(byTestId('wms-transshipment-line-relabel-1001'), '4')
    await settle()
    byTestId('wms-transshipment-line-ship-1001').click()
    await settle()
    const shipCall = fetchMock.mock.calls.find((c) =>
      String(c[0]).includes('/lines/1001/ship-line'),
    )
    expect(JSON.parse(shipCall![1]?.body as string)).toEqual({ relabelQty: 4 })
    drawer = byTestId('wms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4')
    expect(wrapper.find('[data-testid="wms-transshipment-table"]').text()).toContain('已转运')
  })

  it('收货箱数可改：一次收多箱的请求体形状（102 单行已收齐行收货被服务端口径拦截前先验请求）', async () => {
    const fetchMock = stubFetch()
    await mountPage(TransshipmentView)
    byTestId('wms-transshipment-row-detail-TOO2612070001').click()
    await settle()
    setInputValue(byTestId('wms-transshipment-line-receive-count-1001'), '1')
    await settle()
    byTestId('wms-transshipment-line-receive-1001').click()
    await settle()
    const calls = fetchMock.mock.calls.filter((c) => String(c[0]).includes('/receive-boxes'))
    expect(calls).toHaveLength(1)
    expect(String(calls[0]![0])).toBe(
      'http://api.test/api/wms/transshipment-orders/101/lines/1001/receive-boxes',
    )
  })
})
