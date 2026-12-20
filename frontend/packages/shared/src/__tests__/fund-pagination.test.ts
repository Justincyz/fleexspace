import { describe, expect, it } from 'vitest'
import { listOmpBalanceFlows, listOmsBalanceFlows, type ApiClient } from '../api'
import { MOCK_BALANCE_FLOWS, pageBalanceFlowsLocal } from '../billing'

/**
 * 资金流水分页呈现（backend §120，契约 OMP v1.0.50 / OMS v1.0.35）：
 * page 默认 0、size 默认 50 且 1~200 钳制，响应 {items,total,page,size}；
 * mock 本地分页与后端同语义，币种筛选与同源同序（TC-WP09-013）不变。
 */

describe('资金流水 mock 分页（backend §120）', () => {
  it('按客户+币种筛选后分页切片，total 为筛选后全量', () => {
    const page0 = pageBalanceFlowsLocal(MOCK_BALANCE_FLOWS, '5PAE001', 'USD', 0, 2)
    expect(page0.total).toBe(3)
    expect(page0.items.map((f) => f.id)).toEqual([1, 2])
    expect(page0.page).toBe(0)
    expect(page0.size).toBe(2)
    const page1 = pageBalanceFlowsLocal(MOCK_BALANCE_FLOWS, '5PAE001', 'USD', 1, 2)
    expect(page1.items.map((f) => f.id)).toEqual([3])
    expect(page1.total).toBe(3)
  })

  it('size 钳制 1~200、page 负数归 0（同后端口径）', () => {
    expect(pageBalanceFlowsLocal(MOCK_BALANCE_FLOWS, '5PAE001', 'USD', 0, 999).size).toBe(200)
    expect(pageBalanceFlowsLocal(MOCK_BALANCE_FLOWS, '5PAE001', 'USD', 0, 0).size).toBe(1)
    expect(pageBalanceFlowsLocal(MOCK_BALANCE_FLOWS, '5PAE001', 'USD', -3, 50).page).toBe(0)
  })
})

describe('资金流水 real 端点（契约 OMP v1.0.50 / OMS v1.0.35）', () => {
  it('OMP/OMS 两端点逐字 + 分页参数透传 + DTO 金额规范化', async () => {
    const calls: Array<{ path: string; params: unknown }> = []
    const client = {
      get: async (path: string, params: unknown) => {
        calls.push({ path, params })
        return {
          items: [
            {
              id: 9,
              customerId: 11,
              currency: 'USD',
              type: 'FEE_CHARGE',
              amount: -6.5,
              balanceAfter: 25.1,
              refType: 'FEE_DOCUMENT',
              refId: 3,
              refDocNo: 'FD-1',
              note: '过账',
              createdAt: '2026-11-21T18:02:11Z',
            },
          ],
          total: 21,
          page: 1,
          size: 20,
        }
      },
    } as unknown as ApiClient
    const omp = await listOmpBalanceFlows(client, 11, 'USD', 1, 20)
    const oms = await listOmsBalanceFlows(client, 11, 'USD', 1, 20)
    expect(calls).toEqual([
      { path: '/api/omp/balances/flows', params: { customerId: 11, currency: 'USD', page: 1, size: 20 } },
      { path: '/api/oms/billing/flows', params: { customerId: 11, currency: 'USD', page: 1, size: 20 } },
    ])
    for (const result of [omp, oms]) {
      expect(result.total).toBe(21)
      expect(result.page).toBe(1)
      expect(result.size).toBe(20)
      expect(result.items[0]?.amount).toBe('-6.500000')
      expect(result.items[0]?.balanceAfter).toBe('25.100000')
      expect(result.items[0]?.refDocNo).toBe('FD-1')
    }
  })
})
