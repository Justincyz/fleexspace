import { describe, expect, it } from 'vitest'
import {
  applyDueOmsPlatformOrderRules,
  batchDeleteOmsPlatformOrderRules,
  batchStatusOmsPlatformOrderRules,
  createOmsPlatformOrderRule,
  deleteOmsPlatformOrderRule,
  getOmsPlatformOrderRule,
  listOmsPlatformOrderRules,
  orderPoolEntryFromDto,
  reorderOmsPlatformOrderRules,
  updateOmsPlatformOrderRule,
  type ApiClient,
  type OrderPoolEntryDto,
} from '../api'
import {
  batchDeleteOrderRulesLocal,
  batchStatusOrderRulesLocal,
  createOrderRuleLocal,
  emptyRuleConditions,
  listOrderRulesLocal,
  reorderOrderRulesLocal,
  resetOrderRulesMockState,
  updateOrderRuleLocal,
  validateOrderRuleInput,
  type OrderRuleInput,
} from '../order-rules'

/**
 * 平台订单规则真页（backend §116，契约 OMS v1.0.34 / OMP v1.0.49，
 * TC-WP10-012）：OMS 规则 CRUD/重排/批量启停删除/条件动作编辑，
 * mock 与后端同语义（列表序即优先级、校验文案同口径）；OMP 池单
 * 规则留痕五字段呈现（未命中 null/false）。
 */

function input(patch: Partial<OrderRuleInput> = {}): OrderRuleInput {
  return {
    name: '美西优先',
    enabled: true,
    delayHours: 0,
    applyScope: 'CONDITIONS',
    conditions: {
      ...emptyRuleConditions(),
      platformCodes: ['SHOPIFY'],
      recipientCountries: ['US'],
    },
    warehouseId: 21,
    channelCode: 'USPS-GA',
    labelType: 'WAREHOUSE_LABEL',
    autoAudit: false,
    ...patch,
  }
}

describe('订单规则 mock 口径（backend §116）', () => {
  it('CRUD + 重排 + 批量启停删除：列表序即优先级', () => {
    resetOrderRulesMockState()
    const a = createOrderRuleLocal(11, input({ name: '规则A' }))
    const b = createOrderRuleLocal(11, input({ name: '规则B', delayHours: 2, autoAudit: true }))
    expect(listOrderRulesLocal(11).map((r) => r.name)).toEqual(['规则A', '规则B'])
    expect(b.priority).toBeGreaterThan(a.priority)

    const reordered = reorderOrderRulesLocal(11, [b.id, a.id])
    expect(reordered.map((r) => r.name)).toEqual(['规则B', '规则A'])

    const updated = updateOrderRuleLocal(
      11,
      a.id,
      input({ name: '规则A改', labelType: 'PLATFORM_LABEL' }),
    )
    expect(updated.name).toBe('规则A改')
    expect(updated.labelType).toBe('PLATFORM_LABEL')
    // 更新不改优先级（重排走 /order）
    expect(listOrderRulesLocal(11).map((r) => r.name)).toEqual(['规则B', '规则A改'])

    const disabled = batchStatusOrderRulesLocal(11, [a.id, b.id], false)
    expect(disabled.every((r) => !r.enabled)).toBe(true)
    expect(batchDeleteOrderRulesLocal(11, [a.id])).toBe(1)
    expect(listOrderRulesLocal(11).map((r) => r.name)).toEqual(['规则B'])
    // 客户范围守卫：他客户看不到
    expect(listOrderRulesLocal(99)).toEqual([])
  })

  it('校验同后端：名称/仓库/渠道必填、延时 0–24、邮编行数上限', () => {
    expect(validateOrderRuleInput(input({ name: ' ' }))).toContain('规则名称必填')
    expect(validateOrderRuleInput(input({ warehouseId: 0 }))).toContain('发货仓库必填')
    expect(validateOrderRuleInput(input({ channelCode: '' }))).toContain('物流渠道必填')
    expect(validateOrderRuleInput(input({ delayHours: 25 }))).toContain('延时')
    const zips = Array.from({ length: 2001 }, (_, i) => `9${i}`)
    expect(
      validateOrderRuleInput(
        input({ conditions: { ...emptyRuleConditions(), recipientZips: zips } }),
      ),
    ).toContain('2000')
    expect(validateOrderRuleInput(input())).toBe('')
  })

  it('real 九端点逐字 + account/customerId 下发', async () => {
    const calls: Array<{ method: string; path: string; body?: unknown; query?: unknown }> = []
    const client = {
      get: async (path: string, query?: unknown) => {
        calls.push({ method: 'GET', path, query })
        return []
      },
      post: async (path: string, body?: unknown, query?: unknown) => {
        calls.push({ method: 'POST', path, body, query })
        return { applied: 0, autoAuditAttempted: 0, skipped: 0 }
      },
      put: async (path: string, body?: unknown, query?: unknown) => {
        calls.push({ method: 'PUT', path, body, query })
        return []
      },
      del: async (path: string, query?: unknown) => {
        calls.push({ method: 'DELETE', path, query })
        return null
      },
    } as unknown as ApiClient
    const payload = { customerId: 11, name: '规则A', warehouseId: 21, channelCode: 'USPS-GA' }
    await listOmsPlatformOrderRules(client, 'tester', 11)
    await createOmsPlatformOrderRule(client, 'tester', payload)
    await getOmsPlatformOrderRule(client, 'tester', 11, 5)
    await updateOmsPlatformOrderRule(client, 'tester', 5, payload)
    await deleteOmsPlatformOrderRule(client, 'tester', 11, 5)
    await reorderOmsPlatformOrderRules(client, 'tester', { customerId: 11, ruleIds: [5, 6] })
    await batchStatusOmsPlatformOrderRules(client, 'tester', {
      customerId: 11,
      ruleIds: [5],
      enabled: false,
    })
    await batchDeleteOmsPlatformOrderRules(client, 'tester', { customerId: 11, ruleIds: [5] })
    await applyDueOmsPlatformOrderRules(client, 'tester', 11)
    expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual([
      'GET /api/oms/platform-order-rules',
      'POST /api/oms/platform-order-rules',
      'GET /api/oms/platform-order-rules/5',
      'PUT /api/oms/platform-order-rules/5',
      'DELETE /api/oms/platform-order-rules/5',
      'PUT /api/oms/platform-order-rules/order',
      'POST /api/oms/platform-order-rules/batch-status',
      'POST /api/oms/platform-order-rules/batch-delete',
      'POST /api/oms/platform-order-rules/apply-due',
    ])
    expect(calls[0].query).toEqual({ account: 'tester', customerId: 11 })
    expect(calls[8].body).toEqual({ customerId: 11 })
  })

  it('OMP 池单规则留痕五字段映射，缺字段防御 null/false', () => {
    const base: OrderPoolEntryDto = {
      id: 1,
      docNo: 'OP1',
      connectionId: 2,
      customerId: 11,
      warehouseId: 21,
      externalOrderNo: 'EXT1',
      businessIdentityKey: 'K1',
      platformOrderNo: null,
      storeCode: null,
      status: 'PENDING_RELEASE',
      sourceType: 'CHANNEL_STORE',
      executionType: 'WAREHOUSE',
      settlementMode: 'PLATFORM',
      channelCode: 'USPS-GA',
      outboundDocNo: null,
      holdReason: null,
      releasedAt: null,
      shippedAt: null,
      createdAt: '2026-12-19T00:00:00Z',
      updatedAt: '2026-12-19T00:00:00Z',
    }
    const hit = orderPoolEntryFromDto({
      ...base,
      matchedRuleId: 7,
      ruleDueAt: '2026-12-19T02:00:00Z',
      ruleAppliedAt: '2026-12-19T02:00:01Z',
      labelType: 'PLATFORM_LABEL',
      ruleAutoAudit: true,
    })
    expect(hit.matchedRuleId).toBe(7)
    expect(hit.labelType).toBe('PLATFORM_LABEL')
    expect(hit.ruleAutoAudit).toBe(true)
    const miss = orderPoolEntryFromDto(base)
    expect(miss.matchedRuleId).toBeNull()
    expect(miss.ruleDueAtIso).toBeNull()
    expect(miss.ruleAutoAudit).toBe(false)
  })
})
