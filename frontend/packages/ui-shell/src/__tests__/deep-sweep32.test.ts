import { beforeEach, describe, expect, it } from 'vitest'
import type { LoginResult } from '@fleex/shared'
import { createSessionStore } from '../session-store'

/** 深挖三十二轮：Shell 上下文统一刷新——切仓/切客户 bump contextVersion，
 * 三端 Shell 以其为 router-view key 统一重挂当前页，不再各页自理/旧数据滞留。 */
function result(): LoginResult {
  return {
    token: 't',
    profile: {
      account: 'tester',
      displayName: '测试',
      email: '',
      phone: '',
      roleName: '',
      accountType: 'employee',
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
  }
}

beforeEach(() => sessionStorage.clear())

describe('deep-sweep32 shell context', () => {
  it('updateContext 每次调用 bump contextVersion 并持久化选择', () => {
    const store = createSessionStore({ storageKey: 'deep32', authEnd: 'omp' })
    store.saveSession(result())
    const v0 = store.session.contextVersion
    store.session.currentWarehouseCode = 'WH-B'
    store.updateContext()
    expect(store.session.contextVersion).toBe(v0 + 1)
    store.session.currentCustomerCode = '5PAE002'
    store.updateContext()
    expect(store.session.contextVersion).toBe(v0 + 2)
    const restored = createSessionStore({ storageKey: 'deep32', authEnd: 'omp' })
    restored.restoreSession()
    expect(restored.session.currentWarehouseCode).toBe('WH-B')
    expect(restored.session.currentCustomerCode).toBe('5PAE002')
  })

  it('clearSession 重置 contextVersion', () => {
    const store = createSessionStore({ storageKey: 'deep32b', authEnd: 'wms' })
    store.saveSession(result())
    store.updateContext()
    store.clearSession()
    expect(store.session.contextVersion).toBe(0)
  })
})
