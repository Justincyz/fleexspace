import { beforeEach, describe, expect, it } from 'vitest'
import {
  beginPlatformAuthorizationLocal,
  changePlatformSyncSettingsLocal,
  confirmPlatformShipmentLocal,
  createPlatformConnectionLocal,
  disconnectPlatformConnectionLocal,
  listPlatformConnectionsLocal,
  listPlatformLocationMappingsLocal,
  listPlatformSkuMappingsLocal,
  listPlatformSyncRunsLocal,
  pullPlatformOrdersLocal,
  pushPlatformInventoryLocal,
  resetPlatformMockState,
  upsertPlatformLocationMappingLocal,
  upsertPlatformSkuMappingLocal,
} from '../platform'
import {
  beginOmpPlatformAuthorization,
  confirmOmpPlatformShipment,
  createOmpPlatformConnection,
  disconnectOmpPlatformConnection,
  getOmpPlatformConnection,
  listOmpPlatformConnections,
  listOmpPlatformLocationMappings,
  listOmpPlatformSkuMappings,
  listOmpPlatformSyncRuns,
  platformConnectionFromDto,
  pullOmpPlatformOrders,
  pushOmpPlatformInventory,
  updateOmpPlatformSyncSettings,
  upsertOmpPlatformLocationMapping,
  upsertOmpPlatformSkuMapping,
  type ApiClient,
  type PlatformConnectionDto,
} from '../api'

/**
 * 平台层 mock 引擎 + real 端点形状（D0017 B2，契约 OMP v1.0.37 平台
 * 14 操作，backend/README §92）：登记待授权/重复拒绝、授权发起
 * AUTHORIZING、解绑终态不可再授权、同步设置比例守卫、映射 upsert、
 * 手动拉单/库存未启用 SKIPPED/发货确认落同步记录；real 14 端点
 * URL/方法/body 逐字与 DTO 映射（令牌字段不存在）。
 */
describe('平台层 mock 引擎', () => {
  beforeEach(() => resetPlatformMockState())

  it('种子一已授权一待授权；登记待授权且同客户同平台同店铺重复拒绝', () => {
    expect(listPlatformConnectionsLocal().map((c) => c.status)).toEqual([
      'AUTHORIZED',
      'PENDING_AUTHORIZATION',
    ])
    const conn = createPlatformConnectionLocal({
      customerId: 3,
      platformCode: 'Shopify',
      shopCode: 'New.Myshopify.com',
      warehouseIds: [1],
      directRelease: false,
    })
    expect(conn.status).toBe('PENDING_AUTHORIZATION')
    expect(conn.platformCode).toBe('shopify')
    expect(conn.shopCode).toBe('new.myshopify.com')
    expect(() =>
      createPlatformConnectionLocal({
        customerId: 3,
        platformCode: 'shopify',
        shopCode: 'new.myshopify.com',
        warehouseIds: [],
        directRelease: false,
      }),
    ).toThrow('该客户在此平台下已有此店铺连接: new.myshopify.com')
    expect(() =>
      createPlatformConnectionLocal({
        customerId: 3,
        platformCode: '',
        shopCode: '',
        warehouseIds: [],
        directRelease: false,
      }),
    ).toThrow('客户、平台编码与店铺标识不能为空')
  })

  it('授权发起转 AUTHORIZING 回跳转 URL；解绑清状态且不可再授权', () => {
    const start = beginPlatformAuthorizationLocal(2)
    expect(start.authorizeUrl).toContain('https://tiktok-demo-shop/admin/oauth/authorize?state=')
    expect(listPlatformConnectionsLocal().find((c) => c.id === 2)?.status).toBe('AUTHORIZING')
    const disconnected = disconnectPlatformConnectionLocal(1)
    expect(disconnected.status).toBe('DISABLED')
    expect(disconnected.tokenExpiresAtIso).toBeNull()
    expect(() => beginPlatformAuthorizationLocal(1)).toThrow('已解绑连接不可再授权，须重新登记')
  })

  it('同步设置保存与比例守卫；映射 upsert 同键更新', () => {
    const updated = changePlatformSyncSettingsLocal(1, {
      inventorySyncEnabled: true,
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      thresholdQty: 5,
      thresholdAction: 'SYNC_SYSTEM',
      defaultChannelCode: 'DHL',
    })
    expect(updated.inventorySyncEnabled).toBe(true)
    expect(updated.syncRatioPercent).toBe(50)
    expect(() => changePlatformSyncSettingsLocal(1, { syncRatioPercent: 1001 })).toThrow(
      '同步比例须在 0–1000% 之间',
    )
    const sku = upsertPlatformSkuMappingLocal(1, {
      platformSku: 'SHOP-SKU-002',
      platformInventoryItemId: 'gid://shopify/InventoryItem/2',
      productId: null,
    })
    expect(sku.status).toBe('PENDING_REVIEW')
    const sku2 = upsertPlatformSkuMappingLocal(1, { platformSku: 'SHOP-SKU-002', productId: 9 })
    expect(sku2.id).toBe(sku.id)
    expect(sku2.status).toBe('ACTIVE')
    expect(listPlatformSkuMappingsLocal(1)).toHaveLength(2)
    expect(() => upsertPlatformSkuMappingLocal(1, { platformSku: ' ' })).toThrow(
      '平台 SKU 不能为空',
    )
    const loc = upsertPlatformLocationMappingLocal(1, {
      platformLocationId: 'gid://shopify/Location/2',
      platformLocationCode: 'DEVWH01',
      warehouseId: 2,
    })
    expect(loc.warehouseId).toBe(2)
    expect(listPlatformLocationMappingsLocal(1)).toHaveLength(2)
    expect(() =>
      upsertPlatformLocationMappingLocal(1, { platformLocationId: '', warehouseId: 0 }),
    ).toThrow('平台位置标识与系统仓不能为空')
  })

  it('手动拉单/库存未启用 SKIPPED/启用后成功/发货确认落同步记录，未授权拒绝', () => {
    expect(pullPlatformOrdersLocal(1).status).toBe('SUCCEEDED')
    const skipped = pushPlatformInventoryLocal(1)
    expect(skipped.status).toBe('SKIPPED')
    expect(skipped.errorMessage).toBe('库存同步未启用')
    changePlatformSyncSettingsLocal(1, { inventorySyncEnabled: true })
    expect(pushPlatformInventoryLocal(1).status).toBe('SUCCEEDED')
    const confirm = confirmPlatformShipmentLocal(1, {
      platformOrderId: '1001',
      trackingNo: 'TRK-1',
      notifyCustomer: true,
    })
    expect(confirm.runType).toBe('FULFILLMENT_CONFIRM')
    expect(confirm.accepted).toBe(1)
    expect(listPlatformSyncRunsLocal(1).map((r) => r.runType)).toEqual([
      'FULFILLMENT_CONFIRM',
      'INVENTORY_PUSH',
      'INVENTORY_PUSH',
      'ORDER_PULL',
      'ORDER_PULL',
    ])
    expect(() => pullPlatformOrdersLocal(2)).toThrow('平台连接未授权')
    expect(() =>
      confirmPlatformShipmentLocal(1, {
        platformOrderId: '',
        trackingNo: '',
        notifyCustomer: false,
      }),
    ).toThrow('平台订单号与跟踪号不能为空')
  })

  it('real 14 端点 URL/方法/body 逐字，DTO 映射无令牌字段', async () => {
    const dto: PlatformConnectionDto = {
      id: 7,
      customerId: 1,
      platformCode: 'shopify',
      shopCode: 'demo.myshopify.com',
      shopName: 'Demo',
      storeId: null,
      integrationConnectionId: 101,
      status: 'AUTHORIZED',
      scopes: 'read_orders',
      tokenExpiresAt: '2026-12-16T02:00:00Z',
      refreshExpiresAt: null,
      authorizedAt: '2026-12-15T02:00:00Z',
      orderWatermark: null,
      lastInventorySyncAt: null,
      inventorySyncEnabled: true,
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      fixedQty: 0,
      thresholdQty: 0,
      thresholdAction: 'SKIP',
      defaultChannelCode: null,
      remark: null,
      createdAt: '2026-12-15T02:00:00Z',
      updatedAt: '2026-12-15T02:00:00Z',
    }
    const calls: unknown[][] = []
    const client = {
      get: async (...args: unknown[]) => {
        calls.push(['get', ...args])
        return String(args[0]).endsWith('platform-connections') ? [dto] : []
      },
      post: async (...args: unknown[]) => {
        calls.push(['post', ...args])
        return dto
      },
      put: async (...args: unknown[]) => {
        calls.push(['put', ...args])
        return dto
      },
    } as unknown as ApiClient
    const base = '/api/omp/integration/platform-connections'
    await createOmpPlatformConnection(client, {
      customerId: 1,
      platformCode: 'shopify',
      shopCode: 'demo.myshopify.com',
      warehouseIds: [1],
      directRelease: false,
    })
    await listOmpPlatformConnections(client)
    await getOmpPlatformConnection(client, 7)
    await beginOmpPlatformAuthorization(client, 7)
    await disconnectOmpPlatformConnection(client, 7)
    await updateOmpPlatformSyncSettings(client, 7, { inventorySyncEnabled: true })
    await listOmpPlatformSkuMappings(client, 7)
    await upsertOmpPlatformSkuMapping(client, 7, { platformSku: 'S1', productId: 3 })
    await listOmpPlatformLocationMappings(client, 7)
    await upsertOmpPlatformLocationMapping(client, 7, {
      platformLocationId: 'L1',
      warehouseId: 1,
    })
    await pullOmpPlatformOrders(client, 7)
    await pushOmpPlatformInventory(client, 7)
    await confirmOmpPlatformShipment(client, 7, {
      platformOrderId: '1001',
      trackingNo: 'TRK-1',
      notifyCustomer: true,
    })
    await listOmpPlatformSyncRuns(client, 7)
    expect(calls).toEqual([
      [
        'post',
        base,
        {
          customerId: 1,
          platformCode: 'shopify',
          shopCode: 'demo.myshopify.com',
          warehouseIds: [1],
          directRelease: false,
        },
      ],
      ['get', base],
      ['get', `${base}/7`],
      ['post', `${base}/7/begin-authorization`, {}],
      ['post', `${base}/7/disconnect`, {}],
      ['put', `${base}/7/sync-settings`, { inventorySyncEnabled: true }],
      ['get', `${base}/7/sku-mappings`],
      ['put', `${base}/7/sku-mappings`, { platformSku: 'S1', productId: 3 }],
      ['get', `${base}/7/location-mappings`],
      ['put', `${base}/7/location-mappings`, { platformLocationId: 'L1', warehouseId: 1 }],
      ['post', `${base}/7/pull-orders`, {}],
      ['post', `${base}/7/push-inventory`, {}],
      [
        'post',
        `${base}/7/confirm-shipment`,
        { platformOrderId: '1001', trackingNo: 'TRK-1', notifyCustomer: true },
      ],
      ['get', `${base}/7/sync-runs`],
    ])
    const conn = platformConnectionFromDto(dto)
    expect(conn.tokenExpiresAtIso).toBe(dto.tokenExpiresAt)
    expect(conn).not.toHaveProperty('accessToken')
    expect(conn).not.toHaveProperty('refreshToken')
  })
})

import { PLATFORM_CODES, platformRegistrationProfile } from '../platform'
describe('平台登记档案（backend §98-§103）', () => {
  it('七平台 shopCode 口径与 custom token 矩阵', () => {
    expect(PLATFORM_CODES.map((c) => platformRegistrationProfile(c).shopCodeLabel)).toEqual([
      '店铺域名', 'TikTok shop id', 'eBay 卖家用户名', 'sellingPartnerId', 'partnerId', 'mallId', '店铺域名',
    ])
    expect(PLATFORM_CODES.map((c) => platformRegistrationProfile(c).customTokenSupported)).toEqual([
      true, false, false, false, true, true, true,
    ])
    expect(platformRegistrationProfile('walmart').tokenLabel).toContain('clientId:clientSecret')
  })
})

import {
  connectPlatformCustomTokenLocal,
  listPlatformHealthLocal,
  patrolPlatformHealthLocal,
  platformExpiryCountdownLabel,
  PLATFORM_HEALTH_LABELS,
} from '../platform'
import {
  listOmpPlatformHealth,
  patrolOmpPlatformHealth,
  platformConnectionHealthFromDto,
  type PlatformConnectionHealthDto,
} from '../api'

/**
 * 平台连接健康呈现（backend §110，契约 OMP v1.0.43）：健康态派生
 * 同后端 classify 语义（custom token 恒不误报、临期窗口 access 1 天/
 * refresh 7 天）、巡检计数/异常去重/过期置 AUTH_EXPIRED、real 两端点
 * URL 逐字与 DTO 映射（令牌不回显）。
 */
describe('平台连接健康（backend §110）', () => {
  beforeEach(() => resetPlatformMockState())

  it('种子健康派生：Shopify 令牌临期、TikTok 待授权；custom token 不误报', () => {
    const now = new Date('2026-12-15T12:00:00.000Z')
    const health = listPlatformHealthLocal(now)
    expect(health.map((h) => [h.connectionId, h.health])).toEqual([
      [1, 'TOKEN_EXPIRING_SOON'],
      [2, 'PENDING_AUTHORIZATION'],
    ])
    expect(health[0].secondsToTokenExpiry).toBe(14 * 3600)
    expect(health[0].action).toContain('自动刷新')
    expect(health[1].action).toBe('发起授权或录入 token')
    expect(PLATFORM_HEALTH_LABELS.TOKEN_EXPIRING_SOON).toBe('令牌临期')
    // custom token 接入后无到期事实，恒 HEALTHY_NO_EXPIRY 不误报
    connectPlatformCustomTokenLocal(1, { accessToken: 'shpat_demo' })
    const after = listPlatformHealthLocal(new Date('2027-06-01T00:00:00.000Z'))
    expect(after.find((h) => h.connectionId === 1)?.health).toBe('HEALTHY_NO_EXPIRY')
    expect(after.find((h) => h.connectionId === 1)?.action).toBe('无')
  })

  it('巡检计数/异常去重/过期置 AUTH_EXPIRED，二次巡检不刷屏', () => {
    // 种子 Shopify refresh 到期 2027-03-15；巡检时刻取其后 → REFRESH_EXPIRED
    const now = new Date('2027-03-16T00:00:00.000Z')
    const first = patrolPlatformHealthLocal(now)
    expect(first).toEqual({
      scanned: 2,
      expiringSoon: 0,
      expired: 1,
      exceptionsRaised: 1,
      markedAuthExpired: 1,
    })
    expect(listPlatformConnectionsLocal().find((c) => c.id === 1)?.status).toBe('AUTH_EXPIRED')
    const second = patrolPlatformHealthLocal(now)
    expect(second.exceptionsRaised).toBe(0)
    expect(second.expired).toBe(0)
    expect(listPlatformHealthLocal(now).find((h) => h.connectionId === 1)?.health).toBe(
      'AUTH_EXPIRED',
    )
  })

  it('到期倒计时文案：已过期/天/小时/分钟', () => {
    expect(platformExpiryCountdownLabel(null)).toBe('—')
    expect(platformExpiryCountdownLabel(-60)).toBe('已过期')
    expect(platformExpiryCountdownLabel(2 * 86400 + 3 * 3600)).toBe('剩 2 天 3 小时')
    expect(platformExpiryCountdownLabel(5 * 3600 + 30 * 60)).toBe('剩 5 小时 30 分')
    expect(platformExpiryCountdownLabel(45 * 60)).toBe('剩 45 分')
  })

  it('real 健康两端点 URL 逐字，DTO 映射无令牌字段', async () => {
    const dto: PlatformConnectionHealthDto = {
      connectionId: 7,
      customerId: 1,
      platformCode: 'shopify',
      shopCode: 'demo.myshopify.com',
      status: 'AUTHORIZED',
      authMethod: 'OAUTH',
      health: 'REFRESH_EXPIRING_SOON',
      tokenExpiresAt: '2026-12-17T02:00:00Z',
      refreshExpiresAt: '2026-12-20T02:00:00Z',
      secondsToTokenExpiry: 86400,
      secondsToRefreshExpiry: 345600,
      action: 'refresh 令牌临期，尽快重新授权以免同步中断',
    }
    const calls: unknown[][] = []
    const client = {
      get: async (...args: unknown[]) => {
        calls.push(['get', ...args])
        return [dto]
      },
      post: async (...args: unknown[]) => {
        calls.push(['post', ...args])
        return {
          scanned: 2,
          expiringSoon: 1,
          expired: 0,
          exceptionsRaised: 1,
          markedAuthExpired: 0,
        }
      },
    } as unknown as ApiClient
    const list = await listOmpPlatformHealth(client)
    const patrol = await patrolOmpPlatformHealth(client)
    expect(calls).toEqual([
      ['get', '/api/omp/integration/platform-connections/health'],
      ['post', '/api/omp/integration/platform-connections/health/patrol', {}],
    ])
    expect(patrol.scanned).toBe(2)
    const health = platformConnectionHealthFromDto(list[0])
    expect(health.health).toBe('REFRESH_EXPIRING_SOON')
    expect(health.tokenExpiresAtIso).toBe(dto.tokenExpiresAt)
    expect(health).not.toHaveProperty('accessToken')
  })
})
