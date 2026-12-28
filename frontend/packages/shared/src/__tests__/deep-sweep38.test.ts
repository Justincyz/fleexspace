import { describe, expect, it, vi } from 'vitest'
import {
  collectMenuCodes,
  createApiClient,
  createLocalPdaDeviceStore,
  getOmpTicketAttachmentSummary,
  getOmsTicketAttachmentSummary,
  getWmsTicketAttachmentSummary,
  listBindTokensLocal,
  listOmpPdaBindTokens,
  mockTicketAttachmentSummary,
  OMP_PERMISSION_TREE,
  pdaBindTokenStatusLabel,
  revokeBindTokenLocal,
  revokeOmpPdaBindToken,
  uploadMockTicketAttachment,
  type FetchFn,
} from '../index'

/**
 * 深挖三十八轮前端：PDA bind-token 列表/撤销（契约 OMP v1.0.63，
 * backend §158，只下发元数据不回显明文/哈希、撤销即失效幂等）+
 * OMP-7.12 PDA设备管理权限节点勾选呈现 + 三端工单附件 summary
 * 容量呈现（OMP v1.0.63/OMS v1.0.44/WMS v1.0.35，count/总量/上限/剩余）。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

function recordingClient(handler: (url: string, init?: RequestInit) => Response) {
  const calls: Array<{ url: string; method: string }> = []
  const fetchFn: FetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET' })
    return handler(String(input), init)
  }) as unknown as FetchFn
  return {
    client: createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn }),
    calls,
  }
}

const TOKEN_META = {
  id: 41,
  warehouseId: 1,
  status: 'ACTIVE',
  expiresAt: '2026-12-28T00:00:00Z',
  consumedAt: null,
  consumedDeviceId: null,
  revokedAt: null,
  revokedBy: null,
  issuedBy: 'ops01',
  createdAt: '2026-12-27T00:00:00Z',
}

describe('深挖三十八轮 bind-token 列表/撤销', () => {
  it('列表默认 ACTIVE + status/warehouseId/分页查询，只映射元数据', async () => {
    const { client, calls } = recordingClient(() =>
      okResponse({ items: [TOKEN_META], total: 1, page: 0, size: 20 }),
    )
    const page = await listOmpPdaBindTokens(client, { warehouseId: 1, status: 'REVOKED' }, 0, 20)
    expect(calls[0].url).toContain('/api/omp/pda/bind-tokens')
    expect(calls[0].url).toContain('warehouseId=1')
    expect(calls[0].url).toContain('status=REVOKED')
    expect(page.items[0]).toEqual(TOKEN_META)
    expect(page.items[0]).not.toHaveProperty('bindToken')
    expect(page.items[0]).not.toHaveProperty('tokenHash')
  })

  it('撤销 POST /revoke 回元数据；状态标签四态明示', async () => {
    const { client, calls } = recordingClient(() =>
      okResponse({ ...TOKEN_META, status: 'REVOKED', revokedAt: '2026-12-27T01:00:00Z', revokedBy: 'ops01' }),
    )
    const revoked = await revokeOmpPdaBindToken(client, 41)
    expect(calls[0].method).toBe('POST')
    expect(calls[0].url).toContain('/api/omp/pda/bind-tokens/41/revoke')
    expect(revoked.status).toBe('REVOKED')
    expect(pdaBindTokenStatusLabel('ACTIVE')).toBe('有效')
    expect(pdaBindTokenStatusLabel('CONSUMED')).toBe('已消费')
    expect(pdaBindTokenStatusLabel('REVOKED')).toBe('已撤销')
    expect(pdaBindTokenStatusLabel('EXPIRED')).toBe('已过期')
  })

  it('mock 同语义：签发入列表、撤销即失效且幂等、已消费拒绝撤销', () => {
    const store = createLocalPdaDeviceStore()
    const issued = store.issueBindToken(1)
    const active = listBindTokensLocal(store, {}, 0, 20)
    expect(active.items.some((t) => t.warehouseId === 1 && t.status === 'ACTIVE')).toBe(true)
    const target = active.items.find((t) => t.status === 'ACTIVE')!
    const revoked = revokeBindTokenLocal(store, target.id, 'ops01')
    expect(revoked.status).toBe('REVOKED')
    expect(revokeBindTokenLocal(store, target.id, 'ops01').status).toBe('REVOKED')
    expect(() => store.consumeBindToken(issued.bindToken)).toThrow(/撤销/)
    expect(listBindTokensLocal(store, { status: 'REVOKED' }, 0, 20).items.map((t) => t.id)).toContain(target.id)
    const issued2 = store.issueBindToken(1)
    store.consumeBindToken(issued2.bindToken)
    const consumed = listBindTokensLocal(store, { status: 'CONSUMED' }, 0, 20).items[0]
    expect(() => revokeBindTokenLocal(store, consumed.id, 'ops01')).toThrow(/已消费|已使用/)
  })
})

describe('深挖三十八轮 OMP-7.12 权限节点呈现', () => {
  it('OMP 权限树含系统设置/PDA设备管理 + 6 按钮节点', () => {
    const codes = collectMenuCodes(OMP_PERMISSION_TREE)
    expect(codes).toContain('omp.system.pda-devices')
    for (const suffix of ['view', 'issue-token', 'view-tokens', 'revoke-token', 'disable', 'enable']) {
      expect(codes).toContain(`omp.system.pda-devices.${suffix}`)
    }
  })
})

describe('深挖三十八轮工单附件 summary', () => {
  it('三端 summary 路径与定界参数（OMS account / WMS warehouseId）', async () => {
    const summary = { count: 2, totalSizeBytes: 3000, maxCount: 10, maxFileSizeBytes: 10485760, remainingCount: 8 }
    const { client, calls } = recordingClient(() => okResponse(summary))
    expect(await getOmpTicketAttachmentSummary(client, 9001)).toEqual(summary)
    expect(await getOmsTicketAttachmentSummary(client, 'devcust', 9001)).toEqual(summary)
    expect(await getWmsTicketAttachmentSummary(client, 1, 9001)).toEqual(summary)
    expect(calls[0].url).toContain('/api/omp/tickets/9001/attachments/summary')
    expect(calls[1].url).toContain('/api/oms/tickets/9001/attachments/summary')
    expect(calls[1].url).toContain('account=devcust')
    expect(calls[2].url).toContain('/api/wms/tickets/9001/attachments/summary')
    expect(calls[2].url).toContain('warehouseId=1')
  })

  it('mock summary 与清单同源：count/总量/上限/剩余不臆造', () => {
    const before = mockTicketAttachmentSummary(9002)
    uploadMockTicketAttachment(9002, { name: 'a.png', size: 1000, type: 'image/png' }, 'OMP', 'ops01')
    const after = mockTicketAttachmentSummary(9002)
    expect(after.count).toBe(before.count + 1)
    expect(after.totalSizeBytes).toBe(before.totalSizeBytes + 1000)
    expect(after.maxCount).toBe(10)
    expect(after.maxFileSizeBytes).toBe(10 * 1024 * 1024)
    expect(after.remainingCount).toBe(after.maxCount - after.count)
  })
})
