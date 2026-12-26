import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { LoginResult } from '@fleex/shared'
import { createSessionStore } from '../session-store'

/**
 * A22 共享壳：三端 session 代码抽 packages/ui-shell 后的行为钉——
 * 保存/恢复/清除、当前仓客户选择、A23 会话上下文、服务端重装配
 * 保留仍在清单内的选择。端别差异（存储键/客户维度/钩子/装配源）
 * 由工厂参数注入，语义与抽取前三端 session.ts 一致。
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
    ...partial,
  }
}

beforeEach(() => {
  sessionStorage.clear()
})

describe('createSessionStore（A22 共享壳）', () => {
  it('saveSession 落首仓首客户并持久化，restoreSession 恢复，sessionContext 给数值 ID', () => {
    const store = createSessionStore({ storageKey: 'test-session', authEnd: 'omp' })
    store.saveSession(result())
    expect(store.session.currentWarehouseCode).toBe('WH-A')
    expect(store.session.currentCustomerCode).toBe('5PAE001')
    expect(store.sessionContext()).toEqual({ customerId: 11, warehouseId: 21 })

    const restored = createSessionStore({ storageKey: 'test-session', authEnd: 'omp' })
    restored.restoreSession()
    expect(restored.session.result?.profile.account).toBe('tester')
    expect(restored.session.currentWarehouseCode).toBe('WH-A')

    restored.session.currentWarehouseCode = 'WH-B'
    restored.session.currentCustomerCode = '5PAE002'
    expect(restored.sessionContext()).toEqual({ customerId: 12, warehouseId: 22 })
  })

  it('clearSession 清状态与存储并触发 onClear 钩子', () => {
    const onClear = vi.fn()
    const store = createSessionStore({ storageKey: 'test-session', authEnd: 'omp', onClear })
    store.saveSession(result())
    store.clearSession()
    expect(store.session.result).toBeNull()
    expect(sessionStorage.getItem('test-session')).toBeNull()
    expect(onClear).toHaveBeenCalledTimes(1)
    expect(store.isLoggedIn()).toBe(false)
  })

  it('refreshSessionFromServer：选择仍在清单内保留、不在回落首项', async () => {
    const next = result({
      warehouses: [{ id: 22, code: 'WH-B', name: '乙仓', timeZone: 'UTC', currency: 'USD' }],
      customers: [{ id: 12, code: '5PAE002', name: '客户二' }],
    })
    const store = createSessionStore({
      storageKey: 'test-session',
      authEnd: 'omp',
      refreshAssembly: async () => next,
    })
    store.saveSession(result())
    store.session.currentWarehouseCode = 'WH-B'
    store.session.currentCustomerCode = '5PAE001'
    await store.refreshSessionFromServer()
    expect(store.session.currentWarehouseCode).toBe('WH-B')
    expect(store.session.currentCustomerCode).toBe('5PAE002')
    expect(store.session.menuError).toBe('')
  })

  it('refreshAssembly 回 null（mock/无令牌）不动作；抛错保留旧会话并明示原文', async () => {
    const store = createSessionStore({
      storageKey: 'test-session',
      authEnd: 'omp',
      refreshAssembly: async () => null,
    })
    store.saveSession(result())
    await store.refreshSessionFromServer()
    expect(store.session.result?.profile.account).toBe('tester')
    expect(store.session.menuError).toBe('')

    const failing = createSessionStore({
      storageKey: 'test-session-2',
      authEnd: 'omp',
      refreshAssembly: async () => {
        throw new Error('装配端点不可达')
      },
    })
    failing.saveSession(result())
    await failing.refreshSessionFromServer()
    expect(failing.session.result?.profile.account).toBe('tester')
    expect(failing.session.menuError).toContain('装配端点不可达')
  })
})
