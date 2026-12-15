import { describe, expect, it, vi } from 'vitest'
import {
  claimFromDto,
  createApiClient,
  createOmsInboundOrder,
  getOmpClaim,
  inboundOrderFromDto,
  listOmpClaims,
  MOCK_CLAIMS,
  queryMockClaims,
  type ClaimOrderDto,
  type InboundOrderDto,
} from '../index'

/** 盘点 A25 前端：OMP 认领读面消费 + 入库预计到达服务端字段三端同源（契约 OMP v1.0.38 / OMS v1.0.32 / WMS v1.0.25） */

function stubClient(data: unknown) {
  const fetchFn = vi.fn(
    async () =>
      new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
  )
  const client = createApiClient({ baseUrl: 'http://api.test', fetchFn: fetchFn as never })
  return { client, fetchFn }
}

const CLAIM_DTO: ClaimOrderDto = {
  id: 7,
  tenantId: 1,
  docNo: 'IC2612010RS',
  warehouseId: 21,
  trackingNo: 'MUSETEST-CLAIM-S1',
  operationType: 'DIRECT_CREATE',
  customerId: null,
  stagingLocationId: 99,
  remark: '无预报包裹，待认领留置',
  imageUrls: ['a.jpg', 'b.jpg'],
  expiryDate: '2026-12-30',
  status: 'PENDING_CLAIM',
  abnormalLocationId: null,
  expiredAt: null,
  convertedDocNo: null,
  createdAt: '2026-11-30T02:00:00',
  updatedAt: '2026-11-30T02:00:00',
}

describe('A25 OMP 认领读面', () => {
  it('列表端点：筛选与分页参数逐项下发', async () => {
    const { client, fetchFn } = stubClient({ items: [CLAIM_DTO], total: 1, page: 0, size: 10 })
    const page = await listOmpClaims(client, {
      status: 'PENDING_CLAIM',
      customerId: 11,
      warehouseId: 21,
      keyword: 'CLAIM-S1',
      page: 0,
      size: 10,
    })
    expect(page.total).toBe(1)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/claims?status=PENDING_CLAIM&customerId=11&warehouseId=21&keyword=CLAIM-S1&page=0&size=10',
    )
  })

  it('详情端点：按数值 id 取单头全字段', async () => {
    const { client, fetchFn } = stubClient(CLAIM_DTO)
    const dto = await getOmpClaim(client, 7)
    expect(dto.docNo).toBe('IC2612010RS')
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/claims/7')
  })

  it('DTO → 记录：状态/操作类型映射、目录回填、未认领客户显式 null', () => {
    const record = claimFromDto(CLAIM_DTO, {
      customerCodeById: new Map([[11, '5PAE001']]),
      warehouseCodeById: new Map([[21, 'MUSEZIYING']]),
    })
    expect(record.id).toBe(7)
    expect(record.code).toBe('IC2612010RS')
    expect(record.status).toBe('pending')
    expect(record.opType).toBe('直接创建')
    expect(record.customerCode).toBeNull()
    expect(record.warehouseCode).toBe('MUSEZIYING')
    expect(record.expiryDate).toBe('2026-12-30')
    expect(record.imageCount).toBe(2)
    expect(record.createdDate).toBe('2026-11-30')

    const converted = claimFromDto(
      {
        ...CLAIM_DTO,
        operationType: 'UNPACK_COUNT',
        customerId: 11,
        status: 'CONVERTED',
        convertedDocNo: 'IB00000009',
      },
      { customerCodeById: new Map([[11, '5PAE001']]) },
    )
    expect(converted.opType).toBe('拆包清点')
    expect(converted.customerCode).toBe('5PAE001')
    expect(converted.status).toBe('converted')
    expect(converted.convertedDocNo).toBe('IB00000009')
    // 目录未命中如实回落数值 ID，不臆造代码
    expect(converted.warehouseCode).toBe('21')
  })

  it('mock 查询同语义：状态/客户/仓库/关键字筛选 + 分页形状', () => {
    const all = queryMockClaims(MOCK_CLAIMS, {}, 0, 10)
    expect(all.total).toBe(MOCK_CLAIMS.length)
    expect(all.items).toHaveLength(MOCK_CLAIMS.length)

    const pending = queryMockClaims(MOCK_CLAIMS, { status: 'PENDING_CLAIM' }, 0, 10)
    expect(pending.items.every((c) => c.status === 'pending')).toBe(true)
    expect(pending.total).toBeGreaterThan(0)

    const byKeyword = queryMockClaims(MOCK_CLAIMS, { keyword: 'claim-s2' }, 0, 10)
    expect(byKeyword.items.map((c) => c.code)).toEqual(['IC2612050AB'])

    const paged = queryMockClaims(MOCK_CLAIMS, {}, 1, 1)
    expect(paged.total).toBe(MOCK_CLAIMS.length)
    expect(paged.items).toHaveLength(1)
    expect(paged.page).toBe(1)
  })
})

describe('A25 入库预计到达服务端字段', () => {
  const dto: InboundOrderDto = {
    id: 41,
    docNo: 'IB2612070021',
    customerId: 11,
    warehouseId: 21,
    arrivalType: 'CARTON',
    loadingType: null,
    trackingNo: 'TRK-1',
    stagingLocationId: null,
    expectedArrivalDate: '2026-12-20',
    status: 'SUBMITTED',
    hasAbnormal: false,
    blockedReason: null,
  }

  it('单头映射：预计到达同源回读，null 置空串不伪造', () => {
    expect(inboundOrderFromDto(dto, { warehouseCode: 'MUSEZIYING' }).expectedArrivalDate).toBe(
      '2026-12-20',
    )
    expect(
      inboundOrderFromDto({ ...dto, expectedArrivalDate: null }, { warehouseCode: 'MUSEZIYING' })
        .expectedArrivalDate,
    ).toBe('')
  })

  it('OMS 建单载荷：expectedArrivalDate 带值与未申报 null 两态', async () => {
    const withDate = stubClient({ ...dto })
    await createOmsInboundOrder(withDate.client, 'devcust', {
      customerId: 11,
      warehouseId: 21,
      trackingNo: 'TRK-1',
      expectedArrivalDate: '2026-12-20',
      lines: [{ productId: 31, forecastQty: 10 }],
    })
    const body = JSON.parse(
      (withDate.fetchFn.mock.calls[0]![1] as { body: string }).body,
    ) as Record<string, unknown>
    expect(body.expectedArrivalDate).toBe('2026-12-20')

    const without = stubClient({ ...dto, expectedArrivalDate: null })
    await createOmsInboundOrder(without.client, 'devcust', {
      customerId: 11,
      warehouseId: 21,
      trackingNo: 'TRK-2',
      expectedArrivalDate: null,
      lines: [{ productId: 31, forecastQty: 1 }],
    })
    const body2 = JSON.parse(
      (without.fetchFn.mock.calls[0]![1] as { body: string }).body,
    ) as Record<string, unknown>
    expect(body2.expectedArrivalDate).toBeNull()
  })
})
