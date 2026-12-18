import { describe, expect, it } from 'vitest'
import {
  orderPoolEntryFromDto,
  trialOmpFreightInbound,
  type ApiClient,
  type InboundTrialRequestDto,
  type OrderPoolEntryDto,
} from '../api'
import { orderPoolDetailLocal, resetIntegrationMockState } from '../integration'
import { MOCK_FEE_ITEMS, MOCK_PRICING_PLANS, trialInboundFees } from '../pricing'

/**
 * 入库试算面 + 池单 platformFulfillmentRef 呈现（backend §115，契约 OMP v1.0.48）：
 * 入库试算只算 INBOUND_OPERATION（入库操作费），freightTotal 恒 0、出库费不计；
 * 池单引用摄入持久化后列表/详情 entry 呈现，ERP 单为 null（mock 同语义）。
 */

describe('入库试算 mock 口径（backend §115）', () => {
  it('只计入库操作费：方案费用项中出库费不进、入库费按件计', () => {
    const plan = MOCK_PRICING_PLANS[0]
    const items = MOCK_FEE_ITEMS.filter((i) => plan.feeItemIds.includes(i.id))
    const part = trialInboundFees(items, {
      qty: 8,
      ticketWeight: 4,
      boxWeightsLb: [10, 50],
      adjustments: plan.adjustments,
    })
    expect(part.lines.map((l) => l.label)).toEqual(['入库操作费'])
    expect(part.total).toBe('4.000000')
  })

  it('real 入库试算端点逐字：POST /api/omp/freight/trial-inbound', async () => {
    const calls: Array<{ method: string; path: string; body?: unknown }> = []
    const client = {
      get: async () => {
        throw new Error('不应 GET')
      },
      post: async (path: string, body?: unknown) => {
        calls.push({ method: 'POST', path, body })
        return {
          freightTotal: 0,
          operationFeeTotal: 4,
          total: 4,
          lines: [],
          warnings: [],
          trace: '',
        }
      },
      put: async () => {
        throw new Error('不应 PUT')
      },
      delete: async () => {
        throw new Error('不应 DELETE')
      },
    } as unknown as ApiClient
    const req: InboundTrialRequestDto = {
      customerId: 1,
      warehouseId: 1,
      businessDate: '2026-12-18',
      actualWeightKg: 4,
      qty: 8,
      boxWeightsLb: [10, 50],
    }
    const result = await trialOmpFreightInbound(client, req)
    expect(calls).toEqual([
      { method: 'POST', path: '/api/omp/freight/trial-inbound', body: req },
    ])
    expect(result.freightTotal).toBe(0)
    expect(result.total).toBe(4)
  })
})

describe('池单 platformFulfillmentRef（backend §115）', () => {
  it('DTO 映射保留引用，缺字段防御为 null（ERP 单）', () => {
    const dto = {
      id: 9,
      docNo: 'POOL9',
      connectionId: 1,
      customerId: 1,
      warehouseId: 1,
      externalOrderNo: 'SHOPIFY-9',
      businessIdentityKey: 'SHOPIFY:9',
      platformOrderNo: '9',
      platformFulfillmentRef: 'gid://shopify/FulfillmentOrder/9',
      storeCode: 'demo.myshopify.com',
      status: 'PENDING_RELEASE',
      sourceType: 'CHANNEL_STORE',
      executionType: 'OWN_WMS',
      settlementMode: 'PLATFORM_SETTLEMENT',
      channelCode: null,
      outboundDocNo: null,
      holdReason: null,
      releasedAt: null,
      shippedAt: null,
      createdAt: '2026-12-18T00:00:00Z',
      updatedAt: '2026-12-18T00:00:00Z',
    } as OrderPoolEntryDto
    expect(orderPoolEntryFromDto(dto).platformFulfillmentRef).toBe(
      'gid://shopify/FulfillmentOrder/9',
    )
    const legacy = { ...dto } as Partial<OrderPoolEntryDto>
    delete legacy.platformFulfillmentRef
    expect(orderPoolEntryFromDto(legacy as OrderPoolEntryDto).platformFulfillmentRef).toBeNull()
  })

  it('mock 种子：平台店铺单带引用、ERP 单为 null', () => {
    resetIntegrationMockState()
    const withRef = orderPoolDetailLocal(6).entry
    expect(withRef.sourceType).toBe('CHANNEL_STORE')
    expect(withRef.platformFulfillmentRef).toBeTruthy()
    expect(orderPoolDetailLocal(1).entry.platformFulfillmentRef).toBeNull()
  })
})
