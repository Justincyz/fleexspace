import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  changeOmsPassword,
  clearAuthToken,
  clearDeviceId,
  configureApi,
  consumeSessionInvalidNotice,
  createApiClient,
  customerFromDto,
  getAuthToken,
  getDeviceId,
  getEmployeeMe,
  getEmployeeMenus,
  getOmsMenus,
  menuNodesFromDto,
  confirmOmsInboundDiscrepancy,
  getOmsInboundOrderDetail,
  getOmsInboundOrderStatus,
  getOmsMe,
  getOmsOutboundOrderDetail,
  getWmsInboundOrderDetail,
  getWmsOutboundOrderDetail,
  handleWarning,
  inboundBoxFromDto,
  inboundDetailToOrder,
  inboundDiscrepanciesFromDetail,
  inboundOrderFromDto,
  inboundStatusLabelFromApi,
  INBOUND_STATUS_FROM_API,
  INBOUND_STATUS_TO_API,
  isRealApiMode,
  cancelOmsInboundOrder,
  listOmsInboundDiscrepancies,
  listOmsInboundOrders,
  listOmsOutboundOrders,
  omsDiscrepancyFromDto,
  omsInboundDetailToOrder,
  submitOmsInboundOrder,
  listWarnings,
  loginEmployee,
  loginOmsAccount,
  logoutFromServer,
  setAuthToken,
  setSessionInvalidHandler,
  listWmsInboundOrders,
  listWmsOutboundOrders,
  listWmsProcessingQueue,
  OMS_STATUS_FROM_API,
  OMS_STATUS_TO_API,
  omsOrderListViewToRecord,
  omsOutboundDetailToRecord,
  outboundOrderFromDto,
  pageOmpCustomers,
  WMS_STATUS_FROM_API,
  WMS_STATUS_TO_API,
  resetApiConfig,
  resolveApiConfig,
  submitOutboundOrder,
  verifyOmsLogin,
  warningEventToRecord,
  wmsOutboundDetailToRow,
  wmsQueueRowFromDto,
  approveWmsExceptionParcelDestruction,
  confirmWmsExceptionParcelDisposition,
  convertWmsExceptionParcelToClaim,
  exceptionDetailToRecord,
  exceptionQueueItemFromDto,
  getWmsExceptionParcelDetail,
  listWmsExceptionParcelActions,
  listWmsExceptionParcels,
  moveWmsExceptionParcelToAbnormalZone,
  registerWmsExceptionParcel,
  rejectWmsExceptionParcelDestruction,
  requestWmsExceptionParcelDestruction,
  approveDefectiveDisposal,
  createDispositionState,
  defectiveDisposalFromDto,
  getDefectiveDisposal,
  listDefectiveDisposals,
  listDispositionStates,
  processWmsReturnDefective,
  rejectDefectiveDisposal,
  requestDefectiveDisposal,
  requestWmsReturnDestruction,
  updateDispositionState,
  type DefectiveDisposalDto,
  type DispositionStateDto,
  type CustomerDto,
  type ExceptionParcelDetailDto,
  type ExceptionParcelQueueItemDto,
  type FetchFn,
  type InboundOrderDetailDto,
  type InboundOrderDto,
  type OmsOutboundOrderDetailDto,
  type OutboundOrderDto,
  type WarningEventDto,
  type WmsOutboundOrderDetailDto,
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
    })
    const config = resolveApiConfig()
    expect(config.mode).toBe('real')
    expect(config.baseUrl).toBe('http://api.test')
    expect(config.tenantId).toBe('7')
    // A23：数值 ID 上下文已退役构建期注入，配置面不再有 context
    expect('context' in config).toBe(false)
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

describe('ApiClient multipart/blob（公告附件 D0014）', () => {
  it('XHR 上传：真实进度、Bearer 头、不手写 multipart Content-Type', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    setAuthToken({ token: 'tok-upload', expiresAt: null, account: 'admin', end: 'omp' })
    const instances: Array<Record<string, unknown>> = []
    class FakeXMLHttpRequest {
      upload: { onprogress: ((event: ProgressEvent) => void) | null } = { onprogress: null }
      status = 0
      responseText = ''
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      onabort: (() => void) | null = null
      method = ''
      url = ''
      headers: Record<string, string> = {}
      body: unknown = null
      constructor() {
        instances.push(this as unknown as Record<string, unknown>)
      }
      open(method: string, url: string) {
        this.method = method
        this.url = url
      }
      setRequestHeader(name: string, value: string) {
        this.headers[name] = value
      }
      send(body: unknown) {
        this.body = body
        this.upload.onprogress?.({
          lengthComputable: true,
          loaded: 5,
          total: 10,
        } as ProgressEvent)
        this.status = 200
        this.responseText = JSON.stringify(ok({ id: 7 }))
        this.onload?.()
      }
    }
    vi.stubGlobal('XMLHttpRequest', FakeXMLHttpRequest)
    const progress: number[] = []
    const formData = new FormData()
    formData.append('file', new File(['%PDF-1.4'], '说明.pdf'), '说明.pdf')
    const data = await createApiClient().upload<{ id: number }>(
      '/api/omp/announcements/42/attachments',
      formData,
      { onProgress: (p) => progress.push(p.percent) },
    )
    expect(data).toEqual({ id: 7 })
    expect(progress).toEqual([0, 50, 100])
    expect(instances[0]).toMatchObject({
      method: 'POST',
      url: 'http://api.test/api/omp/announcements/42/attachments',
      headers: { Authorization: 'Bearer tok-upload' },
    })
    expect(instances[0]?.headers).not.toHaveProperty('Content-Type')
    expect(instances[0]?.headers).not.toHaveProperty('X-Tenant-Id')
    clearAuthToken()
  })

  it('blob 下载失败解析错误信封；OMS account 按令牌归一', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    setAuthToken({ token: 'tok-oms', expiresAt: null, account: 'devcust', end: 'oms' })
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'NOT_FOUND', message: '附件不存在: 7', data: null }, 404),
    )
    const client = createApiClient({ fetchFn })
    await expect(
      client.download('/api/oms/announcements/42/attachments/7/download', {
        account: 'someone-else',
      }),
    ).rejects.toMatchObject({ code: 'NOT_FOUND', message: '附件不存在: 7', status: 404 })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/announcements/42/attachments/7/download?account=devcust',
    )
    expect((fetchFn.mock.calls[0]![1]?.headers as Record<string, string>)['Authorization']).toBe(
      'Bearer tok-oms',
    )
    clearAuthToken()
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

  it('行级详情端点（WMS v1.0.4 / OMS v1.0.3）：入库带 warehouseId、OMS 带 account、WMS 出库带 warehouseId', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(null)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await getWmsInboundOrderDetail(client, 41, 21)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/inbound-orders/41?warehouseId=21',
    )
    await getOmsOutboundOrderDetail(client, 'musetest', 9)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/outbound-orders/9?account=musetest',
    )
    await getWmsOutboundOrderDetail(client, 31, 21)
    expect(fetchFn.mock.calls[2]![0]).toBe(
      'http://api.test/api/wms/outbound-orders/31?warehouseId=21',
    )
  })

  it('OMS 详情越权：403 FORBIDDEN 信封转 ApiError（错误码 + 后端文案原文透传）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        { code: 'FORBIDDEN', message: '账号与单据客户不一致，不可查看他人单据', data: null },
        403,
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const error = await getOmsOutboundOrderDetail(client, 'other', 9).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('FORBIDDEN')
    expect((error as ApiError).status).toBe(403)
    expect((error as ApiError).message).toBe('账号与单据客户不一致，不可查看他人单据')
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

  it('入库详情：明细行三量（预报/实收/已上架）回填；SKU 无目录时如实呈现 productId', () => {
    const detail: InboundOrderDetailDto = {
      order: {
        id: 41,
        docNo: 'IB2612070021',
        customerId: 11,
        warehouseId: 21,
        arrivalType: 'EXPRESS_PARCEL',
        loadingType: null,
        trackingNo: 'MUSETEST-TRK-101',
        stagingLocationId: null,
        status: 'RECEIVING',
        hasAbnormal: true,
        blockedReason: null,
        createdAt: '2026-12-07T01:00:00',
      },
      lines: [
        {
          id: 51,
          inboundOrderId: 41,
          productId: 61,
          forecastQty: 10,
          receivedQty: 7,
          putawayQty: 7,
        },
        {
          id: 52,
          inboundOrderId: 41,
          productId: 62,
          forecastQty: 4,
          receivedQty: 4,
          putawayQty: 2,
        },
      ],
      discrepancies: [],
    }
    const record = inboundDetailToOrder(detail, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: new Map([[11, '5PAE001']]),
    })
    expect(record.lines).toEqual([
      { id: 51, productId: 61, sku: '61', forecastQty: 10, receivedQty: 7, putawayQty: 7 },
      { id: 52, productId: 62, sku: '62', forecastQty: 4, receivedQty: 4, putawayQty: 2 },
    ])
    // 产品目录命中时 SKU 用目录值
    const withDirectory = inboundDetailToOrder(detail, {
      warehouseCode: 'MUSEZIYING',
      skuByProductId: new Map([[61, 'MUSETESTSKU01']]),
    })
    expect(withDirectory.lines[0]!.sku).toBe('MUSETESTSKU01')
    expect(withDirectory.lines[1]!.sku).toBe('62')
  })

  it('入库差异行：类型/状态口径对齐（少收未闭环同入待补收、补收完成关闭、超收待确认/已确认）', () => {
    const detail: InboundOrderDetailDto = {
      order: {
        id: 41,
        docNo: 'IB2612070021',
        customerId: 11,
        warehouseId: 21,
        arrivalType: 'EXPRESS_PARCEL',
        loadingType: null,
        trackingNo: null,
        stagingLocationId: null,
        status: 'RECEIVING',
        hasAbnormal: true,
        blockedReason: null,
      },
      lines: [
        {
          id: 51,
          inboundOrderId: 41,
          productId: 61,
          forecastQty: 10,
          receivedQty: 7,
          putawayQty: 7,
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
        {
          id: 72,
          inboundOrderId: 41,
          inboundLineId: 51,
          customerId: 11,
          warehouseId: 21,
          type: 'SHORTAGE',
          forecastQty: 10,
          receivedQty: 7,
          diffQty: 3,
          status: 'CONFIRMED',
        },
        {
          id: 73,
          inboundOrderId: 41,
          inboundLineId: 51,
          customerId: 11,
          warehouseId: 21,
          type: 'SHORTAGE',
          forecastQty: 10,
          receivedQty: 10,
          diffQty: 0,
          status: 'TOPUP_RECEIVED',
        },
        {
          id: 74,
          inboundOrderId: 41,
          inboundLineId: 51,
          customerId: 11,
          warehouseId: 21,
          type: 'OVERAGE',
          forecastQty: 10,
          receivedQty: 12,
          diffQty: 2,
          status: 'PENDING_CONFIRM',
        },
      ],
    }
    const records = inboundDiscrepanciesFromDetail(detail, { customerCode: '5PAE001' })
    expect(records.map((r) => [r.kind, r.status])).toEqual([
      ['shortage', 'pending_topup'],
      ['shortage', 'pending_topup'],
      ['shortage', 'closed_topup'],
      ['overage', 'overage_pending'],
    ])
    expect(records[0]).toMatchObject({
      id: '71',
      inboundOrderCode: 'IB2612070021',
      customerCode: '5PAE001',
      sku: '61',
      diffQty: 3,
      closeReason: null,
    })
  })

  it('OMS 出库详情：明细行（请求量/成单量→已锁定）与包裹行（PACKED→待出库）回填，复核量按行汇总', () => {
    const detail: OmsOutboundOrderDetailDto = {
      order: { ...ORDER_DTO, omsStatus: 'WAREHOUSE_PROCESSING', wmsStatus: 'PICKING' },
      lines: [
        {
          id: 81,
          outboundOrderId: 9,
          productId: 61,
          sku: 'MUSETESTSKU01',
          requestedQty: 5,
          confirmedQty: 4,
          reviewedQty: 2,
        },
      ],
      parcels: [
        {
          id: 91,
          outboundOrderId: 9,
          parcelNo: 1,
          weightKg: 0.5,
          lengthCm: 10,
          widthCm: 8,
          heightCm: 5,
          trackingNo: 'TRK-001',
          status: 'PACKED',
        },
        {
          id: 92,
          outboundOrderId: 9,
          parcelNo: 2,
          weightKg: null,
          lengthCm: null,
          widthCm: null,
          heightCm: null,
          trackingNo: null,
          status: 'REMOVED',
        },
      ],
      exceptions: [],
    }
    const record = omsOutboundDetailToRecord(detail, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
    })
    expect(record.lines).toEqual([{ sku: 'MUSETESTSKU01', qty: 5, lockedQty: 4 }])
    expect(record.reviewedQty).toBe(2)
    expect(record.parcels).toHaveLength(2)
    expect(record.parcels[0]).toMatchObject({
      parcelNo: 1,
      weightKg: 0.5,
      trackingNo: 'TRK-001',
      status: 'pending',
      zone: null,
    })
    expect(record.parcels[1]).toMatchObject({ parcelNo: 2, weightKg: null, status: 'removed' })
    // 详情已拉、无异常 = 空数组（与列表行未拉详情的 undefined 区分，盘点 A18）
    expect(record.exceptions).toEqual([])
  })

  it('OMS 出库详情 exceptions[] 映射入记录（盘点 A18）：含已出清全量、单号优先、未知状态回落 OPEN 不丢行', () => {
    const detail: OmsOutboundOrderDetailDto = {
      order: { ...ORDER_DTO, omsStatus: 'ABNORMAL', wmsStatus: null },
      lines: [],
      parcels: [],
      exceptions: [
        {
          id: 71,
          docNo: 'EXC2612070001',
          outboundOrderId: 9,
          type: 'BALANCE_NEGATIVE',
          reason: '余额不足',
          status: 'OPEN',
          omsVisible: true,
          disposition: null,
          dispositionNote: null,
          createdAt: '2026-12-07T01:00:00Z',
        },
        {
          id: 72,
          docNo: null,
          outboundOrderId: 9,
          type: 'ORDER_LIMIT_EXCEEDED',
          reason: '超限额',
          status: 'RESOLVED',
          omsVisible: true,
          disposition: '已出清',
          dispositionNote: null,
        },
        {
          id: 73,
          docNo: null,
          outboundOrderId: 9,
          type: 'FUTURE_TYPE',
          reason: '未知状态行',
          status: 'SOMETHING_NEW',
          omsVisible: false,
          disposition: null,
          dispositionNote: null,
        },
      ],
    }
    const record = omsOutboundDetailToRecord(detail, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
    })
    expect(record.exceptions).toHaveLength(3)
    expect(record.exceptions?.[0]).toEqual({
      id: 'EXC2612070001',
      outboundCode: record.code,
      customerCode: '5PAE001',
      type: 'BALANCE_NEGATIVE',
      reason: '余额不足',
      status: 'OPEN',
      omsVisible: true,
      createdAtIso: '2026-12-07T01:00:00Z',
    })
    expect(record.exceptions?.[1]).toMatchObject({ id: '72', status: 'RESOLVED', createdAtIso: '' })
    expect(record.exceptions?.[2]).toMatchObject({ id: '73', status: 'OPEN', omsVisible: false })
  })

  it('OMS 出库列表行（v1.0.20 视图行）：嵌套 order 映射 + waveCode 逐字透传，未入波次为 null 不回落 waveId', () => {
    const inWave = omsOrderListViewToRecord(
      { order: { ...ORDER_DTO, waveId: 3 }, waveCode: 'WAV00000003' },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING' },
    )
    expect(inWave.code).toBe('OBS2612070001')
    expect(inWave.customerCode).toBe('5PAE001')
    expect(inWave.warehouseCode).toBe('MUSEZIYING')
    expect(inWave.omsStatus).toBe('pending_submit')
    expect(inWave.waveCode).toBe('WAV00000003')
    expect(inWave.lines).toEqual([])
    const notInWave = omsOrderListViewToRecord(
      { order: { ...ORDER_DTO, waveId: 3 }, waveCode: null },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING' },
    )
    expect(notInWave.waveCode).toBeNull()
  })

  it('WMS 出库详情：停用标记透传 + 明细/包裹行与 OMS 同一映射口径', () => {
    const detail: WmsOutboundOrderDetailDto = {
      order: { ...ORDER_DTO, omsStatus: 'WAREHOUSE_PROCESSING', wmsStatus: 'PENDING_REVIEW' },
      customerDisabled: true,
      disabledNotice: '客户已停用：在途作业不冻结',
      lines: [
        {
          id: 81,
          outboundOrderId: 9,
          productId: 61,
          sku: 'MUSETESTSKU01',
          requestedQty: 3,
          confirmedQty: 3,
          reviewedQty: 3,
        },
      ],
      parcels: [
        {
          id: 91,
          outboundOrderId: 9,
          parcelNo: 1,
          weightKg: '1.25',
          lengthCm: 20,
          widthCm: 10,
          heightCm: 10,
          trackingNo: 'TRK-009',
          status: 'SHIPPED',
        },
      ],
    }
    const row = wmsOutboundDetailToRow(detail, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: new Map([[11, '5PAE001']]),
    })
    expect(row.customerCode).toBe('5PAE001')
    expect(row.customerDisabled).toBe(true)
    expect(row.customerDisabledNotice).toBe('客户已停用：在途作业不冻结')
    expect(row.lines).toEqual([{ sku: 'MUSETESTSKU01', qty: 3, lockedQty: 3 }])
    expect(row.parcels[0]).toMatchObject({ weightKg: 1.25, status: 'shipped' })
  })
})

describe('安全轮 · 令牌鉴权接线（契约形状 stub）', () => {
  // shared 单测为 Node 环境（无 DOM 存储）：以内存 Storage 桩验证模块的真实读写落点
  function stubStorage(name: 'sessionStorage' | 'localStorage'): Map<string, string> {
    const store = new Map<string, string>()
    vi.stubGlobal(name, {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => void store.set(k, String(v)),
      removeItem: (k: string) => void store.delete(k),
      clear: () => store.clear(),
      key: () => null,
      length: 0,
    })
    return store
  }

  beforeEach(() => {
    stubStorage('sessionStorage')
    stubStorage('localStorage')
    clearAuthToken()
    clearDeviceId()
    setSessionInvalidHandler(null)
    consumeSessionInvalidNotice()
  })

  afterEach(() => {
    clearAuthToken()
    clearDeviceId()
    setSessionInvalidHandler(null)
    consumeSessionInvalidNotice()
  })

  function realClient(fetchFn: FetchFn) {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    return createApiClient({ fetchFn })
  }

  it('real 模式业务请求：带 Authorization、不带 X-Tenant-Id', async () => {
    setAuthToken({ token: 'tok-omp-1', expiresAt: null, account: 'admin', end: 'omp' })
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([{ id: 1 }])))
    const client = realClient(fetchFn)
    await client.get('/api/omp/warnings')
    const [, init] = fetchFn.mock.calls[0]!
    const headers = init?.headers as Record<string, string>
    expect(headers['Authorization']).toBe('Bearer tok-omp-1')
    expect(headers['X-Tenant-Id']).toBeUndefined()
  })

  it('员工登录：请求仍带 X-Tenant-Id 作租户定位、不带 Authorization；成功后令牌落会话级存储', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          token: 'tok-login-1',
          expiresAt: '2026-12-08T00:00:00Z',
          account: 'admin',
          end: 'OMP',
        }),
      ),
    )
    const client = realClient(fetchFn)
    const dto = await loginEmployee(client, 'omp', 'admin', 'secret')
    expect(dto.token).toBe('tok-login-1')
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/omp/auth/login')
    const headers = init?.headers as Record<string, string>
    expect(headers['X-Tenant-Id']).toBe('7')
    expect(headers['Authorization']).toBeUndefined()
    expect(JSON.parse(init?.body as string)).toEqual({ account: 'admin', password: 'secret' })
    // 令牌落本层存储：内存回读与 sessionStorage 原始值一致（不落 localStorage）
    expect(getAuthToken()).toMatchObject({ token: 'tok-login-1', account: 'admin', end: 'omp' })
    expect(sessionStorage.getItem('fleex-auth-token-omp')).toContain('tok-login-1')
    expect(localStorage.getItem('fleex-auth-token')).toBeNull()
  })

  it('OMS 登录（收敛口径）：StageView SUCCESS 带令牌落存储、请求带 deviceId 与租户头', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          stage: 'SUCCESS',
          account: 'devcust',
          token: 'tok-oms-1',
          challengeId: null,
          channel: null,
          targetMasked: null,
        }),
      ),
    )
    const client = realClient(fetchFn)
    const deviceId = getDeviceId()
    const stage = await loginOmsAccount(client, 'devcust', 'secret', deviceId)
    expect(stage.stage).toBe('SUCCESS')
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/oms/auth/login')
    const headers = init?.headers as Record<string, string>
    expect(headers['X-Tenant-Id']).toBe('7')
    expect(headers['Authorization']).toBeUndefined()
    expect(JSON.parse(init?.body as string)).toEqual({
      account: 'devcust',
      password: 'secret',
      deviceId,
    })
    expect(getAuthToken()).toMatchObject({ token: 'tok-oms-1', account: 'devcust', end: 'oms' })
  })

  it('OMS 登录阶段分流：MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED 均不落令牌', async () => {
    const changeFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          stage: 'MUST_CHANGE_PASSWORD',
          account: 'devcust2',
          token: null,
          challengeId: null,
          channel: null,
          targetMasked: null,
        }),
      ),
    )
    const changeStage = await loginOmsAccount(
      realClient(changeFetch),
      'devcust2',
      'secret',
      getDeviceId(),
    )
    expect(changeStage.stage).toBe('MUST_CHANGE_PASSWORD')
    expect(getAuthToken()).toBeNull()

    const verifyFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          stage: 'VERIFICATION_REQUIRED',
          account: 'devcust',
          token: null,
          challengeId: 42,
          channel: 'SMS',
          targetMasked: '189****0001',
        }),
      ),
    )
    const verifyStage = await loginOmsAccount(
      realClient(verifyFetch),
      'devcust',
      'secret',
      getDeviceId(),
    )
    expect(verifyStage).toMatchObject({
      stage: 'VERIFICATION_REQUIRED',
      challengeId: 42,
      channel: 'SMS',
      targetMasked: '189****0001',
    })
    expect(getAuthToken()).toBeNull()
  })

  it('OMS 改密阶段：弱密 PASSWORD_POLICY_VIOLATION 原文透传；成功回 VERIFICATION_REQUIRED 不落令牌', async () => {
    const weakFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        {
          code: 'PASSWORD_POLICY_VIOLATION',
          message: '密码须为 12–20 位且含大小写字母、数字与特殊字符',
          data: null,
        },
        400,
      ),
    )
    const weakError = await changeOmsPassword(realClient(weakFetch), {
      account: 'devcust2',
      oldPassword: 'old-secret',
      newPassword: 'weak',
      deviceId: getDeviceId(),
    }).catch((e) => e)
    expect(weakError).toBeInstanceOf(ApiError)
    expect((weakError as ApiError).code).toBe('PASSWORD_POLICY_VIOLATION')
    expect((weakError as ApiError).message).toContain('12–20 位')
    expect(getAuthToken()).toBeNull()

    const okFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          stage: 'VERIFICATION_REQUIRED',
          account: 'devcust2',
          token: null,
          challengeId: 7,
          channel: 'EMAIL',
          targetMasked: 'd***@example.com',
        }),
      ),
    )
    const stage = await changeOmsPassword(realClient(okFetch), {
      account: 'devcust2',
      oldPassword: 'old-secret',
      newPassword: 'New-Secret-99',
      deviceId: getDeviceId(),
    })
    expect(stage.stage).toBe('VERIFICATION_REQUIRED')
    const [url, init] = okFetch.mock.calls[0]!
    expect(url).toBe('http://api.test/api/oms/auth/login/change-password')
    // 公开端点口径：带租户头定位、不带 Authorization
    const headers = init?.headers as Record<string, string>
    expect(headers['X-Tenant-Id']).toBe('7')
    expect(headers['Authorization']).toBeUndefined()
    expect(getAuthToken()).toBeNull()
  })

  it('OMS 验证阶段：错码 VERIFICATION_FAILED 原文透传且不触发会话失效处置；对码 SUCCESS 落令牌', async () => {
    const handler = vi.fn()
    setSessionInvalidHandler(handler)
    const badFetch = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'VERIFICATION_FAILED', message: '验证码错误', data: null }, 400),
    )
    const badError = await verifyOmsLogin(realClient(badFetch), 42, '000000').catch((e) => e)
    expect(badError).toBeInstanceOf(ApiError)
    expect((badError as ApiError).code).toBe('VERIFICATION_FAILED')
    expect((badError as ApiError).message).toBe('验证码错误')
    expect(getAuthToken()).toBeNull()
    expect(handler).not.toHaveBeenCalled()

    const okFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          stage: 'SUCCESS',
          account: 'devcust',
          token: 'tok-oms-verified',
          challengeId: null,
          channel: null,
          targetMasked: null,
        }),
      ),
    )
    const stage = await verifyOmsLogin(realClient(okFetch), 42, '123456')
    expect(stage.stage).toBe('SUCCESS')
    const [url, init] = okFetch.mock.calls[0]!
    expect(url).toBe('http://api.test/api/oms/auth/login/verify')
    expect(JSON.parse(init?.body as string)).toEqual({ challengeId: 42, code: '123456' })
    expect(getAuthToken()).toMatchObject({ token: 'tok-oms-verified', end: 'oms' })
  })

  it('会话装配端点：员工 /me 与 OMS /me 路径与令牌携带（契约 v1.0.6）', async () => {
    setAuthToken({ token: 'tok-me', expiresAt: null, account: 'admin', end: 'omp' })
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          end: 'OMP',
          account: 'admin',
          name: '管理员',
          roleId: 3,
          roleName: '运营角色',
          permissions: ['OMP-1.1'],
          warehouses: [{ id: 1, code: 'WH01', name: '一仓', timezone: 'America/Los_Angeles' }],
          customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
        }),
      ),
    )
    const me = await getEmployeeMe(realClient(fetchFn), 'omp')
    expect(me.permissions).toEqual(['OMP-1.1'])
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/omp/auth/me')
    expect((init?.headers as Record<string, string>)['Authorization']).toBe('Bearer tok-me')

    const omsFetch = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          account: 'devcust',
          type: 'ADMIN',
          email: 'dev@example.com',
          phone: '13800000000',
          roleId: null,
          roleName: null,
          permissions: [],
          customer: { id: 11, code: '5PAE001', name: '客户一', status: 'ENABLED' },
          warehouses: [{ id: 1, code: 'WH01', name: '一仓', timezone: 'America/Los_Angeles' }],
        }),
      ),
    )
    const omsMe = await getOmsMe(realClient(omsFetch))
    expect(omsMe.customer.code).toBe('5PAE001')
    expect(omsFetch.mock.calls[0]![0]).toBe('http://api.test/api/oms/auth/me')
  })

  it('菜单装配端点：员工 /menus 与 OMS /menus 路径与令牌携带（契约 OMP v1.0.19 / OMS v1.0.15 / WMS v1.0.18）', async () => {
    setAuthToken({ token: 'tok-menus', expiresAt: null, account: 'admin', end: 'omp' })
    const menusBody = {
      end: 'OMP',
      menus: [
        {
          code: 'omp.customer',
          title: '客户管理',
          path: null,
          placement: null,
          locked: false,
          catalogCode: 'OMP-1',
          sortOrder: 0,
          children: [
            {
              code: 'omp.customer.list',
              title: '客户列表',
              path: '/customer/list',
              placement: null,
              locked: false,
              catalogCode: 'OMP-1.1',
              sortOrder: 0,
              children: [],
            },
          ],
        },
      ],
      pageEntries: [{ code: 'omp.tools.audit-logs', catalogCode: 'OMP-11.1', visible: false }],
    }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(menusBody)))
    const menus = await getEmployeeMenus(realClient(fetchFn), 'omp')
    expect(menus.end).toBe('OMP')
    expect(menus.pageEntries).toEqual([
      { code: 'omp.tools.audit-logs', catalogCode: 'OMP-11.1', visible: false },
    ])
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/omp/auth/menus')
    expect((init?.headers as Record<string, string>)['Authorization']).toBe('Bearer tok-menus')

    const wmsFetch = vi.fn<FetchFn>(async () => jsonResponse(ok({ ...menusBody, end: 'WMS' })))
    await getEmployeeMenus(realClient(wmsFetch), 'wms')
    expect(wmsFetch.mock.calls[0]![0]).toBe('http://api.test/api/wms/auth/menus')

    const omsFetch = vi.fn<FetchFn>(async () => jsonResponse(ok({ ...menusBody, end: 'OMS' })))
    const omsMenus = await getOmsMenus(realClient(omsFetch))
    expect(omsMenus.end).toBe('OMS')
    expect(omsFetch.mock.calls[0]![0]).toBe('http://api.test/api/oms/auth/menus')
  })

  it('menuNodesFromDto：下发 → MenuNode 规范化（空 path/非 topbar/未锁定/空 children 不落字段，下发序不重排）', () => {
    const nodes = menuNodesFromDto([
      {
        code: 'wms.settings',
        title: '设置',
        path: '/system',
        placement: 'topbar',
        locked: false,
        catalogCode: 'WMS-12',
        sortOrder: 9,
        children: [],
      },
      {
        code: 'omp.product',
        title: '产品管理',
        path: null,
        placement: null,
        locked: false,
        catalogCode: 'OMP-2',
        sortOrder: 1,
        children: [
          {
            code: 'omp.product.serial-numbers',
            title: '序列号管理',
            path: '/product/serial-numbers',
            placement: null,
            locked: true,
            catalogCode: null,
            sortOrder: 2,
            children: [],
          },
          {
            code: 'omp.product.review',
            title: '产品审核',
            path: '/product/review',
            placement: null,
            locked: false,
            catalogCode: 'OMP-2.1',
            sortOrder: 0,
            children: [],
          },
        ],
      },
    ])
    expect(nodes).toEqual([
      { code: 'wms.settings', title: '设置', path: '/system', placement: 'topbar' },
      {
        code: 'omp.product',
        title: '产品管理',
        children: [
          {
            code: 'omp.product.serial-numbers',
            title: '序列号管理',
            path: '/product/serial-numbers',
            locked: true,
          },
          { code: 'omp.product.review', title: '产品审核', path: '/product/review' },
        ],
      },
    ])
  })

  it('deviceId：前端生成、会话级保持（同会话稳定、存储落点为 sessionStorage）', () => {
    const first = getDeviceId()
    expect(first.startsWith('web-')).toBe(true)
    expect(getDeviceId()).toBe(first)
    expect(sessionStorage.getItem('fleex-device-id')).toBe(first)
    expect(localStorage.getItem('fleex-device-id')).toBeNull()
    clearDeviceId()
    expect(getDeviceId()).not.toBe(first)
  })

  it('deviceId：VITE_DEVICE_ID 构建期覆盖恒返回固定值且不落存储（测试环境注入）', () => {
    // 构建期 env 经 resolveApiConfig().deviceId 进入（Vite 静态替换，
    // 单测以 configureApi 同口径注入覆盖值验证 getDeviceId 分支）
    expect(resolveApiConfig().deviceId).toBe('')
    configureApi({ deviceId: 'dev-automation-device' })
    expect(getDeviceId()).toBe('dev-automation-device')
    expect(getDeviceId()).toBe('dev-automation-device')
    expect(sessionStorage.getItem('fleex-device-id')).toBeNull()
    resetApiConfig()
    // 覆盖撤除后恢复默认生成口径
    expect(getDeviceId().startsWith('web-')).toBe(true)
  })

  it('登录失败：AUTH_FAILED 以 ApiError 透传且不落令牌、不触发会话失效处置', async () => {
    const handler = vi.fn()
    setSessionInvalidHandler(handler)
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'AUTH_FAILED', message: '账号或密码错误', data: null }, 401),
    )
    const client = realClient(fetchFn)
    const error = await loginEmployee(client, 'wms', 'nobody', 'bad').catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('AUTH_FAILED')
    expect((error as ApiError).message).toBe('账号或密码错误')
    expect(getAuthToken()).toBeNull()
    expect(handler).not.toHaveBeenCalled()
  })

  it('业务请求 401 SESSION_INVALID：清令牌、置提示标记、回调处置钩子，错误仍透传', async () => {
    setAuthToken({ token: 'tok-dead', expiresAt: null, account: 'admin', end: 'omp' })
    const handler = vi.fn()
    setSessionInvalidHandler(handler)
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'SESSION_INVALID', message: '会话已失效，请重新登录', data: null }, 401),
    )
    const client = realClient(fetchFn)
    const error = await client.get('/api/omp/warnings').catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('SESSION_INVALID')
    expect(getAuthToken()).toBeNull()
    expect(sessionStorage.getItem('fleex-auth-token-omp')).toBeNull()
    expect(handler).toHaveBeenCalledTimes(1)
    expect(consumeSessionInvalidNotice()).toBe(true)
    expect(consumeSessionInvalidNotice()).toBe(false)
  })

  it('OMS account 归一：页面自报账号与令牌不一致时，请求按令牌账号发出', async () => {
    setAuthToken({ token: 'tok-oms-2', expiresAt: null, account: 'devcust', end: 'oms' })
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = realClient(fetchFn)
    await listOmsOutboundOrders(client, 'someone-else')
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/oms/outbound-orders?account=devcust')
    expect((init?.headers as Record<string, string>)['Authorization']).toBe('Bearer tok-oms-2')
  })

  it('登出：带令牌调服务端登出端点，服务端异常也不阻塞本地清令牌', async () => {
    setAuthToken({ token: 'tok-out', expiresAt: null, account: 'admin', end: 'omp' })
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'INTERNAL', message: 'boom', data: null }, 500),
    )
    const client = realClient(fetchFn)
    await expect(logoutFromServer(client, 'omp')).resolves.toBeUndefined()
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/omp/auth/logout')
    expect((init?.headers as Record<string, string>)['Authorization']).toBe('Bearer tok-out')
    expect(getAuthToken()).toBeNull()
  })

  it('mock 模式口径隔离：即使持有令牌，业务请求仍带 X-Tenant-Id、不带 Authorization', async () => {
    setAuthToken({ token: 'tok-mock', expiresAt: null, account: 'admin', end: 'omp' })
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    await client.get('/api/omp/warnings')
    const [, init] = fetchFn.mock.calls[0]!
    const headers = init?.headers as Record<string, string>
    expect(headers['X-Tenant-Id']).toBe('7')
    expect(headers['Authorization']).toBeUndefined()
  })
})

describe('WMS 异常件处理端点组（契约 WMS v1.0.7，后端 §25.4）', () => {
  it('队列：warehouseId 必填 + type/status 筛选参数与契约对齐（空筛选不下发）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsExceptionParcels(client, 21, { type: 'DAMAGED', status: 'OPEN' })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/exception-parcels?warehouseId=21&type=DAMAGED&status=OPEN',
    )
    await listWmsExceptionParcels(client, 21)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/exception-parcels?warehouseId=21',
    )
  })

  it('登记与动作：路径与请求体形状（登记必填三项、销毁 confirmed、处置去向）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 31 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await registerWmsExceptionParcel(client, {
      warehouseId: 21,
      type: 'DAMAGED',
      qty: 2,
      locationId: 301,
      trackingNo: 'MUSETEST-TRK-201',
    })
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/exception-parcels')
    expect(JSON.parse(fetchFn.mock.calls[0]![1]?.body as string)).toMatchObject({
      warehouseId: 21,
      type: 'DAMAGED',
      qty: 2,
      locationId: 301,
    })
    await moveWmsExceptionParcelToAbnormalZone(client, 31)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/move-to-abnormal-zone',
    )
    await convertWmsExceptionParcelToClaim(client, 31)
    expect(fetchFn.mock.calls[2]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/convert-to-claim',
    )
    await confirmWmsExceptionParcelDisposition(client, 31, {
      dispositionCode: 'EXC_TO_DEFECTIVE',
      defectiveLocationId: 302,
      destination: '次品暂存区',
    })
    expect(fetchFn.mock.calls[3]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/confirm-disposition',
    )
    expect(JSON.parse(fetchFn.mock.calls[3]![1]?.body as string)).toEqual({
      dispositionCode: 'EXC_TO_DEFECTIVE',
      defectiveLocationId: 302,
      destination: '次品暂存区',
    })
    await requestWmsExceptionParcelDestruction(client, 31, { confirmed: true })
    expect(fetchFn.mock.calls[4]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/request-destruction',
    )
    expect(JSON.parse(fetchFn.mock.calls[4]![1]?.body as string)).toEqual({ confirmed: true })
    await approveWmsExceptionParcelDestruction(client, 31)
    expect(fetchFn.mock.calls[5]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/approve-destruction',
    )
    await rejectWmsExceptionParcelDestruction(client, 31)
    expect(fetchFn.mock.calls[6]![0]).toBe(
      'http://api.test/api/wms/exception-parcels/31/reject-destruction',
    )
    await getWmsExceptionParcelDetail(client, 31)
    expect(fetchFn.mock.calls[7]![0]).toBe('http://api.test/api/wms/exception-parcels/31')
    await listWmsExceptionParcelActions(client, 31)
    expect(fetchFn.mock.calls[8]![0]).toBe('http://api.test/api/wms/exception-parcels/31/actions')
  })

  it('非法状态 400：ILLEGAL_STATE_TRANSITION 错误码与后端文案原文透传', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        {
          code: 'ILLEGAL_STATE_TRANSITION',
          message: '异常件已关闭，不可再执行该操作',
          data: null,
        },
        400,
      ),
    )
    const client = createApiClient({ fetchFn })
    const error = await moveWmsExceptionParcelToAbnormalZone(client, 31).catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('ILLEGAL_STATE_TRANSITION')
    expect((error as ApiError).message).toBe('异常件已关闭，不可再执行该操作')
    expect((error as ApiError).status).toBe(400)
  })

  it('队列行映射：三来源字段直传，客户目录回填、未命中如实数值 ID，SKU 以 productId 呈现', () => {
    const base: ExceptionParcelQueueItemDto = {
      source: 'SITE_PARCEL',
      sourceId: 31,
      docNo: 'EX2612070001',
      type: 'DAMAGED',
      status: 'PENDING',
      queue: 'WMS_EXCEPTION',
      warehouseId: 21,
      customerId: 11,
      trackingNo: 'MUSETEST-TRK-201',
      productId: 61,
      qty: 2,
      locationId: 301,
      locationCode: 'MUSEKW01',
      refDocNo: 'IB2612060002',
      registeredAt: '2026-12-07T03:20:00Z',
      dispositionCode: null,
    }
    const directory = new Map([[11, '5PAE001']])
    const row = exceptionQueueItemFromDto(base, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: directory,
    })
    expect(row.key).toBe('SITE_PARCEL:31')
    expect(row.customerCode).toBe('5PAE001')
    expect(row.sku).toBe('61')
    expect(row.locationCode).toBe('MUSEKW01')
    expect(row.refDocNo).toBe('IB2612060002')
    expect(row.dispositionCode).toBeNull()
    // 队列行单读 dispositionCode（契约 WMS v1.0.17；Backend 已对齐队列行
    // 字段名，backend/README §57）
    const contractRow = exceptionQueueItemFromDto(
      { ...base, dispositionCode: 'EXC_RESTORED' },
      { warehouseCode: 'MUSEZIYING', customerCodeById: directory },
    )
    expect(contractRow.dispositionCode).toBe('EXC_RESTORED')
    // 旧名 disposition 不再被消费：仅含旧名的 wire 数据解析为空（未命中回落）
    const legacyWire = {
      ...base,
      disposition: 'EXC_RETURNED',
    } as unknown as ExceptionParcelQueueItemDto
    const legacyRow = exceptionQueueItemFromDto(legacyWire, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: directory,
    })
    expect(legacyRow.dispositionCode).toBeNull()
    const claimRow = exceptionQueueItemFromDto(
      { ...base, source: 'CLAIM_ORDER', sourceId: 7, customerId: 99, productId: null },
      { warehouseCode: 'MUSEZIYING', customerCodeById: directory },
    )
    expect(claimRow.customerCode).toBe('99')
    expect(claimRow.sku).toBeNull()
  })

  it('详情映射：单据 + 全量留痕挂载，落点编码由队列行带入、次品库位 ID 形如实呈现', () => {
    const detail: ExceptionParcelDetailDto = {
      parcel: {
        id: 31,
        docNo: 'EX2612070001',
        warehouseId: 21,
        customerId: 11,
        trackingNo: 'MUSETEST-TRK-201',
        productId: 61,
        qty: 2,
        type: 'DAMAGED',
        sourceDocNo: 'IB2612060002',
        locationId: 301,
        status: 'CLOSED',
        dispositionCode: 'EXC_TO_DEFECTIVE',
        dispositionDestination: '次品暂存区',
        defectiveLocationId: 302,
        convertedClaimDocNo: null,
        remark: null,
        closedAt: '2026-12-07T05:00:00Z',
        createdAt: '2026-12-07T03:20:00Z',
      },
      actions: [
        {
          id: 1,
          parcelId: 31,
          action: 'REGISTER',
          fromStatus: null,
          toStatus: 'PENDING',
          detail: '落点 MUSEKW01，件数 2',
          remark: null,
          createdBy: 'wms-admin',
          createdAt: '2026-12-07T03:20:00Z',
        },
        {
          id: 2,
          parcelId: 31,
          action: 'CONFIRM_DISPOSITION',
          fromStatus: 'PENDING',
          toStatus: 'CLOSED',
          detail: '处置去向：TO_DEFECTIVE',
          remark: null,
          createdBy: 'wms-admin',
          createdAt: '2026-12-07T05:00:00Z',
        },
      ],
    }
    const record = exceptionDetailToRecord(detail, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: new Map([[11, '5PAE001']]),
      locationCode: 'MUSEKW01',
    })
    expect(record.docNo).toBe('EX2612070001')
    expect(record.dispositionCode).toBe('EXC_TO_DEFECTIVE')
    expect(record.dispositionDestination).toBe('次品暂存区')
    expect(record.locationCode).toBe('MUSEKW01')
    expect(record.defectiveLocationCode).toBe('ID:302')
    expect(record.registeredAtIso).toBe('2026-12-07T03:20:00Z')
    expect(record.actions.map((a) => a.action)).toEqual(['REGISTER', 'CONFIRM_DISPOSITION'])
    expect(record.actions[1]?.createdBy).toBe('wms-admin')
  })
})

describe('处置簇端点（D0010，契约 WMS v1.0.17，后端 §42/§56）', () => {
  const STATE_DTO: DispositionStateDto = {
    id: 2,
    code: 'REPAIR_RETURN',
    name: '返修商家',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    scope: 'RETURN_LINE',
    billingAction: 'REPAIR_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 2,
  }
  const DISPOSAL_DTO: DefectiveDisposalDto = {
    id: 7,
    docNo: 'DSP00000007',
    inventoryId: 2,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: 102,
    qty: 1,
    destination: '有资质回收商',
    remark: null,
    operator: 'wms-admin',
    approver: null,
    status: 'PENDING_APPROVAL',
    requestedAt: '2026-12-08T03:20:00Z',
    executedAt: null,
    feeDocNo: null,
  }

  it('处置状态三面：列表 GET、新增 POST 形状、修改 PUT 动词与补丁体', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([STATE_DTO])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listDispositionStates(client)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/disposition-states')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('GET')

    await createDispositionState(client, {
      code: 'GRADE_B_STOCK',
      name: 'B 级次品入库',
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      billingAction: null,
      destinationRequired: false,
      sortOrder: 4,
    })
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/wms/disposition-states')
    expect(fetchFn.mock.calls[1]![1]?.method).toBe('POST')
    expect(JSON.parse(String(fetchFn.mock.calls[1]![1]?.body))).toEqual({
      code: 'GRADE_B_STOCK',
      name: 'B 级次品入库',
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      billingAction: null,
      destinationRequired: false,
      sortOrder: 4,
    })

    await updateDispositionState(client, 9, { enabled: false })
    expect(fetchFn.mock.calls[2]![0]).toBe('http://api.test/api/wms/disposition-states/9')
    expect(fetchFn.mock.calls[2]![1]?.method).toBe('PUT')
    expect(JSON.parse(String(fetchFn.mock.calls[2]![1]?.body))).toEqual({ enabled: false })
  })

  it('处置状态列表按适用面筛选：scope 入 query；新增载荷透传 scope（异常件面建态）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([STATE_DTO])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listDispositionStates(client, 'EXCEPTION_PARCEL')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/disposition-states?scope=EXCEPTION_PARCEL',
    )
    await listDispositionStates(client, 'RETURN_LINE')
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/disposition-states?scope=RETURN_LINE',
    )
    await createDispositionState(client, {
      code: 'EXC_HOLD',
      name: '暂存待确认',
      actionType: 'RESTORE',
      targetPart: 'DEFECTIVE',
      scope: 'EXCEPTION_PARCEL',
      billingAction: null,
      destinationRequired: true,
      sortOrder: 20,
    })
    expect(JSON.parse(String(fetchFn.mock.calls[2]![1]?.body))).toEqual({
      code: 'EXC_HOLD',
      name: '暂存待确认',
      actionType: 'RESTORE',
      targetPart: 'DEFECTIVE',
      scope: 'EXCEPTION_PARCEL',
      billingAction: null,
      destinationRequired: true,
      sortOrder: 20,
    })
  })

  it('处置状态新增重复代码：400 VALIDATION_FAILED 原文透传', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        { code: 'VALIDATION_FAILED', message: '处置状态代码已存在: DISPOSE', data: null },
        400,
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const error = await createDispositionState(client, {
      code: 'DISPOSE',
      name: '弃置二号',
      actionType: 'DISPOSE',
      targetPart: 'DEFECTIVE',
      billingAction: null,
      destinationRequired: true,
      sortOrder: 4,
    }).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('VALIDATION_FAILED')
    expect((error as ApiError).message).toBe('处置状态代码已存在: DISPOSE')
  })

  it('退件次品处置与销毁申请：路径与请求体形状（dispositionCode 数据驱动）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ id: 5, docNo: 'RT2612080001', status: 'PROCESSED' })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await processWmsReturnDefective(client, 5, {
      lineId: 51,
      dispositionCode: 'REPAIR_RETURN',
      locationId: null,
      destination: '商家售后仓',
    })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/return-orders/5/process-defective',
    )
    expect(JSON.parse(String(fetchFn.mock.calls[0]![1]?.body))).toEqual({
      lineId: 51,
      dispositionCode: 'REPAIR_RETURN',
      locationId: null,
      destination: '商家售后仓',
    })
    await requestWmsReturnDestruction(client, 5, { lineId: 51, locationId: 102, confirmed: true })
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/return-orders/5/request-destruction',
    )
    expect(JSON.parse(String(fetchFn.mock.calls[1]![1]?.body))).toEqual({
      lineId: 51,
      locationId: 102,
      confirmed: true,
    })
  })

  it('DISPOSE 直执 400 原文透传（指向 requestDestruction）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        {
          code: 'VALIDATION_FAILED',
          message: '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
          data: null,
        },
        400,
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const error = await processWmsReturnDefective(client, 5, {
      lineId: 51,
      dispositionCode: 'DISPOSE',
      destination: '销毁场',
    }).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).message).toBe(
      '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
    )
  })

  it('弃置单五面：申请体、列表参数（warehouseId 必填 + status 可选）、详情与审批路径', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(DISPOSAL_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await requestDefectiveDisposal(client, {
      inventoryId: 2,
      qty: 1,
      destination: '有资质回收商',
      remark: null,
      confirmed: true,
    })
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/inventory/defective-disposals')
    expect(JSON.parse(String(fetchFn.mock.calls[0]![1]?.body))).toEqual({
      inventoryId: 2,
      qty: 1,
      destination: '有资质回收商',
      remark: null,
      confirmed: true,
    })
    await listDefectiveDisposals(client, 21)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/inventory/defective-disposals?warehouseId=21',
    )
    await listDefectiveDisposals(client, 21, 'PENDING_APPROVAL')
    expect(fetchFn.mock.calls[2]![0]).toBe(
      'http://api.test/api/wms/inventory/defective-disposals?warehouseId=21&status=PENDING_APPROVAL',
    )
    await getDefectiveDisposal(client, 7)
    expect(fetchFn.mock.calls[3]![0]).toBe(
      'http://api.test/api/wms/inventory/defective-disposals/7',
    )
    await approveDefectiveDisposal(client, 7)
    expect(fetchFn.mock.calls[4]![0]).toBe(
      'http://api.test/api/wms/inventory/defective-disposals/7/approve',
    )
    expect(fetchFn.mock.calls[4]![1]?.method).toBe('POST')
    await rejectDefectiveDisposal(client, 7)
    expect(fetchFn.mock.calls[5]![0]).toBe(
      'http://api.test/api/wms/inventory/defective-disposals/7/reject',
    )
  })

  it('弃置申请未确认：DESTRUCTION_APPROVAL_REQUIRED 原文透传', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        {
          code: 'DESTRUCTION_APPROVAL_REQUIRED',
          message: '弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
          data: null,
        },
        400,
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const error = await requestDefectiveDisposal(client, {
      inventoryId: 2,
      qty: 1,
      destination: '有资质回收商',
      confirmed: false,
    }).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('DESTRUCTION_APPROVAL_REQUIRED')
    expect((error as ApiError).message).toBe(
      '弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
    )
  })

  it('弃置单映射：目录回填代码，未命中回落数值 ID', () => {
    const record = defectiveDisposalFromDto(DISPOSAL_DTO, {
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
      locationCodeById: new Map([[102, 'MUSEKW02']]),
    })
    expect(record.customerCode).toBe('5PAE001')
    expect(record.sku).toBe('MUSETESTSKU01')
    expect(record.locationCode).toBe('MUSEKW02')
    const fallback = defectiveDisposalFromDto(DISPOSAL_DTO, {})
    expect(fallback.customerCode).toBe('11')
    expect(fallback.sku).toBe('31')
    expect(fallback.locationCode).toBe('102')
  })
})

describe('OMS 入库读面与动作（契约 v1.0.13 接真包 + v1.0.14 real 升级小包）', () => {
  it('状态回读/提交/取消/差异四端点路径与参数逐字对齐', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok('SUBMITTED')))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const status = await getOmsInboundOrderStatus(client, 'devcust', 41)
    expect(status).toBe('SUBMITTED')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/41/status?account=devcust',
    )

    const entity = {
      id: 41,
      docNo: 'IB2612090001',
      customerId: 11,
      warehouseId: 21,
      arrivalType: 'CARTON',
      loadingType: null,
      trackingNo: 'TRK-1',
      stagingLocationId: null,
      status: 'PENDING_REVIEW',
      hasAbnormal: false,
      blockedReason: null,
    }
    const postFn = vi.fn<FetchFn>(async () => jsonResponse(ok(entity)))
    const postClient = createApiClient({ baseUrl: 'http://api.test', fetchFn: postFn })
    const submitted = await submitOmsInboundOrder(postClient, 'musetest', 41)
    expect(submitted.status).toBe('PENDING_REVIEW')
    expect(postFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/41/submit?account=musetest',
    )
    expect(postFn.mock.calls[0]![1]?.method).toBe('POST')
    await cancelOmsInboundOrder(postClient, 'musetest', 41)
    expect(postFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/41/cancel?account=musetest',
    )

    const listFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const listClient = createApiClient({ baseUrl: 'http://api.test', fetchFn: listFn })
    await listOmsInboundDiscrepancies(listClient, 11)
    expect(listFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/discrepancies?customerId=11',
    )
  })

  it('后端状态标签：十态与 InboundService.STATUS_LABEL 逐字一致，未知值回落原文', () => {
    expect(inboundStatusLabelFromApi('DRAFT')).toBe('新建')
    expect(inboundStatusLabelFromApi('PENDING_REVIEW')).toBe('待审核')
    expect(inboundStatusLabelFromApi('REJECTED')).toBe('已驳回')
    expect(inboundStatusLabelFromApi('SUBMITTED')).toBe('待入库')
    expect(inboundStatusLabelFromApi('RECEIVING')).toBe('收货中')
    expect(inboundStatusLabelFromApi('RECEIVED')).toBe('已收货')
    expect(inboundStatusLabelFromApi('PUTAWAY_IN_PROGRESS')).toBe('上架中')
    expect(inboundStatusLabelFromApi('COMPLETED')).toBe('已完成')
    expect(inboundStatusLabelFromApi('CANCELLING')).toBe('取消中')
    expect(inboundStatusLabelFromApi('CANCELLED')).toBe('已取消')
    expect(inboundStatusLabelFromApi('SOME_FUTURE_STATE')).toBe('SOME_FUTURE_STATE')
  })

  it('客户差异映射：状态口径复用详情映射，SKU 无回读置空串不臆造', () => {
    const base = {
      id: 71,
      inboundOrderId: 41,
      inboundLineId: 51,
      customerId: 11,
      warehouseId: 21,
      forecastQty: 10,
      receivedQty: 7,
      diffQty: 3,
    }
    const shortage = omsDiscrepancyFromDto(
      { ...base, type: 'SHORTAGE', status: 'PENDING_CONFIRM' },
      { inboundOrderCode: 'IB2612090001', customerCode: '5PAE001' },
    )
    expect(shortage).toMatchObject({
      id: '71',
      inboundOrderCode: 'IB2612090001',
      customerCode: '5PAE001',
      sku: '',
      kind: 'shortage',
      status: 'pending_topup',
      diffQty: 3,
      closeReason: null,
    })
    const overageConfirmed = omsDiscrepancyFromDto(
      { ...base, id: 72, type: 'OVERAGE', status: 'CONFIRMED' },
      { inboundOrderCode: 'IB2612090001', customerCode: '5PAE001' },
    )
    expect(overageConfirmed.status).toBe('closed_customer')
    const topup = omsDiscrepancyFromDto(
      { ...base, id: 73, type: 'SHORTAGE', status: 'TOPUP_RECEIVED' },
      { inboundOrderCode: 'IB2612090001', customerCode: '5PAE001' },
    )
    expect(topup.status).toBe('closed_topup')
  })

  it('客户维度列表（v1.0.14）：路径与筛选/分页参数逐字对齐，account 定范围不带 customerId', async () => {
    const pageDto = { items: [], total: 0, page: 0, size: 10 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(pageDto)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await listOmsInboundOrders(client, 'musetest', {
      status: 'RECEIVED',
      warehouseId: 21,
      keyword: 'TRK-1',
      createdFrom: '2026-12-09T00:00:00.000Z',
      createdTo: '2026-12-09T23:59:59.999Z',
      page: 0,
      size: 10,
    })
    expect(result).toEqual(pageDto)
    const url = fetchFn.mock.calls[0]![0]
    expect(url).toBe(
      'http://api.test/api/oms/inbound-orders?account=musetest&status=RECEIVED&warehouseId=21' +
        '&keyword=TRK-1&createdFrom=2026-12-09T00%3A00%3A00.000Z&createdTo=2026-12-09T23%3A59%3A59.999Z&page=0&size=10',
    )
    expect(url).not.toContain('customerId')
    await listOmsInboundOrders(client, 'musetest')
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/inbound-orders?account=musetest',
    )
  })

  it('行级详情（v1.0.14）：路径逐字对齐；详情映射出行三量、箱明细与差异 SKU 解析', async () => {
    const detail = {
      order: {
        id: 41,
        docNo: 'IB2612090001',
        customerId: 11,
        warehouseId: 21,
        arrivalType: 'CARTON',
        loadingType: 'PALLETIZED',
        trackingNo: 'TRK-1',
        stagingLocationId: null,
        status: 'RECEIVED',
        hasAbnormal: true,
        blockedReason: null,
        createdAt: '2026-12-09T01:00:00Z',
      },
      lines: [
        {
          id: 51,
          inboundOrderId: 41,
          productId: 31,
          forecastQty: 10,
          receivedQty: 7,
          putawayQty: 3,
        },
      ],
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
        {
          id: 62,
          inboundOrderId: 41,
          boxMarkNo: 'BOX-MARK-2',
          boxBarcode: 'BC-2',
          productId: 99,
          qty: 3,
          asBox: true,
          putawayOrderId: null,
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
    }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(detail)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const dto = await getOmsInboundOrderDetail(client, 'musetest', 41)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/41?account=musetest',
    )
    const ctx = {
      warehouseCode: 'MUSEWH01',
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
    }
    const record = omsInboundDetailToOrder(dto, ctx)
    expect(record.code).toBe('IB2612090001')
    expect(record.status).toBe('received')
    expect(record.lines).toEqual([
      {
        id: 51,
        productId: 31,
        sku: 'MUSETESTSKU01',
        forecastQty: 10,
        receivedQty: 7,
        putawayQty: 3,
      },
    ])
    expect(record.boxes).toEqual([
      {
        boxMarkNo: 'BOX-MARK-1',
        boxBarcode: '',
        sku: 'MUSETESTSKU01',
        qty: 7,
        asBox: false,
        putawayOrderId: 91,
      },
      // 产品目录未命中：SKU 如实回落数值 ID，不臆造
      {
        boxMarkNo: 'BOX-MARK-2',
        boxBarcode: 'BC-2',
        sku: '99',
        qty: 3,
        asBox: true,
        putawayOrderId: null,
      },
    ])
    const discs = inboundDiscrepanciesFromDetail(dto, ctx)
    expect(discs).toHaveLength(1)
    expect(discs[0]).toMatchObject({ id: '71', sku: 'MUSETESTSKU01', status: 'pending_topup' })
  })

  it('箱明细映射：条码可空回空串、整箱标记与上架单 ID 透传', () => {
    const box = inboundBoxFromDto(
      {
        id: 61,
        inboundOrderId: 41,
        boxMarkNo: 'M1',
        boxBarcode: null,
        productId: 31,
        qty: 5,
        asBox: true,
        putawayOrderId: null,
      },
      new Map([[31, 'SKU31']]),
    )
    expect(box).toEqual({
      boxMarkNo: 'M1',
      boxBarcode: '',
      sku: 'SKU31',
      qty: 5,
      asBox: true,
      putawayOrderId: null,
    })
  })

  it('差异确认（v1.0.14）：POST 路径与 account 参数逐字对齐，回确认后实体', async () => {
    const confirmed = {
      id: 71,
      inboundOrderId: 41,
      inboundLineId: 51,
      customerId: 11,
      warehouseId: 21,
      type: 'SHORTAGE',
      forecastQty: 10,
      receivedQty: 7,
      diffQty: 3,
      status: 'CONFIRMED',
    }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(confirmed)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await confirmOmsInboundDiscrepancy(client, 'musetest', 71)
    expect(result.status).toBe('CONFIRMED')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/discrepancies/71/confirm?account=musetest',
    )
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('POST')
  })
})
