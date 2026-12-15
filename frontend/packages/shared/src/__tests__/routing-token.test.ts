import { beforeEach, describe, expect, it } from 'vitest'
import {
  connectOmpPlatformCustomToken,
  connectPlatformCustomTokenLocal,
  getOmpWarehouseRoutingConfig,
  getWarehouseRoutingConfigLocal,
  importCarrierZonesLocal,
  importOmpCarrierZones,
  listCarrierZonesLocal,
  listOmpCarrierZones,
  outboundOrderFromDto,
  platformConnectionFromDto,
  resetPlatformMockState,
  resetWarehouseRoutingMockState,
  saveOmpWarehouseRoutingConfig,
  saveWarehouseRoutingConfigLocal,
  upsertCarrierZoneLocal,
  upsertOmpCarrierZone,
  type ApiClient,
  type OutboundOrderDto,
  type PlatformConnectionDto,
} from '../index'

type Call = { method: string; url: string; body?: unknown; query?: unknown }
function stubClient(calls: Call[]): ApiClient {
  return {
    get: async (url: string, query?: unknown) => {
      calls.push({ method: 'GET', url, query })
      return {} as never
    },
    post: async (url: string, body?: unknown, query?: unknown) => {
      calls.push({ method: 'POST', url, body, query })
      return {} as never
    },
    put: async (url: string, body?: unknown, query?: unknown) => {
      calls.push({ method: 'PUT', url, body, query })
      return {} as never
    },
  } as unknown as ApiClient
}

describe('选仓配置/zone mock 引擎（D0018）', () => {
  beforeEach(() => resetWarehouseRoutingMockState())

  it('未配置回 null；保存后回读，优先级重复拒绝', () => {
    expect(getWarehouseRoutingConfigLocal(99)).toBeNull()
    const saved = saveWarehouseRoutingConfigLocal(1, {
      enabled: true,
      carrierCode: 'UPS',
      priorityWarehouseIds: [2, 1],
    })
    expect(saved).toEqual({
      customerId: 1,
      enabled: true,
      carrierCode: 'UPS',
      priorityWarehouseIds: [2, 1],
    })
    expect(getWarehouseRoutingConfigLocal(1)?.enabled).toBe(true)
    expect(() =>
      saveWarehouseRoutingConfigLocal(1, {
        enabled: true,
        carrierCode: 'UPS',
        priorityWarehouseIds: [1, 1],
      }),
    ).toThrow(/重复/)
    expect(() =>
      saveWarehouseRoutingConfigLocal(1, {
        enabled: true,
        carrierCode: ' ',
        priorityWarehouseIds: [],
      }),
    ).toThrow(/承运商/)
  })

  it('zone 单行 upsert 校验邮编段与 zone 正整数；整表导入同仓同承运商替换', () => {
    const row = upsertCarrierZoneLocal({
      warehouseId: 1,
      carrierCode: 'USPS',
      zipFrom: '90000',
      zipTo: '96199',
      zone: 2,
    })
    expect(row.zone).toBe(2)
    upsertCarrierZoneLocal({
      warehouseId: 1,
      carrierCode: 'USPS',
      zipFrom: '90000',
      zipTo: '96199',
      zone: 3,
    })
    expect(listCarrierZonesLocal(1, 'USPS')).toHaveLength(1)
    expect(listCarrierZonesLocal(1, 'USPS')[0].zone).toBe(3)
    expect(() =>
      upsertCarrierZoneLocal({
        warehouseId: 1,
        carrierCode: 'USPS',
        zipFrom: '96199',
        zipTo: '90000',
        zone: 2,
      }),
    ).toThrow(/邮编/)
    expect(() =>
      upsertCarrierZoneLocal({
        warehouseId: 1,
        carrierCode: 'USPS',
        zipFrom: '10000',
        zipTo: '19999',
        zone: 0,
      }),
    ).toThrow(/zone/)
    const imported = importCarrierZonesLocal(1, 'USPS', [
      { zipFrom: '10000', zipTo: '19999', zone: 8 },
      { zipFrom: '20000', zipTo: '29999', zone: 7 },
    ])
    expect(imported).toBe(2)
    expect(listCarrierZonesLocal(1, 'USPS').map((z) => z.zone)).toEqual([8, 7])
    expect(() =>
      importCarrierZonesLocal(1, 'USPS', [{ zipFrom: '30000', zipTo: '20000', zone: 5 }]),
    ).toThrow()
    // 导入失败不替换既有表（全行校验后落库）
    expect(listCarrierZonesLocal(1, 'USPS')).toHaveLength(2)
  })

  it('real 五端点 URL/查询/body 逐字', async () => {
    const calls: Call[] = []
    const client = stubClient(calls)
    await getOmpWarehouseRoutingConfig(client, 7)
    await saveOmpWarehouseRoutingConfig(client, 7, {
      enabled: true,
      carrierCode: 'UPS',
      priorityWarehouseIds: [2, 1],
    })
    await listOmpCarrierZones(client, 2, 'UPS')
    await upsertOmpCarrierZone(client, {
      warehouseId: 2,
      carrierCode: 'UPS',
      zipFrom: '90000',
      zipTo: '96199',
      zone: 2,
    })
    await importOmpCarrierZones(client, 2, 'UPS', [{ zipFrom: '10000', zipTo: '19999', zone: 8 }])
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'GET /api/omp/warehouse-routing/config',
      'PUT /api/omp/warehouse-routing/config',
      'GET /api/omp/warehouse-routing/zones',
      'POST /api/omp/warehouse-routing/zones',
      'POST /api/omp/warehouse-routing/zones/import',
    ])
    expect(calls[0].query).toEqual({ customerId: 7 })
    expect(calls[1].query).toEqual({ customerId: 7 })
    expect(calls[2].query).toEqual({ warehouseId: 2, carrierCode: 'UPS' })
    expect(calls[1].body).toEqual({
      enabled: true,
      carrierCode: 'UPS',
      priorityWarehouseIds: [2, 1],
    })
    expect(calls[4].body).toEqual({
      warehouseId: 2,
      carrierCode: 'UPS',
      rows: [{ zipFrom: '10000', zipTo: '19999', zone: 8 }],
    })
  })
})

describe('Shopify custom token mock + DTO（backend §96）', () => {
  beforeEach(() => resetPlatformMockState())

  it('录入即授权、authMethod/hasWebhookSecret 呈现、坏 token 拒绝不改状态', () => {
    const conn = connectPlatformCustomTokenLocal(2, {
      accessToken: 'shpat_demo_token_value',
      webhookSecret: 'shpss_demo_secret',
    })
    expect(conn.status).toBe('AUTHORIZED')
    expect(conn.authMethod).toBe('CUSTOM_TOKEN')
    expect(conn.hasWebhookSecret).toBe(true)
    expect(JSON.stringify(conn)).not.toContain('shpat_demo_token_value')
    expect(() => connectPlatformCustomTokenLocal(2, { accessToken: '  ' })).toThrow(/token/)
    expect(() => connectPlatformCustomTokenLocal(2, { accessToken: 'invalid-token' })).toThrow(
      /校验失败/,
    )
  })

  it('DTO authMethod/hasWebhookSecret 映射，缺省回落 OAUTH/false；real 端点逐字', async () => {
    const dto = {
      id: 9,
      customerId: 1,
      platformCode: 'shopify',
      shopCode: 'demo.myshopify.com',
      shopName: null,
      storeId: null,
      integrationConnectionId: 109,
      status: 'AUTHORIZED',
      authMethod: 'CUSTOM_TOKEN',
      hasWebhookSecret: true,
      scopes: 'read_orders',
      tokenExpiresAt: null,
      refreshExpiresAt: null,
      authorizedAt: null,
      orderWatermark: null,
      lastInventorySyncAt: null,
      inventorySyncEnabled: false,
      inventoryMode: 'RATIO',
      syncRatioPercent: 100,
      fixedQty: 0,
      thresholdQty: 0,
      thresholdAction: 'SKIP',
      defaultChannelCode: null,
      remark: null,
      createdAt: '2026-12-15T00:00:00Z',
      updatedAt: '2026-12-15T00:00:00Z',
    } as PlatformConnectionDto
    const mapped = platformConnectionFromDto(dto)
    expect(mapped.authMethod).toBe('CUSTOM_TOKEN')
    expect(mapped.hasWebhookSecret).toBe(true)
    const calls: Call[] = []
    await connectOmpPlatformCustomToken(stubClient(calls), 9, {
      accessToken: 'shpat_x',
      webhookSecret: null,
    })
    expect(calls[0].method).toBe('POST')
    expect(calls[0].url).toBe('/api/omp/integration/platform-connections/9/connect-custom-token')
    expect(calls[0].body).toEqual({ accessToken: 'shpat_x', webhookSecret: null })
  })

  it('出库单选仓留痕三字段 DTO 映射，未启用为 null', () => {
    const dto = {
      id: 1,
      docNo: 'OB1',
      customerId: 1,
      warehouseId: 2,
      channelCode: 'UPS-GND',
      channelType: 'CARRIER',
      recipientName: 'A',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'LA',
      recipientAddress: 'x',
      recipientZip: '90001',
      addressType: null,
      currency: 'USD',
      omsStatus: 'WAREHOUSE_PROCESSING',
      wmsStatus: 'PENDING',
      interceptionStatus: 'NONE',
      reviewed: false,
      actualWeightKg: null,
      labelFileRef: null,
      waveId: null,
      routingCarrier: 'UPS',
      routingZone: 2,
      routingTrace: '候选仓[1:zone5,2:zone2] 选中2',
    } as unknown as OutboundOrderDto
    const record = outboundOrderFromDto(dto, { customerCode: '5PAE001', warehouseCode: 'DEVWH01' })
    expect(record.routingCarrier).toBe('UPS')
    expect(record.routingZone).toBe(2)
    expect(record.routingTrace).toContain('选中2')
  })
})
