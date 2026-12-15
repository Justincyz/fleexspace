import { describe, expect, it } from 'vitest'
import {
  ompHomeRangeLocal,
  ompHomeSummaryLocal,
  omsHomeRangeLocal,
  wmsHomeRangeLocal,
  wmsHomeSummaryLocal,
} from '../home'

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

describe('首页区间单量/费用 mock（D0016，backend/README §82）', () => {
  it('默认近 7 日、逐币种已产生费用与通用费用三端口径', () => {
    const query = { today: '2026-12-14', serverTimezone: 'Asia/Shanghai' }
    const omp = ompHomeRangeLocal(query)
    expect([omp.from, omp.to, omp.scope, omp.dayAttribution]).toEqual([
      '2026-12-08',
      '2026-12-14',
      'ALL_TENANT',
      'SERVER_DATE',
    ])
    expect([omp.inboundOrderCount, omp.outboundOrderCount]).toEqual([0, 0])
    expect(omp.feeCaliber).toBe('INCURRED')
    expect(omp.feeCaliberLabel).toBe('已产生费用')
    // 通用费用 USD 128.5 - 15；EUR 已作废不计
    expect(omp.feesByCurrency).toEqual([
      { currency: 'USD', amount: '113.500000', documentCount: 2 },
    ])
    expect(omsHomeRangeLocal('5PAE001', query).feesByCurrency).toEqual(omp.feesByCurrency)
    // 通用费用无仓库归属，WMS 当前仓不计；零单仍保留当前仓当地时间行
    const wms = wmsHomeRangeLocal('MUSEZIYING', query)
    expect(wms.feesByCurrency).toEqual([])
    expect(wms.warehouseBreakdowns).toHaveLength(1)
    expect(wms.warehouseBreakdowns[0].warehouseTimezone).toBe('America/Los_Angeles')
    expect(wms.warehouseBreakdowns[0].latestOrderCreatedAtWarehouseLocalTime).toBeNull()
  })

  it('自定义区间双值按创建时间与三端范围，逐仓当地时间留痕', () => {
    const query = {
      from: '2026-12-03',
      to: '2026-12-06',
      serverTimezone: 'Asia/Shanghai',
    }
    const omp = ompHomeRangeLocal(query)
    expect([omp.inboundOrderCount, omp.outboundOrderCount]).toEqual([4, 12])
    expect(omp.warehouseBreakdowns).toEqual([
      {
        warehouseId: 1,
        warehouseTimezone: 'America/Los_Angeles',
        inboundOrderCount: 4,
        outboundOrderCount: 12,
        rangeStartWarehouseLocalTime: '2026-12-02T08:00:00',
        rangeEndWarehouseLocalTime: '2026-12-06T08:00:00',
        latestOrderCreatedAtWarehouseLocalTime: '2026-12-05T18:40:00',
      },
    ])
    const oms = omsHomeRangeLocal('5PAE001', query)
    expect([oms.scope, oms.inboundOrderCount, oms.outboundOrderCount]).toEqual(['CUSTOMER', 3, 11])
    const wms = wmsHomeRangeLocal('MUSEEU01', query)
    expect([wms.scope, wms.inboundOrderCount, wms.outboundOrderCount]).toEqual(['WAREHOUSE', 0, 0])
    expect(wms.warehouseBreakdowns[0].warehouseTimezone).toBe('Europe/Berlin')
  })

  it('费用已产生/已结算双口径逐币种单列，区间校验与后端同文案', () => {
    const range = { from: '2026-11-21', to: '2026-11-25', serverTimezone: 'Asia/Shanghai' }
    expect(ompHomeRangeLocal(range).feesByCurrency).toEqual([
      { currency: 'USD', amount: '93.760000', documentCount: 5 },
    ])
    const settled = ompHomeRangeLocal({ ...range, feeCaliber: 'SETTLED' })
    expect(settled.feeCaliberLabel).toBe('已结算费用（已出账）')
    expect(settled.feesByCurrency).toEqual([
      { currency: 'USD', amount: '26.850000', documentCount: 1 },
    ])
    expect(omsHomeRangeLocal('5PAE001', range).feesByCurrency).toEqual([
      { currency: 'USD', amount: '67.350000', documentCount: 3 },
    ])
    expect(() => ompHomeRangeLocal({ from: '2026-12-06', to: '2026-12-03' })).toThrow(
      '区间结束日期不能早于起始日期',
    )
    expect(() => ompHomeRangeLocal({ from: '2025-01-01', to: '2026-01-02' })).toThrow(
      '自定义区间最长 366 日',
    )
  })
})
