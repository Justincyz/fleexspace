import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  configureApi,
  createApiClient,
  customerFromDto,
  handleWarning,
  inboundOrderFromDto,
  INBOUND_STATUS_FROM_API,
  INBOUND_STATUS_TO_API,
  isRealApiMode,
  listOmsOutboundOrders,
  listWarnings,
  listWmsInboundOrders,
  listWmsOutboundOrders,
  listWmsProcessingQueue,
  OMS_STATUS_FROM_API,
  OMS_STATUS_TO_API,
  outboundOrderFromDto,
  pageOmpCustomers,
  WMS_STATUS_FROM_API,
  WMS_STATUS_TO_API,
  resetApiConfig,
  resolveApiConfig,
  submitOutboundOrder,
  warningEventToRecord,
  wmsQueueRowFromDto,
  type CustomerDto,
  type FetchFn,
  type InboundOrderDto,
  type OutboundOrderDto,
  type WarningEventDto,
} from '../api'

/**
 * 联调轮 · API 客户端层单测：
 * - 模式开关默认 mock（不 configure 时页面行为与 Mock 种子一致的根基）；
 * - 统一响应信封解析与错误码透传（D0007 两错误码按后端原文呈现，含金额）；
 * - 端点路径/参数与契约逐字对齐（在客户端边界以 stub fetch 断言）；
 * - DTO → 页面 Record 映射口径（状态枚举、金额字符串化、目录回填）。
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

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
})

describe('API 配置与模式开关', () => {
  it('默认 mock 模式（单测与未配置环境的行为基线）', () => {
    expect(resolveApiConfig().mode).toBe('mock')
    expect(isRealApiMode()).toBe(false)
    expect(resolveApiConfig().tenantId).toBe('1')
  })

  it('configureApi 覆盖优先，resetApiConfig 后回到默认', () => {
    configureApi({
      mode: 'real',
      baseUrl: 'http://api.test',
      tenantId: '7',
      context: { customerId: 11 },
    })
    const config = resolveApiConfig()
    expect(config.mode).toBe('real')
    expect(config.baseUrl).toBe('http://api.test')
    expect(config.tenantId).toBe('7')
    expect(config.context.customerId).toBe(11)
    expect(isRealApiMode()).toBe(true)
    resetApiConfig()
    expect(resolveApiConfig().mode).toBe('mock')
  })
})

describe('ApiClient 信封解析与错误透传', () => {
  it('GET 拼 query（跳过空值）并带 X-Tenant-Id 头，成功解包 data', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([{ id: 1 }])))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const data = await client.get('/api/omp/warnings', {
      customerId: 3,
      warningType: '',
      handled: false,
    })
    expect(data).toEqual([{ id: 1 }])
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/omp/warnings?customerId=3&handled=false')
    expect((init?.headers as Record<string, string>)['X-Tenant-Id']).toBe('7')
  })

  it('业务错误信封 → ApiError 透传错误码与明示文案（含金额，不笼统化）', async () => {
    const message =
      '可下单金额 31.6000 不足以覆盖本单试算金额 112.0000 USD（提交时按试算金额校验，D0007 口径），已拦截提交'
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'ORDERABLE_INSUFFICIENT', message, data: null }, 400),
    )
    const client = createApiClient({ fetchFn })
    const error = await client
      .post('/api/oms/outbound-orders/9/submit', {}, { account: 'musetest' })
      .catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('ORDERABLE_INSUFFICIENT')
    expect((error as ApiError).message).toBe(message)
    expect((error as ApiError).status).toBe(400)
  })

  it('网络失败 → NETWORK_ERROR；不可解析响应 → HTTP_ 状态码', async () => {
    const down = createApiClient({
      fetchFn: vi.fn<FetchFn>(async () => {
        throw new Error('connection refused')
      }),
    })
    await expect(down.get('/x')).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
    const garbled = createApiClient({
      fetchFn: vi.fn<FetchFn>(async () => new Response('<html>', { status: 502 })),
    })
    await expect(garbled.get('/x')).rejects.toMatchObject({ code: 'HTTP_502', status: 502 })
  })
})

describe('端点路径与参数（契约对齐）', () => {
  it('预警列表带筛选参数、处理动作走 POST /{id}/handle', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWarnings(client, { customerId: 3, warningType: 'BALANCE', handled: false })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/warnings?customerId=3&warningType=BALANCE&handled=false',
    )
    await handleWarning(client, 42)
    const [url, init] = fetchFn.mock.calls[1]!
    expect(url).toBe('http://api.test/api/omp/warnings/42/handle')
    expect(init?.method).toBe('POST')
  })

  it('OMS 提交带 account 查询参数；WMS 队列带 warehouseId', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ outcome: 'SUBMITTED', truncations: [], message: 'ok' })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await submitOutboundOrder(client, 'musetest', 9)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/outbound-orders/9/submit?account=musetest',
    )
    await listWmsProcessingQueue(client, 21)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/outbound-orders/processing-queue?warehouseId=21',
    )
  })

  it('WMS 入库单列表（契约 v1.0.2）：带 warehouseId、无状态筛选时不带 status 参数', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsInboundOrders(client, 21)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/inbound-orders?warehouseId=21')
    await listWmsInboundOrders(client, 21, 'RECEIVING')
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/inbound-orders?warehouseId=21&status=RECEIVING',
    )
  })

  it('OMS 出库单列表（契约 v1.0.2）：带 account、状态筛选时带 status 枚举名', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listOmsOutboundOrders(client, 'musetest')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/outbound-orders?account=musetest',
    )
    await listOmsOutboundOrders(client, 'musetest', OMS_STATUS_TO_API.exception)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/outbound-orders?account=musetest&status=ABNORMAL',
    )
  })

  it('WMS 出库单列表（契约 v1.0.3）：带 warehouseId、已出库取 status=SHIPPED', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsOutboundOrders(client, 21, WMS_STATUS_TO_API.shipped)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/outbound-orders?warehouseId=21&status=SHIPPED',
    )
    await listWmsOutboundOrders(client, 21)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/wms/outbound-orders?warehouseId=21')
  })

  it('OMP 客户分页（契约 v1.0.4）：page/size 成对下发，响应 {items,total,page,size} 原样解包', async () => {
    const page = { items: [CUSTOMER_DTO], total: 23, page: 1, size: 10 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(page)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await pageOmpCustomers(client, 1, 10)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/customers?page=1&size=10')
    expect(result.total).toBe(23)
    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
    expect(result.items).toHaveLength(1)
    expect(result.items[0]!.code).toBe('5PAE002')
  })

  it('出库状态双向映射：OMS 六态与 WMS 五态往返一致（列表筛选参数口径）', () => {
    for (const [api, front] of Object.entries(OMS_STATUS_FROM_API)) {
      expect(OMS_STATUS_TO_API[front]).toBe(api)
    }
    for (const [api, front] of Object.entries(WMS_STATUS_FROM_API)) {
      if (front !== null) expect(WMS_STATUS_TO_API[front]).toBe(api)
    }
    expect(OMS_STATUS_TO_API.exception).toBe('ABNORMAL')
    expect(WMS_STATUS_TO_API.shipped).toBe('SHIPPED')
  })
})

const WARNING_DTO: WarningEventDto = {
  id: 5,
  tenantId: 1,
  warningType: 'BALANCE',
  customerId: 3,
  message: '[USD] 客户 5PAE002 可下单金额 -0.1200 低于预警余额 10.0000',
  handled: false,
  createdAt: '2026-12-06T03:05:00',
}

const CUSTOMER_DTO: CustomerDto = {
  id: 3,
  code: '5PAE002',
  name: 'MUSETEST-EUR',
  company: 'MUSETEST-EUR',
  country: 'DE',
  adminAccount: 'museteur',
  usableWarehouseIds: [21],
  productReviewExempt: false,
  status: 'ACTIVE',
  balances: { USD: -0.12 },
  creditLimit: 100,
  creditExpiry: '2027-01-31',
  warningBalance: 10,
  orderLimitAmount: 0,
  frozenAmount: 0,
}

const ORDER_DTO: OutboundOrderDto = {
  id: 9,
  docNo: 'OBS2612070001',
  customerId: 11,
  warehouseId: 21,
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL',
  recipientName: 'John Smith',
  recipientCountry: 'US',
  recipientState: 'CA',
  recipientCity: 'Los Angeles',
  recipientAddress: '1234 Main Street',
  recipientZip: '90210',
  addressType: 'RESIDENTIAL',
  currency: 'USD',
  omsStatus: 'PENDING_SUBMIT',
  wmsStatus: 'NOT_SYNCED',
  interceptionStatus: 'NONE',
  reviewed: false,
  actualWeightKg: null,
  labelFileRef: null,
  waveId: null,
  createdAt: '2026-12-07T01:00:00',
}

describe('DTO → Record 映射', () => {
  it('预警：客户代码经目录回填；无目录时如实呈现数值 ID；平台级预警 customerCode 为 null', () => {
    const withDirectory = warningEventToRecord(WARNING_DTO, new Map([[3, '5PAE002']]))
    expect(withDirectory.customerCode).toBe('5PAE002')
    expect(withDirectory.createdAtIso).toBe('2026-12-06T03:05:00')
    expect(warningEventToRecord(WARNING_DTO).customerCode).toBe('3')
    expect(warningEventToRecord({ ...WARNING_DTO, customerId: null }).customerCode).toBeNull()
  })

  it('客户：状态枚举/金额字符串化/仓库目录映射', () => {
    const record = customerFromDto(CUSTOMER_DTO, new Map([[21, 'MUSEEU01']]))
    expect(record.status).toBe('可用')
    expect(record.balances).toEqual({ USD: '-0.12' })
    expect(record.creditLimit).toBe('100')
    expect(record.usableWarehouses).toEqual(['MUSEEU01'])
    expect(customerFromDto({ ...CUSTOMER_DTO, status: 'DISABLED' }).status).toBe('停用')
    expect(customerFromDto({ ...CUSTOMER_DTO, status: 'PENDING_ACTIVATION' }).status).toBe('待激活')
    expect(customerFromDto(CUSTOMER_DTO).usableWarehouses).toEqual(['ID:21'])
  })

  it('出库单：状态枚举映射；ABNORMAL_HOLD 落 abnormalHold 且 wmsStatus 为 null', () => {
    const record = outboundOrderFromDto(ORDER_DTO, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      lines: [{ sku: 'SKU-1', qty: 2, lockedQty: 0 }],
    })
    expect(record.code).toBe('OBS2612070001')
    expect(record.omsStatus).toBe('pending_submit')
    expect(record.wmsStatus).toBeNull()
    expect(record.abnormalHold).toBe(false)
    const held = outboundOrderFromDto(
      { ...ORDER_DTO, wmsStatus: 'ABNORMAL_HOLD', omsStatus: 'WAREHOUSE_PROCESSING' },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING' },
    )
    expect(held.abnormalHold).toBe(true)
    expect(held.wmsStatus).toBeNull()
    expect(held.omsStatus).toBe('warehouse_processing')
  })

  it('WMS 队列行：停用标记与提示原文透传，客户代码经目录回填', () => {
    const row = wmsQueueRowFromDto(
      {
        order: { ...ORDER_DTO, wmsStatus: 'PICKING', omsStatus: 'WAREHOUSE_PROCESSING' },
        customerDisabled: true,
        disabledNotice: '客户已停用：在途作业不冻结、照常处理，本标记全程可见（规格 §8.3）',
      },
      { warehouseCode: 'MUSEZIYING', customerCodeById: new Map([[11, '5PAE001']]) },
    )
    expect(row.customerCode).toBe('5PAE001')
    expect(row.wmsStatus).toBe('picking')
    expect(row.customerDisabled).toBe(true)
    expect(row.customerDisabledNotice).toContain('不冻结')
  })

  it('入库单：状态枚举映射、客户目录回填、单头无行数据置空行', () => {
    const dto: InboundOrderDto = {
      id: 41,
      tenantId: 7,
      docNo: 'IB2612070021',
      customerId: 11,
      warehouseId: 21,
      arrivalType: 'EXPRESS_PARCEL',
      loadingType: null,
      trackingNo: 'MUSETEST-TRK-101',
      stagingLocationId: null,
      status: 'RECEIVED',
      hasAbnormal: false,
      blockedReason: null,
      createdAt: '2026-12-07T01:00:00',
    }
    const record = inboundOrderFromDto(dto, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: new Map([[11, '5PAE001']]),
    })
    expect(record.code).toBe('IB2612070021')
    expect(record.customerCode).toBe('5PAE001')
    expect(record.warehouseCode).toBe('MUSEZIYING')
    expect(record.trackingNo).toBe('MUSETEST-TRK-101')
    expect(record.status).toBe('received')
    expect(record.lines).toEqual([])
    expect(record.createdAtIso).toBe('2026-12-07T01:00:00')
    // 目录未命中如实呈现数值 ID；跟踪号为 null 置空串
    const bare = inboundOrderFromDto({ ...dto, trackingNo: null }, { warehouseCode: 'MUSEZIYING' })
    expect(bare.customerCode).toBe('11')
    expect(bare.trackingNo).toBe('')
  })

  it('入库单状态映射：六态双向对齐；状态机外状态不硬套（原文小写保留）', () => {
    for (const [api, local] of Object.entries(INBOUND_STATUS_FROM_API)) {
      expect(INBOUND_STATUS_TO_API[local]).toBe(api)
    }
    expect(Object.keys(INBOUND_STATUS_TO_API)).toHaveLength(6)
    const pendingReview = inboundOrderFromDto(
      {
        id: 42,
        docNo: 'IB2612070022',
        customerId: 11,
        warehouseId: 21,
        arrivalType: 'CARTON',
        loadingType: null,
        trackingNo: null,
        stagingLocationId: null,
        status: 'PENDING_REVIEW',
        hasAbnormal: false,
        blockedReason: null,
      },
      { warehouseCode: 'MUSEZIYING' },
    )
    expect(pendingReview.status).toBe('pending_review')
  })
})
