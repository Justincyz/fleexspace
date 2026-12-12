import { describe, expect, it, vi } from 'vitest'
import {
  auditOmpBill,
  billFromDto,
  billableDocumentFromDto,
  completeWmsTransfer,
  createApiClient,
  createWmsTransfer,
  discardOmpBill,
  exportOmpBill,
  generateOmpBill,
  listOmpBillDocuments,
  listOmpBillableDocuments,
  listOmpBills,
  transferOrderFromDto,
  writeOffOmpBill,
  type FetchFn,
} from '../api'
import {
  isTransferTargetLocation,
  MOCK_ADJUSTABLE_ROWS,
  transferInventoryLocal,
  type AdjustableInventoryRow,
} from '../inbound'

/**
 * D-49-01 / D-49-02 修复 · shared 层单测（2026-12-12，QA 第 49 轮 S2）：
 * - 移库：目标库位可选口径（启用且非系统虚拟位）、本地规则守卫与后端
 *   InventoryService.createTransfer 同序同文案、跨质量区属性转换与总量
 *   守恒、两段 REST 路径/载荷逐字、移库单目录回填映射。
 * - 账单：契约端点组路径/载荷逐字（可出账/生成/列表/内单/审核/核销/
 *   废弃/导出）、Bill/FeeDocument DTO → 页面形状映射（金额 6 位串、
 *   客户代码回填、未命中回落数值 ID 不臆造）。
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

function stubClient(handler: (url: string, init?: RequestInit) => unknown) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) =>
    jsonResponse(ok(handler(String(input), init))),
  ) as unknown as FetchFn
  const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
  return { client, fetchFn: fetchFn as unknown as ReturnType<typeof vi.fn> }
}

const rows = (): AdjustableInventoryRow[] => MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r }))
const ctx = { nextOrderId: 9, nextRowId: 99, nowMs: 1765000000000 }

describe('移库目标库位可选口径（TC-WP03-006 选择器腿）', () => {
  it('只列启用库位、排除系统虚拟位（real systemVirtual / mock system 两形同判）', () => {
    expect(isTransferTargetLocation({ enabled: true, systemVirtual: false })).toBe(true)
    expect(isTransferTargetLocation({ enabled: true, systemVirtual: true })).toBe(false)
    expect(isTransferTargetLocation({ enabled: false, systemVirtual: false })).toBe(false)
    expect(isTransferTargetLocation({ enabled: true, system: true })).toBe(false)
    expect(isTransferTargetLocation({ enabled: true })).toBe(true)
  })
})

describe('移库本地规则（mock，与后端守卫同序同文案）', () => {
  it('qty ≤ 0 先于源行查找拦截', () => {
    const res = transferInventoryLocal(
      rows(),
      { fromInventoryId: 999, toLocationCode: 'MUSEKW02', toZoneType: '次品区', qty: 0 },
      ctx,
    )
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('移库数量必须为正: 0')
  })

  it('源行不存在回 NOT_FOUND 原文', () => {
    const res = transferInventoryLocal(
      rows(),
      { fromInventoryId: 999, toLocationCode: 'MUSEKW02', toZoneType: '次品区', qty: 1 },
      ctx,
    )
    expect(res.code).toBe('NOT_FOUND')
    expect(res.message).toBe('库存行不存在: 999')
  })

  it('可用不足回 INSUFFICIENT_STOCK 原文（锁定量不可移）', () => {
    const res = transferInventoryLocal(
      rows(),
      { fromInventoryId: 1, toLocationCode: 'MUSEKW02', toZoneType: '次品区', qty: 99 },
      ctx,
    )
    expect(res.code).toBe('INSUFFICIENT_STOCK')
    expect(res.message).toBe('源行可用库存不足：可用 7，需 99')
  })

  it('正品区 → 次品区移库即属性转换：源行扣减、目标次品行并入、总量守恒', () => {
    const before = rows().reduce((s, r) => s + r.qtyTotal, 0)
    const res = transferInventoryLocal(
      rows(),
      { fromInventoryId: 1, toLocationCode: 'MUSEKW02', toZoneType: '次品区', qty: 3 },
      ctx,
    )
    expect(res.ok).toBe(true)
    expect(res.order?.fromQuality).toBe('POSITIVE')
    expect(res.order?.toQuality).toBe('DEFECTIVE')
    expect(res.order?.status).toBe('COMPLETED')
    const source = res.rows?.find((r) => r.id === 1)
    expect(source?.qtyTotal).toBe(4)
    expect(source?.qtyAvailable).toBe(4)
    // 目标已有同批次次品行（id 2，批次不同则新建）——批次随货走不合并异批次
    const target = res.rows?.find(
      (r) =>
        r.locationCode === 'MUSEKW02' && r.quality === 'DEFECTIVE' && r.batchNo === '2026-12-04',
    )
    expect(target?.qtyTotal).toBe(4)
    expect(res.rows?.reduce((s, r) => s + r.qtyTotal, 0)).toBe(before)
  })

  it('real 目录 zoneType 枚举名同判（DEFECTIVE → 次品、POSITIVE → 正品）', () => {
    const res = transferInventoryLocal(
      rows(),
      { fromInventoryId: 2, toLocationCode: 'MUSEKW01', toZoneType: 'POSITIVE', qty: 1 },
      ctx,
    )
    expect(res.ok).toBe(true)
    expect(res.order?.fromQuality).toBe('DEFECTIVE')
    expect(res.order?.toQuality).toBe('POSITIVE')
  })
})

describe('移库两段 REST（契约 WMS）', () => {
  it('创建/完成路径与载荷逐字，移库单目录回填', async () => {
    const dto = {
      id: 55,
      fromInventoryId: 1,
      toLocationId: 102,
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      batchNo: '2026-12-04',
      expiryDate: null,
      fromQuality: 'POSITIVE',
      toQuality: 'DEFECTIVE',
      qty: 2,
      status: 'IN_TRANSIT',
      docNo: null,
    }
    const { client, fetchFn } = stubClient((url) =>
      url.endsWith('/complete') ? { ...dto, status: 'COMPLETED' } : dto,
    )
    const created = await createWmsTransfer(client, {
      fromInventoryId: 1,
      toLocationId: 102,
      qty: 2,
      docNo: null,
    })
    const completed = await completeWmsTransfer(client, created.id)
    const calls = fetchFn.mock.calls.map((c) => [String(c[0]), c[1] as RequestInit])
    expect(calls[0]?.[0]).toBe('http://api.test/api/wms/inventory/transfers')
    expect(JSON.parse(String(calls[0]?.[1]?.body))).toEqual({
      fromInventoryId: 1,
      toLocationId: 102,
      qty: 2,
      docNo: null,
    })
    expect(calls[1]?.[0]).toBe('http://api.test/api/wms/inventory/transfers/55/complete')
    const record = transferOrderFromDto(completed, {
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
      locationCodeById: new Map([[102, 'DEVWH01-KW02']]),
    })
    expect(record.toLocationCode).toBe('DEVWH01-KW02')
    expect(record.customerCode).toBe('5PAE001')
    expect(record.sku).toBe('MUSETESTSKU01')
    expect(record.status).toBe('COMPLETED')
    // 目录未命中回落数值 ID，不臆造代码
    expect(transferOrderFromDto(completed, {}).toLocationCode).toBe('102')
  })
})

describe('应收账单契约端点组（D-49-02 real 接线）', () => {
  it('可出账/生成/列表/内单/审核/核销/废弃/导出路径与载荷逐字', async () => {
    const bill = {
      id: 7,
      docNo: 'BL202612120001',
      customerId: 11,
      warehouseId: 21,
      currency: 'USD',
      periodStart: '2026-12-01',
      periodEnd: '2026-12-10',
      totalAmount: 12.5,
      status: 'UNRECONCILED',
      writtenOffAmount: 0,
      createdAt: '2026-12-12T01:00:00Z',
    }
    const { client, fetchFn } = stubClient((url, init) => {
      if (url.includes('/export')) {
        return {
          id: 3,
          type: 'BILL_EXPORT',
          status: 'SUCCESS',
          failureReason: null,
          fileName: 'Bill.xlsx',
        }
      }
      if (init?.method === 'GET') return []
      return bill
    })
    await listOmpBillableDocuments(client, 11)
    await generateOmpBill(client, { customerId: 11, feeDocIds: [101, 102] })
    await listOmpBills(client, 11)
    await listOmpBillDocuments(client, 7)
    await auditOmpBill(client, 7)
    await writeOffOmpBill(client, 7, '12.5')
    await discardOmpBill(client, 7)
    const task = await exportOmpBill(client, 7)
    const calls = fetchFn.mock.calls.map(
      (c) =>
        [
          String(c[0]),
          (c[1] as RequestInit | undefined)?.method ?? 'GET',
          (c[1] as RequestInit | undefined)?.body,
        ] as const,
    )
    expect(calls.map(([u, m]) => `${m} ${u}`)).toEqual([
      'GET http://api.test/api/omp/bills/billable-documents?customerId=11',
      'POST http://api.test/api/omp/bills',
      'GET http://api.test/api/omp/bills?customerId=11',
      'GET http://api.test/api/omp/bills/7/documents',
      'POST http://api.test/api/omp/bills/7/audit',
      'POST http://api.test/api/omp/bills/7/write-off',
      'POST http://api.test/api/omp/bills/7/discard',
      'POST http://api.test/api/omp/bills/7/export',
    ])
    expect(JSON.parse(String(calls[1]?.[2]))).toEqual({ customerId: 11, feeDocIds: [101, 102] })
    expect(JSON.parse(String(calls[5]?.[2]))).toEqual({ amount: 12.5 })
    expect(task.fileName).toBe('Bill.xlsx')
  })

  it('Bill DTO 映射：金额 6 位串、客户代码回填、feeDocNos 缺省空', () => {
    const record = billFromDto(
      {
        id: 7,
        docNo: 'BL202612120001',
        customerId: 11,
        warehouseId: null,
        currency: 'EUR',
        periodStart: '2026-12-01',
        periodEnd: '2026-12-10',
        totalAmount: '12.5',
        status: 'RECONCILING',
        writtenOffAmount: 2,
        createdAt: '2026-12-12T01:00:00Z',
      },
      { customerCodeById: new Map([[11, '5PAE001']]) },
    )
    expect(record.customerCode).toBe('5PAE001')
    expect(record.totalAmount).toBe('12.500000')
    expect(record.writtenOffAmount).toBe('2.000000')
    expect(record.feeDocNos).toEqual([])
    expect(record.createdAtIso).toBe('2026-12-12T01:00:00Z')
  })

  it('可出账费用单 DTO 映射：结算金额与业务日期呈现字段、空值不臆造', () => {
    const record = billableDocumentFromDto(
      {
        id: 101,
        docNo: 'FD-1',
        sourceType: 'OUTBOUND',
        sourceId: 5,
        sourceDocNo: 'OBS1',
        customerId: 11,
        warehouseId: 21,
        totalAmount: 3.25,
        status: 'BILLED',
        businessDate: '2026-12-10',
        currency: 'USD',
        billId: null,
        settlementAmount: 3.25,
        adjusted: false,
        costStatus: 'NOT_CALCULATED',
        costTotalAmount: null,
      },
      { customerCodeById: new Map([[11, '5PAE001']]) },
    )
    expect(record.customerCode).toBe('5PAE001')
    expect(record.settlementAmount).toBe('3.250000')
    expect(record.businessDate).toBe('2026-12-10')
    expect(record.lines).toEqual([])
  })
})
