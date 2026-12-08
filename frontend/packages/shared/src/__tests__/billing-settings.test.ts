import { describe, expect, it, vi } from 'vitest'
import {
  billingSettingsFromDto,
  createApiClient,
  createOmsInboundOrder,
  creditLimitFromDto,
  getOmpBillingSettings,
  getOmpPlanRentTable,
  listOmpCustomerCreditLimits,
  listOmpPricingPlans,
  rentTableFromView,
  rentTierToPayload,
  runOmpCreditExpiry,
  runOmpRentSettlement,
  saveOmpPlanRentTable,
  setOmpCustomerCreditLimit,
  setOmpCustomerWarningBalance,
  setOmpPreCharge,
  type FetchFn,
} from '../api'
import {
  creditExpiryRunLocal,
  MOCK_CUSTOMER_CREDIT_LIMITS,
  upsertCreditLimitLocal,
} from '../masterdata'
import {
  findRentTableLocal,
  MOCK_RENT_TABLES,
  rentMissingMonthWarningsLocal,
  saveRentTableLocal,
  type RentTableRecord,
} from '../pricing'
import {
  MOCK_BILLING_SETTINGS,
  MOCK_RENT_SETTLEMENT_PENDING,
  preChargeAppliesToLocal,
  rentSettlementRunLocal,
} from '../billing'

/**
 * 计费设置面接线包 · shared 层单测（契约 OMP v1.0.10 / OMS v1.0.10，后端
 * backend/README §39）：五项接线的端点路径/请求体形状、DTO 映射与 mock
 * 本地规则（与服务层逐条同源：预警余额清除语义、授信逐行覆盖与到期清零、
 * 仓租缺月报警原文、计费设置名单口径、OMS 建单 loadingType 提交形状）。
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

function stubClient(data: unknown) {
  const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(data)))
  const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
  return { fetchFn, client }
}

function callBody(fetchFn: ReturnType<typeof vi.fn<FetchFn>>, index = 0) {
  const init = fetchFn.mock.calls[index]![1]
  return JSON.parse(String(init?.body ?? 'null')) as Record<string, unknown>
}

describe('计费设置面 · 客户维护端点（③⑤）', () => {
  it('预警余额设置：POST warning-balance 带数值；清除传 null', async () => {
    const customer = { id: 11, warningBalance: 150 }
    const { fetchFn, client } = stubClient(customer)
    await setOmpCustomerWarningBalance(client, 11, 150)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/customers/11/warning-balance')
    expect(callBody(fetchFn)).toEqual({ warningBalance: 150 })

    const clear = stubClient({ id: 11, warningBalance: null })
    await setOmpCustomerWarningBalance(clear.client, 11, null)
    expect(callBody(clear.fetchFn)).toEqual({ warningBalance: null })
  })

  it('授信矩阵：GET 列表 / POST 设定路径与请求体；DTO 映射金额归一', async () => {
    const row = {
      id: 3,
      customerId: 11,
      currency: 'USD',
      limitAmount: 5000,
      expiryDate: '2027-06-30',
    }
    const list = stubClient([row])
    await listOmpCustomerCreditLimits(list.client, 11)
    expect(list.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/customers/11/credit-limits',
    )

    const post = stubClient(row)
    await setOmpCustomerCreditLimit(post.client, 11, {
      currency: 'USD',
      limitAmount: 5000,
      expiryDate: '2027-06-30',
    })
    expect(callBody(post.fetchFn)).toEqual({
      currency: 'USD',
      limitAmount: 5000,
      expiryDate: '2027-06-30',
    })
    expect(creditLimitFromDto(row, '5PAE001')).toEqual({
      customerCode: '5PAE001',
      currency: 'USD',
      // amountString 既有口径：数值原样字符串化（展示层 formatMoney 补位）
      limitAmount: '5000',
      expiryDate: '2027-06-30',
    })
  })

  it('授信本地规则：同币种覆盖、其余行不动；到期清零逐行且幂等', () => {
    const rows = MOCK_CUSTOMER_CREDIT_LIMITS.map((r) => ({ ...r }))
    const next = upsertCreditLimitLocal(rows, {
      customerCode: '5PAE001',
      currency: 'USD',
      limitAmount: '6000.0000',
      expiryDate: null,
    })
    expect(next.filter((r) => r.customerCode === '5PAE001' && r.currency === 'USD')).toEqual([
      { customerCode: '5PAE001', currency: 'USD', limitAmount: '6000.0000', expiryDate: null },
    ])
    expect(
      next.find((r) => r.currency === 'EUR' && r.customerCode === '5PAE001')?.limitAmount,
    ).toBe('3000.0000')

    const cleared = creditExpiryRunLocal(rows, '2026-12-08')
    expect(cleared.clearedCount).toBe(1)
    expect(cleared.rows.find((r) => r.customerCode === '5PAE002')).toEqual({
      customerCode: '5PAE002',
      currency: 'EUR',
      limitAmount: '0.0000',
      expiryDate: null,
    })
    // 到期日 = 今日不算到期（到期日 < 今日才清零）；重复触发幂等
    expect(creditExpiryRunLocal(rows, '2026-12-01').clearedCount).toBe(0)
    expect(creditExpiryRunLocal(cleared.rows, '2026-12-08').clearedCount).toBe(0)
  })
})

describe('计费设置面 · 仓租表与运维触发（④）', () => {
  it('方案列表与仓租表查询路径（inventoryType 查询参数）', async () => {
    const plans = stubClient([])
    await listOmpPricingPlans(plans.client)
    expect(plans.fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/pricing-plans')

    const view = {
      table: { id: 1, planId: 7, inventoryType: 'PRODUCT', minBillableVolumeCbm: null },
      tiers: [{ fromAgeDays: 1, toAgeDays: 45, monthlyRates: { '1': 1.5, '6': 2.5 } }],
    }
    const get = stubClient(view)
    const dto = await getOmpPlanRentTable(get.client, 7, 'PRODUCT')
    expect(get.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/pricing-plans/7/rent-tables?inventoryType=PRODUCT',
    )
    expect(rentTableFromView(dto)).toEqual({
      planKey: '7',
      inventoryType: 'PRODUCT',
      minBillableVolumeCbm: null,
      tiers: [{ fromAgeDays: 1, toAgeDays: 45, monthlyRates: { 1: '1.5', 6: '2.5' } }],
    })
  })

  it('仓租表保存：整表替换请求体（空费率不入矩阵）与缺月报警回显', async () => {
    const tier = {
      fromAgeDays: 1,
      toAgeDays: null,
      monthlyRates: { 1: '1.5', 2: '', 3: '1.5' },
    }
    expect(rentTierToPayload(tier)).toEqual({
      fromAgeDays: 1,
      toAgeDays: null,
      monthlyRates: { '1': 1.5, '3': 1.5 },
    })
    const post = stubClient({ table: { id: 1, planId: 7 }, missingMonthWarnings: ['w'] })
    await saveOmpPlanRentTable(post.client, 7, {
      inventoryType: 'BOX',
      minBillableVolumeCbm: null,
      tiers: [rentTierToPayload(tier)],
    })
    expect(post.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/pricing-plans/7/rent-tables',
    )
    expect(callBody(post.fetchFn)).toEqual({
      inventoryType: 'BOX',
      minBillableVolumeCbm: null,
      tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: { '1': 1.5, '3': 1.5 } }],
    })
  })

  it('缺月报警本地规则与后端逐字同源；保存整表替换同类型、异类型不动', () => {
    const warnings = rentMissingMonthWarningsLocal([
      { fromAgeDays: 1, toAgeDays: 45, monthlyRates: { 1: '1.5' } },
      { fromAgeDays: 46, toAgeDays: null, monthlyRates: {} },
    ])
    expect(warnings[0]).toBe(
      '库龄档 1~45 天缺 2 月费率：该月仓租将按 0 计并在费用单标注原因（禁止静默 0，请补齐费率）',
    )
    expect(warnings).toHaveLength(11 + 12)
    expect(warnings[11]).toContain('库龄档 46~∞ 天缺 1 月费率')

    const store = MOCK_RENT_TABLES.map((t) => ({
      ...t,
      tiers: t.tiers.map((x) => ({ ...x, monthlyRates: { ...x.monthlyRates } })),
    }))
    const replacement: RentTableRecord = {
      planKey: 'plan-qs26112100',
      inventoryType: 'PRODUCT',
      minBillableVolumeCbm: '1.000000',
      tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: { 1: '3' } }],
    }
    const { store: next, result } = saveRentTableLocal(store, replacement)
    expect(findRentTableLocal(next, 'plan-qs26112100', 'PRODUCT')?.minBillableVolumeCbm).toBe(
      '1.000000',
    )
    expect(findRentTableLocal(next, 'plan-qs26112100', 'BOX')).not.toBeNull()
    expect(result.missingMonthWarnings).toHaveLength(11)
  })

  it('运维触发：仓租日结带/不带 rentDate 的请求体；授信清零无体', async () => {
    const withDate = stubClient({ rentDate: '2026-12-06', createdCount: 1 })
    const result = await runOmpRentSettlement(withDate.client, '2026-12-06')
    expect(withDate.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/ops/rent-settlement/run',
    )
    expect(callBody(withDate.fetchFn)).toEqual({ rentDate: '2026-12-06' })
    expect(result).toEqual({ rentDate: '2026-12-06', createdCount: 1 })

    const noDate = stubClient({ rentDate: '2026-12-07', createdCount: 0 })
    await runOmpRentSettlement(noDate.client)
    // 客户端既有口径：无体 POST 序列化为空对象 {}（与 claim-expiry 先例一致），
    // rentDate 字段不出现即服务层按省略 = 前一日处理
    expect(noDate.fetchFn.mock.calls[0]![1]?.body).toBe('{}')

    const credit = stubClient({ clearedCount: 2 })
    await runOmpCreditExpiry(credit.client)
    expect(credit.fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/ops/credit-expiry/run')
  })

  it('仓租日结本地规则：待结首跑计数、同日重跑幂等 0、无待结回 0', () => {
    const settled = new Set<string>()
    const first = rentSettlementRunLocal(MOCK_RENT_SETTLEMENT_PENDING, settled, '2026-12-05')
    expect(first).toEqual({ rentDate: '2026-12-05', createdCount: 2 })
    settled.add('2026-12-05')
    expect(rentSettlementRunLocal(MOCK_RENT_SETTLEMENT_PENDING, settled, '2026-12-05')).toEqual({
      rentDate: '2026-12-05',
      createdCount: 0,
    })
    expect(rentSettlementRunLocal(MOCK_RENT_SETTLEMENT_PENDING, settled, '2026-12-06')).toEqual({
      rentDate: '2026-12-06',
      createdCount: 0,
    })
  })
})

describe('计费设置面 · 计费全局设置（⑥）与 OMS 建单（①）', () => {
  it('计费设置读写路径与请求体；名单空 = 全客户口径', async () => {
    const dto = { id: 1, preChargeEnabled: true, preChargeCustomerIds: [11, 12] }
    const get = stubClient(dto)
    const loaded = await getOmpBillingSettings(get.client)
    expect(get.fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/billing-settings')
    const directory = new Map([
      [11, '5PAE001'],
      [12, '5PAE002'],
    ])
    expect(billingSettingsFromDto(loaded, directory)).toEqual({
      preChargeEnabled: true,
      preChargeCustomerCodes: ['5PAE001', '5PAE002'],
    })

    const post = stubClient(dto)
    await setOmpPreCharge(post.client, { preChargeEnabled: false, preChargeCustomerIds: [] })
    expect(post.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/billing-settings/pre-charge',
    )
    expect(callBody(post.fetchFn)).toEqual({ preChargeEnabled: false, preChargeCustomerIds: [] })

    expect(preChargeAppliesToLocal(MOCK_BILLING_SETTINGS, '5PAE002')).toBe(true)
    expect(preChargeAppliesToLocal(MOCK_BILLING_SETTINGS, '5PAE001')).toBe(false)
    expect(
      preChargeAppliesToLocal({ preChargeEnabled: true, preChargeCustomerCodes: [] }, '5PAE001'),
    ).toBe(true)
    expect(
      preChargeAppliesToLocal({ preChargeEnabled: false, preChargeCustomerCodes: [] }, '5PAE002'),
    ).toBe(false)
  })

  it('OMS 建单提交形状：loadingType 带值与未录入 null 两态', async () => {
    const created = { id: 5, docNo: 'IB00000001', loadingType: 'PALLETIZED' }
    const withType = stubClient(created)
    await createOmsInboundOrder(withType.client, 'devcust', {
      customerId: 11,
      warehouseId: 21,
      loadingType: 'PALLETIZED',
      trackingNo: 'TRK-1',
      lines: [{ productId: 31, forecastQty: 10 }],
    })
    expect(withType.fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders?account=devcust',
    )
    expect(callBody(withType.fetchFn)).toEqual({
      customerId: 11,
      warehouseId: 21,
      loadingType: 'PALLETIZED',
      trackingNo: 'TRK-1',
      lines: [{ productId: 31, forecastQty: 10 }],
    })

    const without = stubClient({ ...created, loadingType: null })
    await createOmsInboundOrder(without.client, 'devcust', {
      customerId: 11,
      warehouseId: 21,
      loadingType: null,
      trackingNo: 'TRK-2',
      lines: [{ productId: 31, forecastQty: 1 }],
    })
    expect(callBody(without.fetchFn).loadingType).toBeNull()
  })
})
