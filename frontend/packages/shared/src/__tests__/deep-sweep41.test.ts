import { describe, expect, it, vi } from 'vitest'
import {
  assertPdaBindTokenRetentionDays,
  cleanupBindTokensLocal,
  cleanupOmpPdaBindTokens,
  createApiClient,
  createLocalPdaDeviceStore,
  type FetchFn,
  type PdaBindTokenRecord,
} from '../index'

/**
 * 深挖四十一轮前端：OMP PDA bind-token 过期件清理面（契约 OMP
 * v1.0.66，backend §161）：dry-run 预览候选→确认真清，只删终态
 * （已消费/已撤销/已过期）且终态时刻早于保留期者，活跃永不删；
 * retentionDays 默认 30、0~36500（0=终态即清）。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

function recordingClient(handler: (url: string, init?: RequestInit) => Response) {
  const calls: Array<{ url: string; method: string; body: string }> = []
  const fetchFn: FetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    calls.push({
      url: String(input),
      method: init?.method ?? 'GET',
      body: typeof init?.body === 'string' ? init.body : '',
    })
    return handler(String(input), init)
  }) as unknown as FetchFn
  return {
    client: createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn }),
    calls,
  }
}

const DAY = 86_400_000
const NOW = Date.parse('2026-12-27T00:00:00Z')

function token(partial: Partial<PdaBindTokenRecord> & { id: number }): PdaBindTokenRecord {
  return {
    tokenHash: `hash-${partial.id}`,
    warehouseId: 1,
    expiresAt: new Date(NOW + DAY).toISOString(),
    usedAt: null,
    consumedDeviceId: null,
    revokedAt: null,
    revokedBy: null,
    issuedBy: 'ops01',
    createdAt: new Date(NOW - DAY).toISOString(),
    ...partial,
  }
}

function seededStore() {
  const store = createLocalPdaDeviceStore()
  store.bindTokens.length = 0
  store.bindTokens.push(
    // 活跃（未消费未撤销未过期）：永不删，哪怕保留 0 天
    token({ id: 1 }),
    // 已消费 40 天前：保留 30 天候选
    token({ id: 2, usedAt: new Date(NOW - 40 * DAY).toISOString(), consumedDeviceId: 7001 }),
    // 已撤销 10 天前：保留 30 天不候选、保留 0 天候选
    token({ id: 3, revokedAt: new Date(NOW - 10 * DAY).toISOString(), revokedBy: 'ops01' }),
    // 已过期 40 天前（未消费未撤销）：保留 30 天候选
    token({ id: 4, expiresAt: new Date(NOW - 40 * DAY).toISOString() }),
    // 已消费但终态时刻恰在 cutoff（30 天前整）：后端严格 < cutoff，不候选
    token({ id: 5, usedAt: new Date(NOW - 30 * DAY).toISOString(), consumedDeviceId: 7001 }),
  )
  return store
}

describe('深挖四十一轮 bind-token 过期件清理', () => {
  it('wrapper POST /cleanup 显式传 dryRun/retentionDays，结果逐字映射', async () => {
    const { client, calls } = recordingClient(() =>
      okResponse({ dryRun: true, retentionDays: 30, candidates: 2, deleted: 0 }),
    )
    const r = await cleanupOmpPdaBindTokens(client, 30, true)
    expect(calls[0].method).toBe('POST')
    expect(calls[0].url).toContain('/api/omp/pda/bind-tokens/cleanup')
    expect(JSON.parse(calls[0].body)).toEqual({ dryRun: true, retentionDays: 30 })
    expect(r).toEqual({ dryRun: true, retentionDays: 30, candidates: 2, deleted: 0 })
  })

  it('保留天数校验同后端 0~36500 整数（0 合法，负/超限/小数拒绝）', async () => {
    expect(() => assertPdaBindTokenRetentionDays(0)).not.toThrow()
    expect(() => assertPdaBindTokenRetentionDays(36500)).not.toThrow()
    expect(() => assertPdaBindTokenRetentionDays(-1)).toThrow('0~36500')
    expect(() => assertPdaBindTokenRetentionDays(36501)).toThrow('0~36500')
    expect(() => assertPdaBindTokenRetentionDays(1.5)).toThrow('0~36500')
    const { client, calls } = recordingClient(() => okResponse({}))
    await expect(cleanupOmpPdaBindTokens(client, -1, true)).rejects.toThrow('0~36500')
    expect(calls).toHaveLength(0)
  })

  it('mock dry-run 只报候选不删：终态超期入选、活跃与界内终态不入选', () => {
    const store = seededStore()
    const r = cleanupBindTokensLocal(store, 30, true, NOW)
    expect(r).toEqual({ dryRun: true, retentionDays: 30, candidates: 2, deleted: 0 })
    expect(store.bindTokens.map((t) => t.id)).toEqual([1, 2, 3, 4, 5])
  })

  it('mock 真清只删候选行：活跃永不删，删后列表口径一致', () => {
    const store = seededStore()
    const r = cleanupBindTokensLocal(store, 30, false, NOW)
    expect(r).toEqual({ dryRun: false, retentionDays: 30, candidates: 2, deleted: 2 })
    expect(store.bindTokens.map((t) => t.id)).toEqual([1, 3, 5])
    // 保留 0 天：全部终态入选，活跃仍保留
    const r0 = cleanupBindTokensLocal(store, 0, false, NOW)
    expect(r0.candidates).toBe(2)
    expect(store.bindTokens.map((t) => t.id)).toEqual([1])
  })
})
