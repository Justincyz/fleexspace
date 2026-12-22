import { describe, expect, it, vi } from 'vitest'
import {
  cancelOmsOutboundOrder,
  changeOmsOutboundChannel,
  changeOmsOutboundZip,
  createOmpRole,
  feeDocumentFromDto,
  getApiClient,
  listOmpFeeDocuments,
  listOmpFreightSurcharges,
  listOmpFreights,
  trialOmpFreight,
} from '../index'

/**
 * mock-only 页接线：OMP CostReconcile/FreightSetup/Roles/Trial、
 * OMS OutboundExceptions/ProductStock 此前 real 呈演示数据。
 * 本文件钉新增契约消费端点逐字路径/载荷与费用单 DTO 防御映射。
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

describe('mock-only 页 real 端点', () => {
  it('费用单列表/角色新建/试算/物流费与附加费逐字路径', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch([], calls)
    try {
      const client = getApiClient()
      await listOmpFeeDocuments(client, 11)
      await createOmpRole(client, { name: '夜班仓管', ompPermissions: ['OMP-1'], wmsPermissions: [] })
      await trialOmpFreight(client, {
        customerId: 11,
        warehouseId: 21,
        channelCode: 'USPS',
        businessDate: '2026-12-22',
        actualWeightKg: 0.5,
        recipientCountry: 'US',
        recipientZip: '90210',
        qty: 1,
      })
      await listOmpFreights(client)
      await listOmpFreightSurcharges(client, 5)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'GET /api/omp/fee-documents?customerId=11',
        'POST /api/omp/roles',
        'POST /api/omp/freight/trial',
        'GET /api/omp/freight/freights',
        'GET /api/omp/freight/freights/5/surcharges',
      ])
      expect(JSON.parse(calls[1].body ?? '{}')).toEqual({
        name: '夜班仓管',
        ompPermissions: ['OMP-1'],
        wmsPermissions: [],
      })
      expect(JSON.parse(calls[2].body ?? '{}').channelCode).toBe('USPS')
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('OMS 异常处置三动作走出库单端点（account 定归属）', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({}, calls)
    try {
      const client = getApiClient()
      await changeOmsOutboundZip(client, 'devcust', 42, '10001')
      await changeOmsOutboundChannel(client, 'devcust', 42, {
        channelCode: 'UPS',
        channelType: 'WAREHOUSE_LABEL',
      })
      await cancelOmsOutboundOrder(client, 'devcust', 42)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'POST /api/oms/outbound-orders/42/change-zip?account=devcust&newZip=10001',
        'POST /api/oms/outbound-orders/42/change-channel?account=devcust&channelCode=UPS&channelType=WAREHOUSE_LABEL',
        'POST /api/oms/outbound-orders/42/cancel?account=devcust',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('feeDocumentFromDto：双面行映射、未计成本不造利润行', () => {
    const doc = feeDocumentFromDto(
      {
        id: 9,
        docNo: 'FD-9',
        sourceType: 'OUTBOUND',
        sourceDocNo: 'OB-9',
        customerId: 11,
        warehouseId: 21,
        totalAmount: 12.5,
        status: 'BILLED',
        businessDate: '2026-12-20',
        costStatus: 'NOT_CALCULATED',
        costTotalAmount: null,
        costNote: null,
        currency: 'USD',
        lines: [
          { side: 'RECEIVABLE', feeItemName: '操作费', qty: 1, unitPrice: 12.5, amount: 12.5 },
        ],
      },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING' },
    )
    expect(doc.docNo).toBe('FD-9')
    expect(doc.customerCode).toBe('5PAE001')
    expect(doc.costStatus).toBe('NOT_CALCULATED')
    expect(doc.lines).toHaveLength(1)
    expect(doc.lines[0].amount).toBe('12.500000')
  })
})
