import { describe, expect, it, vi } from 'vitest'
import {
  assignOmpTicket,
  closeOmsTicket,
  createMockTicket,
  createOmpTicket,
  createOmsTicket,
  getApiClient,
  getOmpGlobalOrder,
  getOmpTicket,
  getOmsTicket,
  getWmsTicket,
  globalOrderRowFromDto,
  isWorkTicketTerminal,
  listOmpTickets,
  listOmsTickets,
  listWmsTickets,
  MOCK_WORK_TICKETS,
  processWmsReturnDefectiveLines,
  queryMockTickets,
  replyMockTicket,
  replyOmpTicket,
  replyOmsTicket,
  replyWmsTicket,
  transitionMockTicket,
  transitionOmpTicket,
  transitionWmsTicket,
  workTicketCategoryLabel,
  workTicketStatusLabel,
  WORK_TICKET_TRANSITIONS,
} from '../index'

/**
 * 深挖三十六轮·shared（§127 接续 + backend §156）：工单三端端点
 * （OMP v1.0.61 / OMS v1.0.42 / WMS v1.0.33）逐字路径/载荷、状态机
 * 标签与合法流转、mock 本地同语义、全局订单 TICKET 页签映射、
 * 次品逐行批量处置端点。先红后绿。
 */
function stubFetch(data: unknown, calls: Array<{ url: string; method: string; body?: string }>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
      return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }),
  )
}

describe('deep-sweep36 工单三端端点', () => {
  it('OMS 建单/列表/详情/回复/关闭逐字路径与载荷（account 定归属）', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ items: [], total: 0, page: 0, size: 10 }, calls)
    try {
      const client = getApiClient()
      await createOmsTicket(client, 'devcust', {
        warehouseId: 22,
        category: 'FEE',
        priority: 'HIGH',
        title: '费用疑问',
        description: '出库费偏高',
        relatedDocNo: 'OB1',
      })
      await listOmsTickets(client, 'devcust', { status: 'OPEN', page: 0, size: 10 })
      await getOmsTicket(client, 'devcust', 7)
      await replyOmsTicket(client, 'devcust', 7, '补充说明')
      await closeOmsTicket(client, 'devcust', 7)
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/oms/tickets?account=devcust')
    expect(calls[0].method).toBe('POST')
    expect(JSON.parse(calls[0].body ?? '{}')).toEqual({
      warehouseId: 22,
      category: 'FEE',
      priority: 'HIGH',
      title: '费用疑问',
      description: '出库费偏高',
      relatedDocNo: 'OB1',
    })
    expect(calls[1].url).toContain('/api/oms/tickets?')
    expect(calls[1].url).toContain('account=devcust')
    expect(calls[1].url).toContain('status=OPEN')
    expect(calls[2].url).toContain('/api/oms/tickets/7?account=devcust')
    expect(calls[3].url).toContain('/api/oms/tickets/7/replies?account=devcust')
    expect(JSON.parse(calls[3].body ?? '{}')).toEqual({ content: '补充说明' })
    expect(calls[4].url).toContain('/api/oms/tickets/7/close?account=devcust')
    expect(calls[4].method).toBe('POST')
  })

  it('OMP 监管列表/代建/详情/分派/回复/状态逐字路径与载荷', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ items: [], total: 0, page: 0, size: 10 }, calls)
    try {
      const client = getApiClient()
      await listOmpTickets(client, {
        status: 'IN_PROGRESS',
        customerId: 11,
        warehouseId: 22,
        keyword: 'WO1',
        page: 0,
        size: 10,
      })
      await createOmpTicket(client, { customerId: 11, title: '代建工单' })
      await getOmpTicket(client, 7)
      await assignOmpTicket(client, 7, 'ops01')
      await replyOmpTicket(client, 7, '已收到')
      await transitionOmpTicket(client, 7, 'RESOLVED', '已核实无误')
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/omp/tickets?')
    expect(calls[0].url).toContain('status=IN_PROGRESS')
    expect(calls[0].url).toContain('customerId=11')
    expect(calls[0].url).toContain('keyword=WO1')
    expect(JSON.parse(calls[1].body ?? '{}')).toEqual({ customerId: 11, title: '代建工单' })
    expect(calls[2].url).toContain('/api/omp/tickets/7')
    expect(calls[3].url).toContain('/api/omp/tickets/7/assign')
    expect(JSON.parse(calls[3].body ?? '{}')).toEqual({ assignee: 'ops01' })
    expect(calls[4].url).toContain('/api/omp/tickets/7/replies')
    expect(calls[5].url).toContain('/api/omp/tickets/7/status')
    expect(JSON.parse(calls[5].body ?? '{}')).toEqual({
      status: 'RESOLVED',
      resolution: '已核实无误',
    })
  })

  it('WMS 本仓列表/详情/回复/状态逐字路径（warehouseId 必带）', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ items: [], total: 0, page: 0, size: 10 }, calls)
    try {
      const client = getApiClient()
      await listWmsTickets(client, 22, { status: 'OPEN', page: 0, size: 10 })
      await getWmsTicket(client, 22, 7)
      await replyWmsTicket(client, 22, 7, '仓内已核查')
      await transitionWmsTicket(client, 22, 7, 'WAITING_CUSTOMER')
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/wms/tickets?')
    expect(calls[0].url).toContain('warehouseId=22')
    expect(calls[0].url).toContain('status=OPEN')
    expect(calls[1].url).toContain('/api/wms/tickets/7?warehouseId=22')
    expect(calls[2].url).toContain('/api/wms/tickets/7/replies?warehouseId=22')
    expect(JSON.parse(calls[2].body ?? '{}')).toEqual({ content: '仓内已核查' })
    expect(calls[3].url).toContain('/api/wms/tickets/7/status?warehouseId=22')
    expect(JSON.parse(calls[3].body ?? '{}')).toEqual({ status: 'WAITING_CUSTOMER' })
  })

  it('状态机标签/合法流转/终态与后端 TRANSITIONS 逐字对齐', () => {
    expect(workTicketStatusLabel('OPEN')).toBe('待处理')
    expect(workTicketStatusLabel('WAITING_CUSTOMER')).toBe('待客户回复')
    expect(workTicketStatusLabel('UNKNOWN_X')).toBe('UNKNOWN_X')
    expect(workTicketCategoryLabel('FEE')).toBe('费用')
    expect(WORK_TICKET_TRANSITIONS.OPEN).toEqual(['IN_PROGRESS', 'WAITING_CUSTOMER', 'CANCELLED'])
    expect(WORK_TICKET_TRANSITIONS.RESOLVED).toEqual(['CLOSED', 'IN_PROGRESS'])
    expect(WORK_TICKET_TRANSITIONS.CLOSED).toEqual([])
    expect(isWorkTicketTerminal('CLOSED')).toBe(true)
    expect(isWorkTicketTerminal('CANCELLED')).toBe(true)
    expect(isWorkTicketTerminal('RESOLVED')).toBe(false)
  })

  it('mock 本地同语义：建单/筛选分页/回复自动流转/非法流转拒绝/解决须结论', () => {
    const created = createMockTicket(
      { title: '本地工单', category: 'GENERAL', priority: 'NORMAL' },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING', source: 'OMS' },
    )
    expect(created.docNo).toMatch(/^WO/)
    expect(created.status).toBe('OPEN')
    const page = queryMockTickets({ status: 'OPEN', keyword: '本地工单' }, 0, 10)
    expect(page.items.some((t) => t.id === created.id)).toBe(true)
    // 运营回复 OPEN → IN_PROGRESS
    replyMockTicket(created.id, 'OMP', 'ops01', '已收到，处理中')
    expect(MOCK_WORK_TICKETS.find((t) => t.id === created.id)?.status).toBe('IN_PROGRESS')
    // 非法流转拒绝（IN_PROGRESS 不可直达 CLOSED）
    expect(() => transitionMockTicket(created.id, 'CLOSED')).toThrow()
    // 解决须结论
    expect(() => transitionMockTicket(created.id, 'RESOLVED')).toThrow()
    transitionMockTicket(created.id, 'RESOLVED', '已解决')
    // 客户回复不改变 RESOLVED；关闭后终态不可回复
    transitionMockTicket(created.id, 'CLOSED')
    expect(() => replyMockTicket(created.id, 'OMS', 'devcust', '再问一句')).toThrow()
  })

  it('全局订单 TICKET 页签映射：状态/类别/关联单号/标题', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ items: [], total: 0, page: 0, size: 10 }, calls)
    try {
      await getOmpGlobalOrder(getApiClient(), 'TICKET', 7)
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/omp/global-orders/TICKET/7')
    const row = globalOrderRowFromDto({
      kind: 'TICKET',
      id: 7,
      docNo: 'WO7',
      customerId: 11,
      customerCode: '5PAE001',
      warehouseId: 22,
      warehouseCode: 'MUSEZIYING',
      status: 'OPEN',
      secondaryStatus: 'FEE',
      trackingNo: 'OB1',
      routingCarrier: null,
      routingZone: null,
      routingTrace: '费用疑问',
      createdAt: '2026-12-26T00:00:00Z',
      updatedAt: null,
    })
    expect(row.statusLabel).toBe('待处理')
    expect(row.secondaryStatusLabel).toBe('费用')
    expect(row.trackingNo).toBe('OB1')
    expect(row.routingTrace).toBe('费用疑问')
  })

  it('次品逐行批量处置逐字路径与载荷（整批原子）', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ id: 9, docNo: 'RT9', status: 'PROCESSED' }, calls)
    try {
      await processWmsReturnDefectiveLines(getApiClient(), 9, [
        { lineId: 3, dispositionCode: 'DEFECTIVE_PUTAWAY', locationId: 201 },
        { lineId: 4, dispositionCode: 'REPAIR_RETURN', destination: '商家仓' },
      ])
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/wms/return-orders/9/process-defective-lines')
    expect(calls[0].method).toBe('POST')
    expect(JSON.parse(calls[0].body ?? '{}')).toEqual({
      lines: [
        { lineId: 3, dispositionCode: 'DEFECTIVE_PUTAWAY', locationId: 201 },
        { lineId: 4, dispositionCode: 'REPAIR_RETURN', destination: '商家仓' },
      ],
    })
  })
})
