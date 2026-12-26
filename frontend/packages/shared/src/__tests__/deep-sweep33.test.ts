import { describe, expect, it } from 'vitest'
import {
  adjustOmpFeeDocument,
  cleanupOmpVoucherRetention,
  cleanupVoucherRetentionLocal,
  createLocalRechargeVoucherStore,
  getOmpFeeDocument,
  integrationClaimState,
  listRechargeVouchersLocal,
  recalculateOmpFeeDocument,
  resetIntegrationMockState,
  listIntegrationMessagesLocal,
  type ApiClient,
  type IntegrationMessage,
  type RechargeRecord,
} from '../index'

/**
 * 深挖三十三轮：§124 接续 + backend §153 呈现——
 * ① 认领三字段真呈现（状态判定：未认领/认领中/租约过期/未下发）；
 * ② OMP 凭证保留期手动清理面（real 端点 + mock 同语义）；
 * ③ 费用单整面 real 接线（详情/手动调整/重新计费端点函数）。
 */
function msg(patch: Partial<IntegrationMessage>): IntegrationMessage {
  return {
    id: 1,
    direction: 'OUTBOUND',
    connectionId: 1,
    messageType: 'ORDER_SHIPPED',
    poolEntryId: null,
    forecastPoolEntryId: null,
    externalRef: null,
    status: 'SENDING',
    outcome: null,
    attempts: 1,
    nextRetryAtIso: null,
    lastError: null,
    ownerAccount: null,
    sentAtIso: null,
    createdAtIso: '2026-12-25T12:00:00Z',
    claimedBy: 'dispatcher-1',
    claimedAtIso: '2026-12-25T12:00:01Z',
    leaseUntilIso: '2026-12-25T12:05:00Z',
    ...patch,
  }
}

describe('deep-sweep33 shared', () => {
  it('认领状态判定：非 SENDING 无认领、租约内认领中、租约过期明示、认领人缺失未下发', () => {
    const now = Date.parse('2026-12-25T12:03:00Z')
    expect(integrationClaimState(msg({ status: 'SENT' }), now)).toBe('NONE')
    expect(integrationClaimState(msg({}), now)).toBe('CLAIMED')
    expect(integrationClaimState(msg({}), Date.parse('2026-12-25T12:06:00Z'))).toBe('LEASE_EXPIRED')
    expect(integrationClaimState(msg({ claimedBy: null }), now)).toBe('UNREPORTED')
    // 租约缺失不伪造过期，按认领中呈现
    expect(integrationClaimState(msg({ leaseUntilIso: null }), now)).toBe('CLAIMED')
  })

  it('mock 消息种子含 SENDING 认领行（认领列 mock 可见不恒空）', () => {
    resetIntegrationMockState()
    const rows = listIntegrationMessagesLocal()
    const sending = rows.filter((r) => r.status === 'SENDING')
    expect(sending.length).toBeGreaterThan(0)
    expect(sending[0].claimedBy).toBeTruthy()
    expect(sending[0].leaseUntilIso).toBeTruthy()
  })

  it('凭证保留期手动清理 real：dry-run 显式传参、结果字段透传', async () => {
    const calls: Array<[string, unknown]> = []
    const client = {
      post: async (path: string, body: unknown) => {
        calls.push([path, body])
        return {
          enabled: true,
          dryRun: true,
          retentionDays: 365,
          candidates: 2,
          removed: 0,
          removedBytes: 0,
          deleteFailures: 0,
        }
      },
    } as unknown as ApiClient
    const r = await cleanupOmpVoucherRetention(client, 365, true)
    expect(calls).toEqual([
      ['/api/omp/recharges/voucher-retention/cleanup', { retentionDays: 365, dryRun: true }],
    ])
    expect(r.candidates).toBe(2)
    // 非法保留天数前端先拦（与后端 1~36500 同口径，不发请求）
    await expect(cleanupOmpVoucherRetention(client, 0, true)).rejects.toThrow(/保留/)
    await expect(cleanupOmpVoucherRetention(client, 36501, false)).rejects.toThrow(/保留/)
    expect(calls).toHaveLength(1)
  })

  it('凭证保留期清理 mock 同语义：终态超期候选、待审永不清、dry-run 不删、真清标 REMOVED 删文件体', () => {
    const old = '2020-01-01T00:00:00.000Z'
    const recharges = [
      { id: 1, status: 'APPROVED', voucherRef: 'v/a.png', createdAtIso: old },
      { id: 2, status: 'PENDING', voucherRef: 'v/b.png', createdAtIso: old },
      { id: 3, status: 'REJECTED', voucherRef: 'v/c.png', createdAtIso: new Date().toISOString() },
    ] as unknown as RechargeRecord[]
    const store = createLocalRechargeVoucherStore(recharges)
    const dry = cleanupVoucherRetentionLocal(store, recharges, 365, true)
    expect(dry.candidates).toBe(1)
    expect(dry.removed).toBe(0)
    expect(listRechargeVouchersLocal(store, 1)[0].status).toBe('READY')
    const real = cleanupVoucherRetentionLocal(store, recharges, 365, false)
    expect(real.removed).toBe(1)
    expect(real.removedBytes).toBeGreaterThan(0)
    const after = listRechargeVouchersLocal(store, 1)[0]
    expect(after.status).toBe('REMOVED')
    expect(after.downloadable).toBe(false)
    expect(store.bodies.size).toBe(2)
    // 待审与未超期不动；重复真清无候选
    expect(listRechargeVouchersLocal(store, 2)[0].status).toBe('READY')
    expect(cleanupVoucherRetentionLocal(store, recharges, 365, false).candidates).toBe(0)
    expect(() => cleanupVoucherRetentionLocal(store, recharges, 0, true)).toThrow(/保留/)
  })

  it('费用单详情/调整/重新计费端点函数路径与载荷', async () => {
    const calls: Array<[string, string, unknown?]> = []
    const client = {
      get: async (path: string) => {
        calls.push(['GET', path])
        return { id: 7, docNo: 'FD7' }
      },
      post: async (path: string, body?: unknown) => {
        calls.push(['POST', path, body])
        return path.endsWith('/recalculate')
          ? { id: 9, status: 'FAILED', failureReason: '未找到对应的方案' }
          : { document: { id: 7 } }
      },
    } as unknown as ApiClient
    await getOmpFeeDocument(client, 7)
    await adjustOmpFeeDocument(client, 7, { feeItemId: null, name: '贴标费', amount: 12.5 })
    const task = await recalculateOmpFeeDocument(client, 7)
    expect(calls).toEqual([
      ['GET', '/api/omp/fee-documents/7'],
      [
        'POST',
        '/api/omp/fee-documents/7/adjustments',
        { feeItemId: null, name: '贴标费', amount: 12.5 },
      ],
      ['POST', '/api/omp/fee-documents/7/recalculate', undefined],
    ])
    expect(task.failureReason).toContain('未找到对应的方案')
  })
})
