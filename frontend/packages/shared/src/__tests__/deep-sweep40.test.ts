import { describe, expect, it } from 'vitest'
import {
  createApiClient,
  getOmpAttachmentCapacity,
  getOmpRechargeVoucherSummary,
  getOmsRechargeVoucherSummary,
  mockRechargeVoucherSummary,
  rechargeVoucherSummaryText,
} from '../api'

/**
 * 深挖四十轮前端（backend §160，契约 OMP v1.0.65 / OMS v1.0.46）：
 * - 充值凭证 summary：OMP 审核面/OMS 本客户 wrapper 路径与定界、
 *   mock 与清单同源（maxCount=5）、呈现文案不臆造上限。
 * - 容量水位 breakdownBytes 分项（announcement/voucher/ticket，
 *   和=usedBytes）DTO 透传，页面映射呈现。
 */

function stubClient(data: unknown, calls: string[]) {
  return createApiClient({
    baseUrl: 'http://x',
    tenantId: '7',
    fetchFn: async (url: string) => {
      calls.push(url)
      return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    },
  })
}

describe('深挖四十轮 · 充值凭证 summary 与容量分项', () => {
  it('凭证 summary wrapper：OMP 审核面路径与 OMS account 定界', async () => {
    const calls: string[] = []
    const data = {
      count: 2,
      totalSizeBytes: 3072,
      maxCount: 5,
      maxFileSizeBytes: 10485760,
      remainingCount: 3,
    }
    const client = stubClient(data, calls)
    await expect(getOmpRechargeVoucherSummary(client, 42)).resolves.toEqual(data)
    await expect(getOmsRechargeVoucherSummary(client, 'devcust', 42)).resolves.toEqual(data)
    expect(calls[0]).toContain('/api/omp/recharges/42/voucher/summary')
    expect(calls[1]).toContain('/api/oms/billing/recharges/42/voucher/summary')
    expect(calls[1]).toContain('account=devcust')
  })

  it('mock 凭证 summary 与清单同源：maxCount=5、剩余不为负', () => {
    const summary = mockRechargeVoucherSummary([{ sizeBytes: 1024 }, { sizeBytes: 2048 }])
    expect(summary).toEqual({
      count: 2,
      totalSizeBytes: 3072,
      maxCount: 5,
      maxFileSizeBytes: 10 * 1024 * 1024,
      remainingCount: 3,
    })
    const full = mockRechargeVoucherSummary(Array.from({ length: 6 }, () => ({ sizeBytes: 1 })))
    expect(full.remainingCount).toBe(0)
    expect(rechargeVoucherSummaryText(summary)).toContain('2/5')
    expect(rechargeVoucherSummaryText(summary)).toContain('还可上传 3 份')
  })

  it('容量 DTO breakdownBytes 分项透传且和=usedBytes', async () => {
    const calls: string[] = []
    const client = stubClient(
      {
        tenantId: 7,
        usedBytes: 6000,
        breakdownBytes: { announcement: 1000, voucher: 2000, ticket: 3000 },
        limitBytes: 2147483648,
        warnBytes: 1717986919,
        usageRatio: 0.0000028,
        level: 'NORMAL',
        uploadBlocked: false,
      },
      calls,
    )
    const dto = await getOmpAttachmentCapacity(client)
    expect(dto.breakdownBytes).toEqual({ announcement: 1000, voucher: 2000, ticket: 3000 })
    const b = dto.breakdownBytes!
    expect(b.announcement + b.voucher + b.ticket).toBe(dto.usedBytes)
  })
})
