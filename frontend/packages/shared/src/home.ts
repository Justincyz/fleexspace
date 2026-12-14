import type { OmpHomeSummary, WmsHomeSummary } from './api'
import {
  MOCK_INBOUND_ORDERS,
  MOCK_PUTAWAY_ORDERS,
  MOCK_RELABEL_WORK_RECORDS,
  MOCK_STOCK,
  type StockRecord,
} from './inbound'
import { MOCK_EMPLOYEES, MOCK_LOCATIONS, MOCK_ZONES, dashboardSummary } from './masterdata'
import { MOCK_OUTBOUND_ORDERS } from './outbound'

/**
 * 三端首页汇总 mock 本地引擎（WP-10 盘点 #1–#5，backend/README §81）：
 * 与后端读面同语义同口径——OMP 全租户四卡 + 库存两值（可用 SKU = 有
 * 可用库存的 SKU 数、在库总数 = 可用+锁定含次品不含在途，口径名与
 * 后端响应逐字一致）；WMS 当前仓库两值 + 五队列（状态集合与后端单点
 * 定义一致：待收货 submitted/receiving、待上架 pending/in_progress、
 * 待出库 pending/picking/pending_review/pending_outbound 且异常挂起
 * 不计、截单 REQUESTED、换标 PENDING/TO_PICK/PROCESSING）。
 * OMS 可用 SKU mock 口径在 omsDashboard（已审核在册，盘点 #1），不变。
 */

function stockTwoValues(rows: StockRecord[]): {
  availableSkuCount: number
  stockInWarehouseTotal: number
} {
  const availableBySku = new Map<string, number>()
  let total = 0
  for (const row of rows) {
    availableBySku.set(row.sku, (availableBySku.get(row.sku) ?? 0) + row.availableQty)
    total += row.availableQty + row.lockedQty + row.defectiveQty
  }
  return {
    availableSkuCount: [...availableBySku.values()].filter((qty) => qty > 0).length,
    stockInWarehouseTotal: total,
  }
}

export function ompHomeSummaryLocal(): OmpHomeSummary {
  const base = dashboardSummary()
  const two = stockTwoValues(MOCK_STOCK)
  return {
    scope: 'ALL_TENANT',
    customerTotal: base.customerTotal,
    customerActive: base.customerActive,
    customerPending: base.customerPending,
    customerDisabled: base.customerDisabled,
    warehouseTotal: base.warehouseTotal,
    warehouseEnabled: base.warehouseEnabled,
    zoneTotal: base.zoneTotal,
    zoneEnabled: MOCK_ZONES.filter((z) => z.enabled).length,
    locationTotal: base.locationTotal,
    locationEnabled: MOCK_LOCATIONS.filter((l) => l.enabled).length,
    pendingReviewProductCount: base.pendingReviewCount,
    employeeTotal: base.employeeTotal,
    employeeEnabled: MOCK_EMPLOYEES.filter((e) => e.status === '启用').length,
    availableSkuCount: two.availableSkuCount,
    availableSkuCaliber: '有可用库存的SKU数（全租户）',
    stockInWarehouseTotal: two.stockInWarehouseTotal,
    stockInWarehouseCaliber: '在库总数（不含在途，全租户）',
  }
}

/** mock 换标种子 warehouseId 1 = 演示仓 MUSEZIYING（种子注释同口径） */
const MOCK_RELABEL_WAREHOUSE_ID: Record<string, number> = { MUSEZIYING: 1 }

export function wmsHomeSummaryLocal(warehouseCode: string): WmsHomeSummary {
  const two = stockTwoValues(MOCK_STOCK.filter((r) => r.warehouseCode === warehouseCode))
  const relabelWarehouseId = MOCK_RELABEL_WAREHOUSE_ID[warehouseCode]
  return {
    scope: 'WAREHOUSE',
    warehouseId: relabelWarehouseId ?? 0,
    availableSkuCount: two.availableSkuCount,
    availableSkuCaliber: '有可用库存的SKU数（当前仓库）',
    stockInWarehouseTotal: two.stockInWarehouseTotal,
    stockInWarehouseCaliber: '在库总数（不含在途，当前仓库）',
    pendingReceivingCount: MOCK_INBOUND_ORDERS.filter(
      (o) => o.warehouseCode === warehouseCode && ['submitted', 'receiving'].includes(o.status),
    ).length,
    pendingPutawayCount: MOCK_PUTAWAY_ORDERS.filter(
      (o) => o.warehouseCode === warehouseCode && ['pending', 'in_progress'].includes(o.status),
    ).length,
    pendingOutboundCount: MOCK_OUTBOUND_ORDERS.filter(
      (o) =>
        o.warehouseCode === warehouseCode &&
        o.wmsStatus !== null &&
        ['pending', 'picking', 'pending_review', 'pending_outbound'].includes(o.wmsStatus) &&
        !o.abnormalHold,
    ).length,
    pendingInterceptionCount: MOCK_OUTBOUND_ORDERS.filter(
      (o) => o.warehouseCode === warehouseCode && o.interceptionStatus === 'REQUESTED',
    ).length,
    pendingRelabelCount:
      relabelWarehouseId === undefined
        ? 0
        : MOCK_RELABEL_WORK_RECORDS.filter(
            (r) =>
              r.warehouseId === relabelWarehouseId &&
              ['PENDING', 'TO_PICK', 'PROCESSING'].includes(r.status),
          ).length,
  }
}
