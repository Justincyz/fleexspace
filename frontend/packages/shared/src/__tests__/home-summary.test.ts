import { describe, expect, it } from 'vitest'
import { ompHomeSummaryLocal, wmsHomeSummaryLocal } from '../home'

/**
 * 首页汇总 mock 本地引擎（WP-10 盘点 #2/#3/#4/#5，backend/README §81）：
 * 与后端读面同语义同口径——OMP 全租户四卡 + 库存两值、WMS 当前仓库
 * 两值 + 五队列，口径名与后端响应逐字一致。
 */
describe('OMP 首页汇总 mock（全租户）', () => {
  it('四卡拆分与库存两值按种子口径', () => {
    const s = ompHomeSummaryLocal()
    expect(s.scope).toBe('ALL_TENANT')
    expect([s.customerTotal, s.customerActive, s.customerPending, s.customerDisabled]).toEqual([
      5, 3, 1, 1,
    ])
    expect([s.warehouseTotal, s.warehouseEnabled, s.zoneTotal, s.zoneEnabled]).toEqual([3, 3, 4, 4])
    expect([s.locationTotal, s.locationEnabled]).toEqual([4, 4])
    expect(s.pendingReviewProductCount).toBe(2)
    expect([s.employeeTotal, s.employeeEnabled]).toEqual([4, 3])
    // 有可用库存 SKU：MUSETESTSKU01 / -BIG / MUSE-J10-001（HEAVY 可用 0 不计）
    expect(s.availableSkuCount).toBe(3)
    expect(s.availableSkuCaliber).toBe('有可用库存的SKU数（全租户）')
    // 在库总数 = 可用+锁定+次品：(7+1) + 2 + 0 + 10，不含在途
    expect(s.stockInWarehouseTotal).toBe(20)
    expect(s.stockInWarehouseCaliber).toBe('在库总数（不含在途，全租户）')
  })
})

describe('WMS 首页汇总 mock（当前仓库）', () => {
  it('演示仓两值与五队列按后端状态集合口径', () => {
    const s = wmsHomeSummaryLocal('MUSEZIYING')
    expect(s.scope).toBe('WAREHOUSE')
    expect(s.availableSkuCount).toBe(3)
    expect(s.availableSkuCaliber).toBe('有可用库存的SKU数（当前仓库）')
    expect(s.stockInWarehouseTotal).toBe(20)
    expect(s.stockInWarehouseCaliber).toBe('在库总数（不含在途，当前仓库）')
    expect(s.pendingReceivingCount).toBe(2) // submitted + receiving
    expect(s.pendingPutawayCount).toBe(1) // in_progress（done 不计）
    expect(s.pendingOutboundCount).toBe(8) // pending×3/picking×2/pending_review×2/pending_outbound
    expect(s.pendingInterceptionCount).toBe(1) // REQUESTED
    expect(s.pendingRelabelCount).toBe(2) // PROCESSING + PENDING（COMPLETED 不计）
  })

  it('无种子仓库全零不串仓', () => {
    const s = wmsHomeSummaryLocal('MUSEEU01')
    expect(s.availableSkuCount).toBe(0)
    expect(s.stockInWarehouseTotal).toBe(0)
    expect(s.pendingReceivingCount).toBe(0)
    expect(s.pendingOutboundCount).toBe(0)
    expect(s.pendingRelabelCount).toBe(0)
  })
})
