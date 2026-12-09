import { describe, expect, it } from 'vitest'
import {
  apiKeyViewsLocal,
  createBoxTypeLocal,
  createSourcePlatformLocal,
  createStoreLocal,
  deleteBoxTypeLocal,
  MOCK_API_CREDENTIALS,
  MOCK_BOX_TYPES,
  MOCK_SOURCE_PLATFORMS,
  MOCK_STORES,
  updateBoxTypeLocal,
  updateStoreLocal,
} from '../masterdata'

/**
 * 主数据簇本地规则测试（主数据簇接线包 2026-12-09）：mock 模式与后端服务层
 * 逐条对齐的拦截口径——箱型条码唯一/引用删除拦截、来源代码唯一、店铺
 * shopCode 不可变 + 凭证掩码、API Key 视图只出长度 + 固定掩码（原文不出视图）。
 */
describe('箱型本地规则（TC-WP02-008）', () => {
  const base = () => MOCK_BOX_TYPES.map((b) => ({ ...b }))

  it('建箱型：条码客户内唯一，撞码 409 原文', () => {
    const result = createBoxTypeLocal(
      base(),
      '5PAE001',
      { barcode: 'MUSEBOX-001', name: '重名箱', lengthCm: 1, widthCm: 1, heightCm: 1, weightKg: 1 },
      'bt-x',
    )
    expect(result.ok).toBe(false)
    expect(result.code).toBe('DUPLICATE_CODE')
    expect(result.message).toBe('箱条码在该客户内已存在: MUSEBOX-001')
  })

  it('建箱型：异客户同条码不冲突', () => {
    const result = createBoxTypeLocal(
      base(),
      '5PAE002',
      {
        barcode: 'MUSEBOX-001',
        name: '异客户箱',
        lengthCm: 1,
        widthCm: 1,
        heightCm: 1,
        weightKg: 1,
      },
      'bt-y',
    )
    expect(result.ok).toBe(true)
    expect(result.value?.customerCode).toBe('5PAE002')
  })

  it('删箱型：被入库单引用回 400 拦截原文', () => {
    const result = deleteBoxTypeLocal(base(), 'bt1', '5PAE001')
    expect(result.ok).toBe(false)
    expect(result.code).toBe('VALIDATION_FAILED')
    expect(result.message).toBe('箱型已被入库单引用，不可删除: MUSEBOX-001')
  })

  it('删/改箱型：不属本客户回 404 原文', () => {
    expect(deleteBoxTypeLocal(base(), 'bt3', '5PAE001').message).toBe('箱型不存在: bt3')
    const updated = updateBoxTypeLocal(base(), 'bt3', '5PAE001', {
      barcode: 'X',
      name: 'X',
      lengthCm: 1,
      widthCm: 1,
      heightCm: 1,
      weightKg: 1,
    })
    expect(updated.ok).toBe(false)
    expect(updated.message).toBe('箱型不存在: bt3')
  })

  it('改箱型：改条码撞同客户他箱回 409', () => {
    const result = updateBoxTypeLocal(base(), 'bt2', '5PAE001', {
      barcode: 'MUSEBOX-001',
      name: '改名箱',
      lengthCm: 1,
      widthCm: 1,
      heightCm: 1,
      weightKg: 1,
    })
    expect(result.ok).toBe(false)
    expect(result.message).toBe('箱条码在该客户内已存在: MUSEBOX-001')
  })
})

describe('来源平台本地规则（TC-WP01-016）', () => {
  it('建来源：代码租户内唯一，撞码 409 原文', () => {
    const result = createSourcePlatformLocal(
      MOCK_SOURCE_PLATFORMS,
      {
        code: 'AMAZON',
        name: '重复亚马逊',
        sourceType: 'PLATFORM',
        adapterId: null,
        authorizable: true,
      },
      'sp-x',
    )
    expect(result.ok).toBe(false)
    expect(result.code).toBe('DUPLICATE_CODE')
    expect(result.message).toBe('来源代码已存在: AMAZON')
  })
})

describe('店铺本地规则（TC-WP02-010）', () => {
  const base = () => MOCK_STORES.map((s) => ({ ...s, extAttrs: { ...s.extAttrs } }))

  it('建店：来源不存在回 404 原文', () => {
    const result = createStoreLocal(
      MOCK_SOURCE_PLATFORMS,
      '5PAE001',
      {
        sourceCode: 'NOPE',
        shopCode: 'SHOP-X',
        name: 'X 店',
        siteRegion: null,
        connectionId: null,
        credentialRef: null,
        inventorySyncEnabled: false,
      },
      'st-x',
    )
    expect(result.ok).toBe(false)
    expect(result.message).toBe('来源不存在: NOPE')
  })

  it('建店：凭证引用只出掩码（**** + 末 4 位），短引用只出 ****，原文不出记录', () => {
    const long = createStoreLocal(
      MOCK_SOURCE_PLATFORMS,
      '5PAE001',
      {
        sourceCode: 'AMAZON',
        shopCode: 'SHOP-LONG',
        name: '长引用店',
        siteRegion: 'US',
        connectionId: null,
        credentialRef: 'vault://store/secret-9876',
        inventorySyncEnabled: true,
      },
      'st-long',
    )
    expect(long.ok).toBe(true)
    expect(long.value?.credentialRefMasked).toBe('****9876')
    expect(long.value?.credentialRefPresent).toBe(true)
    expect(JSON.stringify(long.value)).not.toContain('vault://store/secret-9876')

    const short = createStoreLocal(
      MOCK_SOURCE_PLATFORMS,
      '5PAE001',
      {
        sourceCode: 'AMAZON',
        shopCode: 'SHOP-SHORT',
        name: '短引用店',
        siteRegion: null,
        connectionId: null,
        credentialRef: 'ab12',
        inventorySyncEnabled: false,
      },
      'st-short',
    )
    expect(short.value?.credentialRefMasked).toBe('****')
  })

  it('改店：shopCode 携带异值回 400 IMMUTABLE_FIELD 原文', () => {
    const result = updateStoreLocal(base(), 'st1', '5PAE001', { shopCode: 'OTHER-CODE' })
    expect(result.ok).toBe(false)
    expect(result.code).toBe('IMMUTABLE_FIELD')
    // 后端原文回显在册代码（existing.shopCode），非提交值
    expect(result.message).toBe('店铺代码创建后不可改: MUSE-SHOP-US')
  })

  it('改店：不属本客户回 404；留空 credentialRef 不换引用', () => {
    expect(updateStoreLocal(base(), 'st1', '5PAE002', { shopCode: 'MUSE-SHOP-US' }).ok).toBe(false)
    const result = updateStoreLocal(base(), 'st1', '5PAE001', {
      shopCode: 'MUSE-SHOP-US',
      name: '改名店',
      credentialRef: null,
    })
    expect(result.ok).toBe(true)
    expect(result.value?.name).toBe('改名店')
    expect(result.value?.credentialRefMasked).toBe('****1234')
  })
})

describe('API Key 视图本地派生（TC-WP02-002）', () => {
  it('视图只出长度 + 固定掩码，种子 secret 原文不出视图记录', () => {
    const views = apiKeyViewsLocal('5PAE001')
    expect(views).toHaveLength(1)
    const seed = MOCK_API_CREDENTIALS.find((c) => c.customerCode === '5PAE001')!
    expect(views[0].appKey).toBe(seed.appKey)
    expect(views[0].appSecretMasked).toBe('********')
    expect(views[0].appSecretLength).toBe(seed.appSecret.length)
    expect(JSON.stringify(views)).not.toContain(seed.appSecret)
  })
})
