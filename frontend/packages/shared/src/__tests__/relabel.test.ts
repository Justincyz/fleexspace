import { describe, expect, it, vi } from 'vitest'
import {
  completeWmsRelabelWork,
  createApiClient,
  createWmsRelabelWorkRecord,
  getOmsRelabelWorkRecord,
  listOmsRelabelWorkRecords,
  listWmsRelabelWorkRecords,
  listWmsRelabelWorkRecordsByReturnOrder,
  pickWmsRelabelWork,
  startWmsRelabelWork,
  type FetchFn,
  type RelabelWorkRecordDto,
} from '../api'
import {
  completeRelabelWorkLocal,
  createRelabelWorkRecordLocal,
  getOmsRelabelWorkRecordLocal,
  hasOpenRelabelWorkForLineLocal,
  listOmsRelabelWorkRecordsLocal,
  listWmsRelabelWorkRecordsLocal,
  MOCK_OMS_RETURN_ORDERS,
  MOCK_RELABEL_WORK_RECORDS,
  pickRelabelWorkLocal,
  relabelActualQtyLocal,
  relabelWorkStatusLabel,
  startRelabelWorkLocal,
  type RelabelWorkRecordLocal,
} from '../inbound'

/**
 * 换标作业记录面单测（换标工作记录落点包 2026-12-10，契约 WMS v1.0.20 /
 * OMS v1.0.21，后端 RelabelWorkService）：
 * - real 九端点路径/参数逐字（WMS 队列/建单/详情/按单回查/三推进、OMS
 *   客户只读两面 account 下发）；
 * - mock 本地规则与后端 RelabelWorkService 逐条同源——建单守卫（已结束
 *   清点/行属单/正品未处理/计划件数上下界/同行唯一未完成作业）、状态机
 *   不许跳步、完成实际件数上下界、实际件数合计（计费触发量）、OMS 客户
 *   定界（他人记录列表不出现、详情回 null 不泄露）。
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

const RECORD_DTO: RelabelWorkRecordDto = {
  id: 9001,
  docNo: 'FRST00009001',
  returnOrderId: 501,
  returnLineId: 5011,
  customerId: 7,
  warehouseId: 1,
  productId: 31,
  newFnsku: 'X002RELABEL1',
  newFnskuBarcode: 'X002RELABEL1',
  plannedQty: 2,
  completedQty: 0,
  status: 'PROCESSING',
  createdBy: 'wms-operator',
  updatedBy: 'wms-operator',
  createdAt: '2026-12-08T03:00:00Z',
  updatedAt: '2026-12-08T03:30:00Z',
}

function stubClient(responses: Response[]) {
  const fetchFn = vi.fn<FetchFn>(async () => {
    const next = responses.shift()
    if (!next) throw new Error('未预置响应')
    return next
  })
  const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
  return { client, fetchFn }
}

function calledUrl(fetchFn: ReturnType<typeof vi.fn<FetchFn>>): string {
  const call = fetchFn.mock.calls[0]
  if (!call) throw new Error('未发出请求')
  return String(call[0])
}

describe('换标作业记录 real 端点', () => {
  it('WMS 队列：warehouseId 必填 + status 筛选逐字', async () => {
    const { client, fetchFn } = stubClient([jsonResponse(ok([RECORD_DTO]))])
    const rows = await listWmsRelabelWorkRecords(client, { warehouseId: 1, status: 'PENDING' })
    expect(rows).toHaveLength(1)
    expect(calledUrl(fetchFn)).toBe(
      'http://api.test/api/wms/relabel-work-records?warehouseId=1&status=PENDING',
    )
  })

  it('WMS 建单/推进/完成/按单回查路径逐字', async () => {
    const { client, fetchFn } = stubClient([
      jsonResponse(ok(RECORD_DTO)),
      jsonResponse(ok(RECORD_DTO)),
      jsonResponse(ok(RECORD_DTO)),
      jsonResponse(ok(RECORD_DTO)),
      jsonResponse(ok([RECORD_DTO])),
    ])
    await createWmsRelabelWorkRecord(client, {
      returnOrderId: 501,
      returnLineId: 5011,
      plannedQty: 2,
      newFnsku: 'X002RELABEL1',
    })
    expect(calledUrl(fetchFn)).toBe('http://api.test/api/wms/relabel-work-records')
    await startWmsRelabelWork(client, 9001)
    expect(String(fetchFn.mock.calls[1]?.[0])).toBe(
      'http://api.test/api/wms/relabel-work-records/9001/start',
    )
    await pickWmsRelabelWork(client, 9001)
    expect(String(fetchFn.mock.calls[2]?.[0])).toBe(
      'http://api.test/api/wms/relabel-work-records/9001/pick',
    )
    await completeWmsRelabelWork(client, 9001, 2)
    expect(String(fetchFn.mock.calls[3]?.[0])).toBe(
      'http://api.test/api/wms/relabel-work-records/9001/complete',
    )
    await listWmsRelabelWorkRecordsByReturnOrder(client, 501)
    expect(String(fetchFn.mock.calls[4]?.[0])).toBe(
      'http://api.test/api/wms/relabel-work-records/by-return-order/501',
    )
  })

  it('OMS 只读两面：account 下发逐字', async () => {
    const { client, fetchFn } = stubClient([
      jsonResponse(ok([RECORD_DTO])),
      jsonResponse(ok(RECORD_DTO)),
    ])
    await listOmsRelabelWorkRecords(client, 'devcust')
    expect(calledUrl(fetchFn)).toBe('http://api.test/api/oms/relabel-work-records?account=devcust')
    await getOmsRelabelWorkRecord(client, 'devcust', 9001)
    expect(String(fetchFn.mock.calls[1]?.[0])).toBe(
      'http://api.test/api/oms/relabel-work-records/9001?account=devcust',
    )
  })
})

describe('换标作业本地规则（与 RelabelWorkService 同源）', () => {
  const seed = () => MOCK_RELABEL_WORK_RECORDS.map((r) => ({ ...r }))
  const countedOrder = () => {
    const order = MOCK_OMS_RETURN_ORDERS.find((o) => o.id === 501)
    if (!order) throw new Error('演示单 501 缺失')
    return order
  }

  it('状态中文名与页签逐值对齐', () => {
    expect(relabelWorkStatusLabel('PENDING')).toBe('待处理')
    expect(relabelWorkStatusLabel('TO_PICK')).toBe('待拣货')
    expect(relabelWorkStatusLabel('PROCESSING')).toBe('处理中')
    expect(relabelWorkStatusLabel('COMPLETED')).toBe('已处理')
  })

  it('队列按仓 + 状态筛选；实际件数合计只计已完成记录', () => {
    const records = seed()
    expect(listWmsRelabelWorkRecordsLocal(records, 1)).toHaveLength(3)
    expect(listWmsRelabelWorkRecordsLocal(records, 1, 'COMPLETED')).toHaveLength(1)
    expect(listWmsRelabelWorkRecordsLocal(records, 2)).toHaveLength(0)
    expect(relabelActualQtyLocal(records, 504)).toBe(3)
    expect(relabelActualQtyLocal(records, 501)).toBe(0)
    expect(hasOpenRelabelWorkForLineLocal(records, 5011)).toBe(true)
    expect(hasOpenRelabelWorkForLineLocal(records, 5041)).toBe(false)
  })

  it('建单守卫：同行已有未完成作业回后端原文', () => {
    const result = createRelabelWorkRecordLocal(seed(), {
      order: countedOrder(),
      lineId: 5011,
      customerId: 7,
      warehouseId: 1,
      plannedQty: 1,
      nextId: 9100,
      docNo: 'FRST00009100',
      nowIso: '2026-12-10T00:00:00Z',
    })
    expect(result.ok).toBe(false)
    expect(result.message).toBe('该行已有未完成的换标作业记录')
  })

  it('建单守卫：计划件数超清点正品数 / 未清点单逐条拦截', () => {
    const records = seed().filter((r) => r.returnLineId !== 5011)
    const over = createRelabelWorkRecordLocal(records, {
      order: countedOrder(),
      lineId: 5011,
      customerId: 7,
      warehouseId: 1,
      plannedQty: 3,
      nextId: 9100,
      docNo: 'FRST00009100',
      nowIso: '2026-12-10T00:00:00Z',
    })
    expect(over.ok).toBe(false)
    expect(over.message).toBe('计划换标件数不得超过清点正品数 2')
    const uncounted = MOCK_OMS_RETURN_ORDERS.find((o) => o.status !== 'COUNTED')
    if (!uncounted) throw new Error('演示单集缺未清点单')
    const blocked = createRelabelWorkRecordLocal(records, {
      order: uncounted,
      lineId: uncounted.lines[0]?.id ?? 0,
      customerId: 7,
      warehouseId: 1,
      plannedQty: 1,
      nextId: 9101,
      docNo: 'FRST00009101',
      nowIso: '2026-12-10T00:00:00Z',
    })
    expect(blocked.ok).toBe(false)
    expect(blocked.message).toBe('退件单未完成清点，不可建立换标作业')
  })

  it('状态机全链 + 不许跳步 + 完成件数上下界', () => {
    const base: RelabelWorkRecordLocal[] = [
      { ...MOCK_RELABEL_WORK_RECORDS[0]!, id: 9200, status: 'PENDING', plannedQty: 2 },
    ]
    const skip = pickRelabelWorkLocal(base, 9200, '2026-12-10T00:00:00Z')
    expect(skip.ok).toBe(false)
    const started = startRelabelWorkLocal(base, 9200, '2026-12-10T00:01:00Z')
    expect(started.record?.status).toBe('TO_PICK')
    const picked = pickRelabelWorkLocal(
      [started.record as RelabelWorkRecordLocal],
      9200,
      '2026-12-10T00:02:00Z',
    )
    expect(picked.record?.status).toBe('PROCESSING')
    const over = completeRelabelWorkLocal(
      [picked.record as RelabelWorkRecordLocal],
      9200,
      3,
      '2026-12-10T00:03:00Z',
    )
    expect(over.ok).toBe(false)
    expect(over.message).toBe('实际换标件数须在 0 ~ 计划件数 2 之间')
    const done = completeRelabelWorkLocal(
      [picked.record as RelabelWorkRecordLocal],
      9200,
      0,
      '2026-12-10T00:03:00Z',
    )
    expect(done.ok).toBe(true)
    expect(done.record?.status).toBe('COMPLETED')
    expect(done.record?.completedQty).toBe(0)
  })

  it('OMS 客户定界：他人记录列表不出现、详情回 null', () => {
    const records = seed()
    const mine = listOmsRelabelWorkRecordsLocal(records, 7)
    expect(mine.map((r) => r.id)).toEqual([9002, 9001])
    expect(getOmsRelabelWorkRecordLocal(records, 7, 9003)).toBeNull()
    expect(getOmsRelabelWorkRecordLocal(records, 8, 9003)?.docNo).toBe('FRST00009003')
  })
})
