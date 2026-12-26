import type {
  HomeFeeCaliber,
  HomeRangeQuery,
  HomeRangeSummary,
  HomeRangeWarehouseBreakdown,
  OmpHomeSummary,
  WmsHomeSummary,
} from './api'
import { feeDocumentReceivableTotal, sharedMockBillingState } from './billing'
import { getMockGenericFeeState } from './generic-fee'
import {
  MOCK_INBOUND_ORDERS,
  MOCK_PUTAWAY_ORDERS,
  MOCK_RELABEL_WORK_RECORDS,
  MOCK_STOCK,
  type StockRecord,
} from './inbound'
import {
  MOCK_CUSTOMERS,
  MOCK_EMPLOYEES,
  MOCK_LOCATIONS,
  MOCK_WAREHOUSE_RECORDS,
  MOCK_ZONES,
  dashboardSummary,
} from './masterdata'
import { sumMoney } from './money'
import { MOCK_OUTBOUND_ORDERS } from './outbound'
import { dateInTimeZone, formatDateTimeInTimeZone, resolveDisplayTimeZone } from './time'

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

/**
 * 三端首页区间单量/费用 mock 本地引擎（D0016，WP-10 盘点 #6/#7，
 * backend/README §82）：与后端 HomeRangeSummaryService 同语义——区间
 * 可自定义、默认近 7 日、只给一端按 7 日补齐、最长 366 日；单量按
 * 创建时间全部状态计数，当前以服务端日期归日（不做仓库时区归日），
 * 逐仓保留仓库时区与当地时间；费用按 businessDate 落区间、逐币种
 * 单列不折算，默认已产生（BILLED/POSTED 费用单 + 未作废通用费用），
 * 保留已结算（POSTED 费用单 settlementAmount 优先 + 已出账通用费用）。
 * 通用费用无仓库归属，WMS 当前仓不计。today/serverTimezone 仅供
 * 测试注入确定性口径，页面不传、走运行时服务端时区。
 */
export interface HomeRangeLocalQuery extends HomeRangeQuery {
  today?: string
  serverTimezone?: string
}

const HOME_RANGE_MAX_DAYS = 366
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/

function parseHomeRangeDate(value: string): Date {
  if (!DATE_RE.test(value)) throw new Error(`日期格式须为 YYYY-MM-DD: ${value}`)
  const date = new Date(`${value}T00:00:00.000Z`)
  if (Number.isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== value) {
    throw new Error(`日期格式须为 YYYY-MM-DD: ${value}`)
  }
  return date
}

function addHomeRangeDays(value: string, days: number): string {
  const date = parseHomeRangeDate(value)
  date.setUTCDate(date.getUTCDate() + days)
  return date.toISOString().slice(0, 10)
}

function resolveHomeRange(
  query: HomeRangeLocalQuery,
  serverTimezone: string,
): { from: string; to: string } {
  const today = query.today ?? dateInTimeZone(new Date().toISOString(), serverTimezone)
  parseHomeRangeDate(today)
  let from = query.from
  let to = query.to
  if (!from && !to) {
    to = today
    from = addHomeRangeDays(to, -6)
  } else if (!from && to) {
    from = addHomeRangeDays(to, -6)
  } else if (from && !to) {
    to = addHomeRangeDays(from, 6)
  }
  const resolvedFrom = from as string
  const resolvedTo = to as string
  const days =
    (parseHomeRangeDate(resolvedTo).getTime() - parseHomeRangeDate(resolvedFrom).getTime()) /
      86_400_000 +
    1
  if (days < 1) throw new Error('区间结束日期不能早于起始日期')
  if (days > HOME_RANGE_MAX_DAYS) throw new Error(`自定义区间最长 ${HOME_RANGE_MAX_DAYS} 日`)
  return { from: resolvedFrom, to: resolvedTo }
}

/** 页面默认区间（近 7 日，含今日）；real 首拉仍省略参数由服务端定界。 */
export function defaultHomeRange(today = dateInTimeZone(new Date().toISOString(), 'UTC')): {
  from: string
  to: string
} {
  return resolveHomeRange({ today }, 'UTC')
}

function zonedDateStartInstant(date: string, timeZone: string): Date {
  const zone = resolveDisplayTimeZone(timeZone).timeZone
  let guess = parseHomeRangeDate(date).getTime()
  for (let i = 0; i < 3; i += 1) {
    const local = formatDateTimeInTimeZone(new Date(guess).toISOString(), zone)
    const localAsUtc = Date.parse(`${local.replace(' ', 'T')}Z`)
    const offset = localAsUtc - guess
    const next = parseHomeRangeDate(date).getTime() - offset
    if (next === guess) break
    guess = next
  }
  return new Date(guess)
}

function localDateTime(instant: Date, timeZone: string): string {
  return formatDateTimeInTimeZone(instant.toISOString(), timeZone).replace(' ', 'T')
}

interface HomeRangeScope {
  scope: HomeRangeSummary['scope']
  warehouseId: number | null
  customerId: number | null
  customerCode?: string
  warehouseCode?: string
  includeGenericFees: boolean
}

function mockWarehouseId(code: string): number {
  const index = MOCK_WAREHOUSE_RECORDS.findIndex((w) => w.code === code)
  return index < 0 ? 0 : index + 1
}

function homeRangeLocal(scope: HomeRangeScope, query: HomeRangeLocalQuery): HomeRangeSummary {
  const serverTimezone = resolveDisplayTimeZone(
    query.serverTimezone ?? Intl.DateTimeFormat().resolvedOptions().timeZone,
  ).timeZone
  const { from, to } = resolveHomeRange(query, serverTimezone)
  const feeCaliber: HomeFeeCaliber = query.feeCaliber ?? 'INCURRED'
  const fromInstant = zonedDateStartInstant(from, serverTimezone)
  const toExclusiveInstant = zonedDateStartInstant(addHomeRangeDays(to, 1), serverTimezone)

  const inScope = (customerCode: string, warehouseCode: string) =>
    (!scope.customerCode || customerCode === scope.customerCode) &&
    (!scope.warehouseCode || warehouseCode === scope.warehouseCode)
  const inRange = (createdAtIso: string) => {
    const created = new Date(createdAtIso).getTime()
    return created >= fromInstant.getTime() && created < toExclusiveInstant.getTime()
  }

  interface Accumulator {
    inbound: number
    outbound: number
    latest: Date | null
  }
  const byWarehouse = new Map<string, Accumulator>()
  if (scope.warehouseCode) {
    byWarehouse.set(scope.warehouseCode, { inbound: 0, outbound: 0, latest: null })
  }
  const accumulate = (
    rows: Array<{ customerCode: string; warehouseCode: string; createdAtIso: string }>,
    inbound: boolean,
  ) => {
    for (const row of rows) {
      if (!inScope(row.customerCode, row.warehouseCode) || !inRange(row.createdAtIso)) continue
      const acc = byWarehouse.get(row.warehouseCode) ?? { inbound: 0, outbound: 0, latest: null }
      if (inbound) acc.inbound += 1
      else acc.outbound += 1
      const created = new Date(row.createdAtIso)
      if (!acc.latest || created > acc.latest) acc.latest = created
      byWarehouse.set(row.warehouseCode, acc)
    }
  }
  accumulate(MOCK_INBOUND_ORDERS, true)
  accumulate(MOCK_OUTBOUND_ORDERS, false)

  const warehouseBreakdowns: HomeRangeWarehouseBreakdown[] = [...byWarehouse.entries()]
    .map(([warehouseCode, acc]) => {
      const warehouse = MOCK_WAREHOUSE_RECORDS.find((w) => w.code === warehouseCode)
      const warehouseTimezone = warehouse?.timeZone ?? 'UTC'
      return {
        warehouseId: mockWarehouseId(warehouseCode),
        warehouseTimezone,
        inboundOrderCount: acc.inbound,
        outboundOrderCount: acc.outbound,
        rangeStartWarehouseLocalTime: localDateTime(fromInstant, warehouseTimezone),
        rangeEndWarehouseLocalTime: localDateTime(toExclusiveInstant, warehouseTimezone),
        latestOrderCreatedAtWarehouseLocalTime: acc.latest
          ? localDateTime(acc.latest, warehouseTimezone)
          : null,
      }
    })
    .sort((a, b) => a.warehouseId - b.warehouseId)

  const feeRows: Array<{ currency: string; amount: string }> = []
  for (const doc of sharedMockBillingState().feeDocuments) {
    if (!inScope(doc.customerCode, doc.warehouseCode)) continue
    if (doc.businessDate < from || doc.businessDate > to) continue
    if (feeCaliber === 'INCURRED') {
      if (doc.status !== 'BILLED' && doc.status !== 'POSTED') continue
      feeRows.push({ currency: doc.currency, amount: feeDocumentReceivableTotal(doc) })
    } else {
      if (doc.status !== 'POSTED') continue
      feeRows.push({
        currency: doc.currency,
        amount: doc.settlementAmount ?? feeDocumentReceivableTotal(doc),
      })
    }
  }
  if (scope.includeGenericFees) {
    for (const record of getMockGenericFeeState().records) {
      if (scope.customerCode && record.customerCode !== scope.customerCode) continue
      if (record.businessDate < from || record.businessDate > to) continue
      const included =
        feeCaliber === 'INCURRED'
          ? record.status === 'UNBILLED' || record.status === 'BILLED'
          : record.status === 'BILLED'
      if (included) feeRows.push({ currency: record.currency, amount: record.amount })
    }
  }
  const fees = new Map<string, { amounts: string[]; documentCount: number }>()
  for (const row of feeRows) {
    const acc = fees.get(row.currency) ?? { amounts: [], documentCount: 0 }
    acc.amounts.push(row.amount)
    acc.documentCount += 1
    fees.set(row.currency, acc)
  }

  return {
    scope: scope.scope,
    warehouseId: scope.warehouseId,
    customerId: scope.customerId,
    from,
    to,
    serverTimezone,
    dayAttribution: 'SERVER_DATE',
    inboundOrderCount: warehouseBreakdowns.reduce((sum, row) => sum + row.inboundOrderCount, 0),
    outboundOrderCount: warehouseBreakdowns.reduce((sum, row) => sum + row.outboundOrderCount, 0),
    feeCaliber,
    feeCaliberLabel: feeCaliber === 'SETTLED' ? '已结算费用（已出账）' : '已产生费用',
    feesByCurrency: [...fees.entries()]
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([currency, acc]) => ({
        currency,
        amount: sumMoney(acc.amounts),
        documentCount: acc.documentCount,
      })),
    warehouseBreakdowns,
  }
}

export function ompHomeRangeLocal(query: HomeRangeLocalQuery = {}): HomeRangeSummary {
  return homeRangeLocal(
    { scope: 'ALL_TENANT', warehouseId: null, customerId: null, includeGenericFees: true },
    query,
  )
}

export function omsHomeRangeLocal(
  customerCode: string,
  query: HomeRangeLocalQuery = {},
): HomeRangeSummary {
  const index = MOCK_CUSTOMERS.findIndex((c) => c.code === customerCode)
  return homeRangeLocal(
    {
      scope: 'CUSTOMER',
      warehouseId: null,
      customerId: index < 0 ? null : index + 1,
      customerCode,
      includeGenericFees: true,
    },
    query,
  )
}

export function wmsHomeRangeLocal(
  warehouseCode: string,
  query: HomeRangeLocalQuery = {},
): HomeRangeSummary {
  return homeRangeLocal(
    {
      scope: 'WAREHOUSE',
      warehouseId: mockWarehouseId(warehouseCode),
      customerId: null,
      warehouseCode,
      includeGenericFees: false,
    },
    query,
  )
}
