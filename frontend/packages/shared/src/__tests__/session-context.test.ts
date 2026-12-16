import { describe, expect, it } from 'vitest'
import { resolveSessionContext } from '../session-context'
import { buildLoginResultFromEmployeeMe, type LoginResult } from '../mock'

/**
 * A23 会话上下文真源：real 页面数值 ID 只取会话装配（/me 下发），
 * 不再依赖构建期 VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID。
 */
function result(partial: Partial<LoginResult> = {}): LoginResult {
  return {
    token: 't',
    profile: {
      account: 'tester',
      displayName: '测试',
      email: '',
      phone: '',
      roleName: '',
      accountType: 'customer_admin',
      customerCode: '5PAE001',
      customerId: 11,
    },
    permissions: [],
    menus: [],
    pageEntries: [],
    warehouses: [
      { id: 21, code: 'WH-A', name: '甲仓', timeZone: 'UTC', currency: 'USD' },
      { id: 22, code: 'WH-B', name: '乙仓', timeZone: 'UTC', currency: 'USD' },
    ],
    customers: [
      { id: 11, code: '5PAE001', name: '客户一' },
      { id: 12, code: '5PAE002', name: '客户二' },
    ],
    ...partial,
  }
}

describe('resolveSessionContext（A23）', () => {
  it('OMS：customerId 取 profile 装配、warehouseId 取当前仓装配 ID', () => {
    expect(resolveSessionContext(result(), 'WH-B')).toEqual({ customerId: 11, warehouseId: 22 })
  })

  it('OMP：profile 无 customerId 时按当前客户代码取装配清单 ID', () => {
    const r = result()
    delete r.profile.customerId
    expect(resolveSessionContext(r, 'WH-A', '5PAE002')).toEqual({
      customerId: 12,
      warehouseId: 21,
    })
  })

  it('当前仓/客户不在装配清单或无会话 → undefined，不臆造回落', () => {
    const r = result()
    delete r.profile.customerId
    expect(resolveSessionContext(r, 'WH-X', '5PAE999')).toEqual({
      customerId: undefined,
      warehouseId: undefined,
    })
    expect(resolveSessionContext(null, 'WH-A')).toEqual({
      customerId: undefined,
      warehouseId: undefined,
    })
  })

  it('员工 /me 装配透传客户数值 ID（OMP 当前客户真源）', () => {
    const built = buildLoginResultFromEmployeeMe(
      {
        end: 'omp',
        account: 'omp-admin',
        name: '管理员',
        roleId: 1,
        roleName: '管理员',
        permissions: [],
        warehouses: [{ id: 21, code: 'WH-A', name: '甲仓', timezone: 'UTC' }],
        customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
      },
      { menus: [], pageEntries: [] },
      't',
    )
    expect(built.customers).toEqual([{ id: 11, code: '5PAE001', name: '客户一' }])
    expect(resolveSessionContext(built, 'WH-A', '5PAE001')).toEqual({
      customerId: 11,
      warehouseId: 21,
    })
  })
})
