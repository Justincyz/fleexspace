import { describe, expect, it, vi } from 'vitest'
import {
  approveOmpProduct,
  createApiClient,
  createOmsBoxType,
  createOmsStore,
  createOmpFeeItem,
  createOmpSourcePlatform,
  deleteOmsProduct,
  feeItemFromDto,
  feeItemToSavePayload,
  listOmsApiKeys,
  listOmsProducts,
  omsProductFromDto,
  rejectOmpProduct,
  resetOmpCustomerOmsPassword,
  setOmsProductRetired,
  storeFromDto,
  type FeeItem,
  type FetchFn,
} from '../api'

/**
 * 主数据簇 API 面单测（主数据簇接线包 2026-12-09，契约 OMS/OMP v1.0.13）：
 * 端点路径/参数与契约逐字对齐（客户端边界 stub fetch 断言）、DTO → 页面
 * Record 映射口径（状态三值、掩码、费用项类别/变量/渠道哨兵互转）、
 * 费用项保存载荷组装（分档链 → 一行无条件规则、重量型 FLAT_PER_TICKET）。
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

const PRODUCT_DTO = {
  id: 7,
  customerId: 11,
  sku: 'SKU-REAL-1',
  barcode: 'BC-1',
  name: '真实产品',
  lengthCm: 10,
  widthCm: 8,
  heightCm: 5,
  weightKg: 0.5,
  declaredPrice: 12.5,
  origin: 'CN',
  type: '普货',
  status: 'REJECTED',
  kind: 'NORMAL',
  retired: false,
  newPending: false,
  reviewReason: '尺寸缺失',
}

describe('产品面端点与映射', () => {
  it('列表 GET /api/oms/products?customerId=；DTO 映射状态/驳回原因/申报价 4 位', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([PRODUCT_DTO])))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    const dtos = await listOmsProducts(client, 11)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/oms/products?customerId=11')
    const record = omsProductFromDto(dtos[0]!, { customerCode: '5PAE001' })
    expect(record.status).toBe('已驳回')
    expect(record.reviewRejectReason).toBe('尺寸缺失')
    expect(record.declaredPrice).toBe('12.5000')
    expect(record.combo).toBe(false)
  })

  it('删除/废弃/审核端点路径与载荷逐字对齐', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(PRODUCT_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await deleteOmsProduct(client, 7, 11, 'devcust')
    expect(fetchFn.mock.calls[0]![0]).toContain('/api/oms/products/7?customerId=11&account=devcust')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('DELETE')
    await setOmsProductRetired(client, 7, 11, 'devcust', true)
    expect(fetchFn.mock.calls[1]![0]).toContain('/api/oms/products/7/retire')
    expect(JSON.parse(fetchFn.mock.calls[1]![1]?.body as string)).toEqual({ retired: true })
    await approveOmpProduct(client, 7)
    expect(fetchFn.mock.calls[2]![0]).toContain('/api/omp/products/7/approve')
    await rejectOmpProduct(client, 7, '尺寸缺失')
    expect(fetchFn.mock.calls[3]![0]).toContain('/api/omp/products/7/reject')
    expect(JSON.parse(fetchFn.mock.calls[3]![1]?.body as string)).toEqual({ reason: '尺寸缺失' })
  })
})

describe('箱型/店铺/来源/API Key 端点', () => {
  it('箱型建 POST /api/oms/box-types 带 customerId+account 参数', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          id: 3,
          customerId: 11,
          barcode: 'BX-1',
          name: '箱',
          lengthCm: 1,
          widthCm: 1,
          heightCm: 1,
          weightKg: 1,
        }),
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await createOmsBoxType(client, 11, 'devcust', {
      barcode: 'BX-1',
      name: '箱',
      lengthCm: 1,
      widthCm: 1,
      heightCm: 1,
      weightKg: 1,
    })
    expect(fetchFn.mock.calls[0]![0]).toContain('/api/oms/box-types?customerId=11&account=devcust')
  })

  it('店铺视图映射：掩码与在册标记直通，明文字段不存在于记录', async () => {
    const record = storeFromDto(
      {
        id: 5,
        customerId: 11,
        sourceCode: 'AMAZON',
        shopCode: 'SHOP-1',
        name: '店',
        siteRegion: 'US',
        authStatus: 'AUTHORIZED',
        syncStatus: 'ENABLED',
        connectionId: null,
        credentialRefMasked: '****9876',
        credentialRefPresent: true,
        extAttrs: {},
        inventorySyncEnabled: true,
      },
      { customerCode: '5PAE001' },
    )
    expect(record.credentialRefMasked).toBe('****9876')
    expect(record.credentialRefPresent).toBe(true)
    expect('credentialRef' in record).toBe(false)
  })

  it('建店 POST /api/oms/stores?account=；来源建 POST /api/omp/source-platforms', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          id: 5,
          customerId: 11,
          sourceCode: 'AMAZON',
          shopCode: 'S1',
          name: '店',
          siteRegion: null,
          authStatus: 'UNAUTHORIZED',
          syncStatus: 'ENABLED',
          connectionId: null,
          credentialRefMasked: null,
          credentialRefPresent: false,
          extAttrs: {},
          inventorySyncEnabled: false,
        }),
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await createOmsStore(client, 'devcust', {
      customerId: 11,
      sourceCode: 'AMAZON',
      shopCode: 'S1',
      name: '店',
      inventorySyncEnabled: false,
    })
    expect(fetchFn.mock.calls[0]![0]).toContain('/api/oms/stores?account=devcust')

    const fetchFn2 = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          id: 9,
          code: 'WALMART',
          name: '沃尔玛',
          sourceType: 'PLATFORM',
          adapterId: null,
          authorizable: true,
        }),
      ),
    )
    const client2 = createApiClient({
      baseUrl: 'http://api.test',
      tenantId: '1',
      fetchFn: fetchFn2,
    })
    await createOmpSourcePlatform(client2, {
      code: 'WALMART',
      name: '沃尔玛',
      sourceType: 'PLATFORM',
      authorizable: true,
    })
    expect(fetchFn2.mock.calls[0]![0]).toContain('/api/omp/source-platforms')
  })

  it('API Key 查询 GET /api/oms/api-keys?customerId=，视图无 secret 字段', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok([
          {
            id: 1,
            customerId: 11,
            appKey: 'AK-REAL',
            appSecretLength: 32,
            appSecretMasked: '********',
            remark: '主账号',
            createdAt: '2026-12-08T00:00:00Z',
            createdBy: 'SYSTEM',
          },
        ]),
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    const dtos = await listOmsApiKeys(client, 11)
    expect(fetchFn.mock.calls[0]![0]).toContain('/api/oms/api-keys?customerId=11')
    expect(dtos[0]!.appSecretMasked).toBe('********')
    expect(dtos[0]!.appSecretLength).toBe(32)
    expect(JSON.stringify(dtos)).not.toContain('appSecret"')
  })

  it('OMP 代管重置密码 POST 路径含客户 id 与账号，载荷只有 newPassword', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(null)))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await resetOmpCustomerOmsPassword(client, 11, 'devcust', 'N3w-Pass!xyz9')
    expect(fetchFn.mock.calls[0]![0]).toContain(
      '/api/omp/customers/11/oms-accounts/devcust/reset-password',
    )
    expect(JSON.parse(fetchFn.mock.calls[0]![1]?.body as string)).toEqual({
      newPassword: 'N3w-Pass!xyz9',
    })
  })
})

describe('费用项映射与保存载荷', () => {
  const pageItem: FeeItem = {
    id: 'fi-1',
    name: '出库拣货费',
    category: '出库操作费',
    billingVariable: '件数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    rules: [
      {
        conditions: [{ field: 'CHANNEL_CODE', operator: 'EQ', value: 'MUSETEST-JDT-USPS' }],
        tiers: [
          { rangeFrom: null, rangeTo: 10, unitPrice: 0.5 },
          { rangeFrom: 10, rangeTo: null, unitPrice: 0.3 },
        ],
      },
    ],
    weightUnit: 'kg',
    weightBasis: '实重',
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    tiers: [
      { upTo: 10, price: 0.5 },
      { upTo: null, price: 0.3 },
    ],
    applicableChannels: 'ALL',
    enabled: true,
  }

  it('保存载荷：类别/变量枚举互转、ALL → [ALL_CHANNELS]、规则按后端模型原样下发（条件三段真实下发）', () => {
    const payload = feeItemToSavePayload(pageItem)
    expect(payload.category).toBe('OUTBOUND_OPERATION')
    expect(payload.calcVariable).toBe('QTY')
    expect(payload.pricingMode).toBe('PER_UNIT')
    expect(payload.applicableChannels).toEqual(['ALL_CHANNELS'])
    expect(payload.rules).toEqual(pageItem.rules)
  })

  it('重量型变量（票总重）保存载荷定价模式 = FLAT_PER_TICKET（记录口径直通）', () => {
    const payload = feeItemToSavePayload({
      ...pageItem,
      billingVariable: '票总重',
      pricingMode: 'FLAT_PER_TICKET',
    })
    expect(payload.calcVariable).toBe('TICKET_WEIGHT')
    expect(payload.pricingMode).toBe('FLAT_PER_TICKET')
  })

  it('FeeItemView 回读映射：rules 逐字段呈现且顺序即回读序（分档不按区间重排）、标量逐字回环', () => {
    const viewRules = [
      {
        conditions: [{ field: 'ARRIVAL_TYPE', operator: 'EQ', value: 'CARTON' }],
        tiers: [
          { rangeFrom: 10, rangeTo: 20, unitPrice: 0.9 },
          { rangeFrom: null, rangeTo: 10, unitPrice: 0.5 },
        ],
      },
      {
        conditions: [
          { field: 'CHANNEL_CODE', operator: 'NE', value: 'MUSETEST-JDT-USPS' },
          { field: 'MAX_SKU_WEIGHT_KG', operator: 'GT', value: '30' },
        ],
        tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1.2 }],
      },
    ]
    const record = feeItemFromDto({
      id: 9,
      tenantId: 1,
      name: '次品处置费',
      category: 'VALUE_ADDED',
      calcVariable: 'DISPOSITION_QTY',
      dispositionAction: 'DISPOSE',
      pricingMode: 'FLAT_PER_TICKET',
      weightUnit: 'KG',
      weightBasis: 'ACTUAL',
      dimDivisor: 5000,
      boxWeightLimitLb: null,
      freeQty: 2,
      minCharge: 1.5,
      maxCharge: null,
      applicableChannels: ['ALL_CHANNELS'],
      enabled: true,
      createdAt: '2026-12-09T00:00:00Z',
      updatedAt: '2026-12-09T00:00:00Z',
      createdBy: 'omp-admin',
      updatedBy: 'omp-admin',
      rules: viewRules,
    })
    expect(record.category).toBe('增值服务')
    expect(record.billingVariable).toBe('DISPOSITION_QTY')
    expect(record.dispositionAction).toBe('DISPOSE')
    expect(record.applicableChannels).toBe('ALL')
    // rules 逐字段一致、顺序与回读一致（首规则分档故意非区间序，钉不重排）
    expect(record.rules).toEqual(viewRules)
    // tiers 派生 = rules[0] 分档链（rangeTo → upTo，顺序不变）
    expect(record.tiers).toEqual([
      { upTo: 20, price: 0.9 },
      { upTo: 10, price: 0.5 },
    ])
    expect(record.pricingMode).toBe('FLAT_PER_TICKET')
    expect(record.dimDivisor).toBe(5000)
    expect(record.freeQty).toBe(2)
    expect(record.minCharge).toBe(1.5)
  })

  it('回读 → 保存回环：rules 与标量逐字段一致（编辑保存不丢条件/分档/标量）', () => {
    const record = feeItemFromDto({
      id: 9,
      tenantId: 1,
      name: '回环费',
      category: 'INBOUND_OPERATION',
      calcVariable: 'QTY',
      dispositionAction: null,
      pricingMode: 'PER_UNIT',
      weightUnit: 'LB',
      weightBasis: 'MAX_ACTUAL_VOLUMETRIC',
      dimDivisor: 166,
      boxWeightLimitLb: 50,
      freeQty: 3,
      minCharge: null,
      maxCharge: 99,
      applicableChannels: ['MUSETEST-JDT-USPS'],
      enabled: false,
      createdAt: '2026-12-09T00:00:00Z',
      updatedAt: '2026-12-09T00:00:00Z',
      createdBy: null,
      updatedBy: null,
      rules: pageItem.rules,
    })
    const payload = feeItemToSavePayload(record)
    expect(payload.rules).toEqual(pageItem.rules)
    expect(payload.pricingMode).toBe('PER_UNIT')
    expect(payload.weightUnit).toBe('LB')
    expect(payload.weightBasis).toBe('MAX_ACTUAL_VOLUMETRIC')
    expect(payload.dimDivisor).toBe(166)
    expect(payload.boxWeightLimitLb).toBe(50)
    expect(payload.freeQty).toBe(3)
    expect(payload.maxCharge).toBe(99)
    expect(payload.applicableChannels).toEqual(['MUSETEST-JDT-USPS'])
    expect(payload.enabled).toBe(false)
  })

  it('POST/PUT 响应（保存后实体、无 rules）映射：rules 为空数组、tiers 派生为空', () => {
    const record = feeItemFromDto({
      id: 9,
      name: '次品处置费',
      category: 'VALUE_ADDED',
      calcVariable: 'DISPOSITION_QTY',
      dispositionAction: 'DISPOSE',
      pricingMode: 'PER_UNIT',
      weightUnit: 'KG',
      weightBasis: 'ACTUAL',
      dimDivisor: null,
      boxWeightLimitLb: null,
      freeQty: 0,
      minCharge: null,
      maxCharge: null,
      applicableChannels: ['ALL_CHANNELS'],
      enabled: true,
    })
    expect(record.rules).toEqual([])
    expect(record.tiers).toEqual([])
  })

  it('建费用项 POST /api/omp/fee-items', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        ok({
          id: 9,
          name: '出库拣货费',
          category: 'OUTBOUND_OPERATION',
          calcVariable: 'QTY',
          dispositionAction: null,
          pricingMode: 'PER_UNIT',
          weightUnit: 'KG',
          weightBasis: 'ACTUAL',
          dimDivisor: null,
          boxWeightLimitLb: null,
          freeQty: 0,
          minCharge: null,
          maxCharge: null,
          applicableChannels: ['ALL_CHANNELS'],
          enabled: true,
        }),
      ),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await createOmpFeeItem(client, feeItemToSavePayload(pageItem))
    expect(fetchFn.mock.calls[0]![0]).toContain('/api/omp/fee-items')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('POST')
  })
})
