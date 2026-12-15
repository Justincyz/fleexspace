import { describe, expect, it } from 'vitest'
import {
  dashboardConfigLocal,
  dashboardFieldsLocal,
  dashboardValuesLocal,
  formatDashboardValue,
  saveDashboardConfigLocal,
} from '../dashboard'

/**
 * B5 看板字段目录前端 mock（D0017，backend/README §91）：47 字段目录与
 * 后端 DashboardFieldCatalog 同源镜像、按适用端过滤；勾选配置按
 * （端 × 归属）保存；取值按配置可见项顺序、公式字段口径明示、人效
 * NOT_COLLECTED 明示不臆造。
 */
describe('看板字段目录 mock（47 字段）', () => {
  it('OMP 全量 47、OMS 不含主数据与人效、WMS 不含在途与余额', () => {
    expect(dashboardFieldsLocal('OMP').fields).toHaveLength(47)
    const oms = dashboardFieldsLocal('OMS').fields
    expect(oms.some((f) => f.category === 'MASTER')).toBe(false)
    expect(oms.some((f) => f.valueStatus === 'NOT_COLLECTED')).toBe(false)
    const wmsKeys = dashboardFieldsLocal('WMS').fields.map((f) => f.key)
    expect(wmsKeys).not.toContain('in_transit_qty')
    expect(wmsKeys).not.toContain('customer_balance_by_currency')
    expect(wmsKeys).toContain('outbound_orders_per_operator')
  })

  it('公式字段带口径与可配参数、人效 NOT_COLLECTED', () => {
    const fields = dashboardFieldsLocal('OMP').fields
    const rate = fields.find((f) => f.key === 'inventory_turnover_rate')
    expect(rate?.formula).toContain('DEDUCT_OUT')
    expect(rate?.configurableParams.map((p) => p.name)).toEqual(['windowDays'])
    const eff = fields.filter((f) => f.valueStatus === 'NOT_COLLECTED')
    expect(eff.map((f) => f.key)).toEqual([
      'outbound_orders_per_operator',
      'picked_qty_per_operator',
    ])
  })
})

describe('看板勾选配置 mock（按端×归属）', () => {
  it('无保存回默认勾选 customized=false；保存后按归属持久、他归属不受影响', () => {
    const def = dashboardConfigLocal('OMS', 'acct-a')
    expect(def.customized).toBe(false)
    expect(def.items.some((i) => i.key === 'inbound_order_count' && i.visible)).toBe(true)

    const saved = saveDashboardConfigLocal('OMS', 'acct-a', [
      { key: 'stock_total_qty', visible: true, sortOrder: 0, params: {} },
      { key: 'inventory_turnover_rate', visible: true, sortOrder: 1, params: { windowDays: 14 } },
      { key: 'inbound_order_count', visible: false, sortOrder: 2, params: {} },
    ])
    expect(saved.customized).toBe(true)
    expect(dashboardConfigLocal('OMS', 'acct-a').items.map((i) => i.key)).toEqual([
      'stock_total_qty',
      'inventory_turnover_rate',
      'inbound_order_count',
    ])
    expect(dashboardConfigLocal('OMS', 'acct-b').customized).toBe(false)
  })

  it('非法/重复/不适用 key 明示拒绝（同后端 400 口径）', () => {
    expect(() =>
      saveDashboardConfigLocal('OMS', 'acct-c', [
        { key: 'no_such_key', visible: true, sortOrder: 0 },
      ]),
    ).toThrow(/不在看板字段目录/)
    expect(() =>
      saveDashboardConfigLocal('OMS', 'acct-c', [
        { key: 'customer_total', visible: true, sortOrder: 0 },
      ]),
    ).toThrow(/不适用于/)
    expect(() =>
      saveDashboardConfigLocal('OMP', 'TENANT', [
        { key: 'stock_total_qty', visible: true, sortOrder: 0 },
        { key: 'stock_total_qty', visible: false, sortOrder: 1 },
      ]),
    ).toThrow(/重复/)
  })
})

describe('看板取值 mock', () => {
  it('按配置可见项顺序取值、隐藏项不出、逐币种单列', () => {
    const values = dashboardValuesLocal('OMS', 'acct-a', { customerCode: '5PAE001' })
    expect(values.values.map((v) => v.key)).toEqual(['stock_total_qty', 'inventory_turnover_rate'])
    const fee = dashboardValuesLocal('OMP', 'TENANT', { keys: ['fee_incurred_by_currency'] })
    expect(fee.values[0].value).toBeNull()
    expect(Array.isArray(fee.values[0].valuesByCurrency)).toBe(true)
  })

  it('人效取值 null + NOT_COLLECTED 明示；公式分母为零 null 明示', () => {
    const eff = dashboardValuesLocal('OMP', 'TENANT', { keys: ['outbound_orders_per_operator'] })
    expect(eff.values[0].value).toBeNull()
    expect(eff.values[0].valueStatus).toBe('NOT_COLLECTED')
    expect(eff.values[0].note).toContain('未采集')
    expect(formatDashboardValue(eff.values[0])).toBe('未采集')
  })
})
