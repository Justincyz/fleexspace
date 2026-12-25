import { describe, expect, it, vi } from 'vitest'
import { changeOmpCustomerStatus, createApiClient } from '../api'
import { createDirtyTracker } from '../dirty-form'
import { completeOutbound, MOCK_OUTBOUND_ORDERS } from '../outbound'

/**
 * 深挖十九轮·shared：脏判定边界（Date/File/Map/Set/NaN/BigInt/循环引用
 * 此前恒等或抛错）、已出库单再完成拦截、客户状态流转端点接线。
 */
describe('深挖十九轮·脏判定边界', () => {
  it('Date/File/Map/Set 值变化判脏、同值判净', () => {
    const tracker = createDirtyTracker({
      at: new Date('2026-12-24T00:00:00Z'),
      file: new File(['a'], 'a.pdf', { type: 'application/pdf', lastModified: 1 }),
      tags: new Set(['a', 'b']),
      meta: new Map([['k', 1]]),
    })
    expect(
      tracker.isDirty({
        at: new Date('2026-12-24T00:00:00Z'),
        file: new File(['a'], 'a.pdf', { type: 'application/pdf', lastModified: 1 }),
        tags: new Set(['b', 'a']),
        meta: new Map([['k', 1]]),
      }),
    ).toBe(false)
    expect(
      tracker.isDirty({
        at: new Date('2026-12-25T00:00:00Z'),
        file: new File(['a'], 'a.pdf', { type: 'application/pdf', lastModified: 1 }),
        tags: new Set(['a', 'b']),
        meta: new Map([['k', 1]]),
      }),
    ).toBe(true)
    expect(
      tracker.isDirty({
        at: new Date('2026-12-24T00:00:00Z'),
        file: new File(['ab'], 'a.pdf', { type: 'application/pdf', lastModified: 1 }),
        tags: new Set(['a', 'b']),
        meta: new Map([['k', 1]]),
      }),
    ).toBe(true)
    expect(
      tracker.isDirty({
        at: new Date('2026-12-24T00:00:00Z'),
        file: new File(['a'], 'a.pdf', { type: 'application/pdf', lastModified: 1 }),
        tags: new Set(['a', 'c']),
        meta: new Map([['k', 1]]),
      }),
    ).toBe(true)
  })

  it('NaN 与 null 区分、BigInt 与循环引用不抛错', () => {
    const tracker = createDirtyTracker({ v: null as number | null, big: 1n })
    expect(tracker.isDirty({ v: Number.NaN, big: 1n })).toBe(true)
    expect(tracker.isDirty({ v: null, big: 2n })).toBe(true)
    const cyclic: Record<string, unknown> = { name: 'x' }
    cyclic.self = cyclic
    const cyclicTracker = createDirtyTracker(cyclic)
    expect(() => cyclicTracker.isDirty(cyclic)).not.toThrow()
    expect(cyclicTracker.isDirty({ name: 'y', self: cyclic })).toBe(true)
  })
})

describe('深挖十九轮·已出库再完成拦截', () => {
  it('completeOutbound 对已 shipped 单明示拒绝、不重生成费用', () => {
    const shipped = MOCK_OUTBOUND_ORDERS.find((o) => o.omsStatus === 'shipped')
    expect(shipped).toBeTruthy()
    const res = completeOutbound(shipped!)
    expect(res.ok).toBe(false)
    expect(res.message).toContain('已出库')
  })
})

describe('深挖十九轮·客户状态端点', () => {
  it('changeOmpCustomerStatus 逐字路径与 target 枚举', async () => {
    const calls: Array<{ url: string; method: string; body: unknown }> = []
    const client = createApiClient({
      baseUrl: 'http://api.test',
      tenantId: '1',
      fetchFn: vi.fn(async (input: string, init?: RequestInit) => {
        calls.push({
          url: String(input),
          method: init?.method ?? 'GET',
          body: init?.body ? JSON.parse(String(init.body)) : null,
        })
        return new Response(
          JSON.stringify({ code: '0', message: 'ok', data: { id: 11, status: 'DISABLED' } }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }) as never,
    })
    await changeOmpCustomerStatus(client, 11, 'DISABLED')
    expect(calls).toEqual([
      {
        url: 'http://api.test/api/omp/customers/11/status',
        method: 'POST',
        body: { target: 'DISABLED' },
      },
    ])
  })
})
