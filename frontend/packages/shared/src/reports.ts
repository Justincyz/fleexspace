/**
 * 统计分析本地规则层 —— 库存分析（期间统计）/ 库龄分析两张报表的 mock
 * 同语义实现与报表页专属演示数据（统计分析两页接线包 2026-12-10）。
 *
 * 口径与后端 InventoryReportService（backend/README §63）逐项同源：
 * - 期间统计：行键 = 客户 × 仓 × 产品 × 质量（次品单独列行）；期初 = 窗口
 *   前流水 delta_total 之和；窗口内流水按类型分列（入库 = PUTAWAY_IN /
 *   DEFECTIVE_IN 且 docType≠RETURN；退件 = 同上 docType=RETURN；移库 =
 *   TRANSFER_IN + TRANSFER_OUT 带符号净额；出库 = DEDUCT_OUT；调整 =
 *   ADJUST；盘点 = STOCKTAKE_GAIN + STOCKTAKE_LOSS；处置 =
 *   DEFECTIVE_DESTROY + DEFECTIVE_DISPOSE；LOCK / RELEASE 不入列）；期末 =
 *   期初 + 七类流水之和；仅呈现有流水或期初/期末非零的分组；行序按
 *   客户/仓/产品/质量（POSITIVE 先于 DEFECTIVE）升序。
 * - 合计行由明细行逐列相加生成（与后端同结构，合计恒等于明细之和）；
 *   异常行照常计入合计；负统计判据只取库存类统计值（期初/期末、库龄
 *   段量、在库件数），命中即 anomaly + 与后端逐字一致的原因文案，并汇入
 *   anomalies 清单（库龄面无 anomalies 清单，标记在行上）。
 * - 库龄分析：在库批次行（batchNo ≤ asOf）按上架日期算库龄 = asOf −
 *   上架日 + 1，五段 0~30/31~60/61~90/91~180/>180；重量/体积/申报价值取
 *   产品计量（单件重、单件体积 = 长×宽×高 cm³→m³、申报价），平均库龄为
 *   件数加权（2 位）；舍入口径同后端 scale：重量 4 位、体积 6 位、申报
 *   4 位、平均库龄 2 位（HALF_UP）。
 *
 * 与 real 的唯一结构差异：后端质量经流水关联的账本行取得，mock 流水行
 * 直接携带质量字段（演示数据按账本行质量著录，同源等价）。
 *
 * 演示数据为**报表页专属种子**（本文件内，不进全局 MOCK_STOCK 等演示
 * 基线，不影响其他页面口径）：流水与批次以「锚点日 = 今天」的日偏移著录，
 * 保证任意打开日期下默认窗口（近 30 天）与库龄分段呈现稳定；含一条次品
 * 行（退件上架 + 跨质量移库 + 处置）与一条负值 anomaly 演示行（无源出库
 * 致期末为负的脏账行，客户 5PAE002 / MUSE-J10-001，照实呈现不修正）。
 */

import type {
  AgeAnalysisDto,
  AgeRowDto,
  AgeTotalsDto,
  PeriodAnalysisDto,
  PeriodRowDto,
  PeriodTotalsDto,
  ReportQuality,
} from './api'

// ---------------------------------------------------------------------------
// 报表演示目录（数值 ID 与 DTO 形 mock 记录的既有约定同源：客户 11 =
// 5PAE001、12 = 5PAE002；仓 21 = MUSEZIYING、22 = MUSEEU01；产品计量与
// MOCK_PRODUCTS 的 p1/p2 同值）
// ---------------------------------------------------------------------------

export interface ReportDirectoryEntry {
  id: number
  code: string
}

export const MOCK_REPORT_CUSTOMERS: ReportDirectoryEntry[] = [
  { id: 11, code: '5PAE001' },
  { id: 12, code: '5PAE002' },
]

export const MOCK_REPORT_WAREHOUSES: ReportDirectoryEntry[] = [
  { id: 21, code: 'MUSEZIYING' },
  { id: 22, code: 'MUSEEU01' },
]

/** 产品计量（库龄分析取数：单件重 / 单件尺寸 / 申报价；与 MOCK_PRODUCTS 同值） */
export interface ReportProductMeasure {
  id: number
  customerId: number
  sku: string
  weightKg: number
  lengthCm: number
  widthCm: number
  heightCm: number
  declaredPrice: number
}

export const MOCK_REPORT_PRODUCTS: ReportProductMeasure[] = [
  {
    id: 31,
    customerId: 11,
    sku: 'MUSETESTSKU01',
    weightKg: 0.5,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    declaredPrice: 10,
  },
  {
    id: 32,
    customerId: 11,
    sku: 'MUSETESTSKU02-BIG',
    weightKg: 5,
    lengthCm: 100,
    widthCm: 100,
    heightCm: 100,
    declaredPrice: 50,
  },
  {
    id: 33,
    customerId: 12,
    sku: 'MUSE-J10-001',
    weightKg: 1.2,
    lengthCm: 20,
    widthCm: 15,
    heightCm: 10,
    declaredPrice: 25,
  },
]

// ---------------------------------------------------------------------------
// 演示流水 / 批次（日偏移著录，锚点日 = 构建日）
// ---------------------------------------------------------------------------

/** mock 流水行（后端 InventoryTransaction 的报表相关子集 + 质量直带） */
export interface ReportTxRecord {
  id: number
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  /** 账本流水类型（后端 TxType 枚举名原文） */
  type: string
  docType: string | null
  deltaTotal: number
  occurredAtIso: string
}

/** mock 在库批次行（库龄分析取数：批次 = 上架日期） */
export interface ReportStockBatchRecord {
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  /** 上架日期（YYYY-MM-DD） */
  batchNo: string
  qtyTotal: number
}

export interface MockReportDataset {
  txs: ReportTxRecord[]
  batches: ReportStockBatchRecord[]
}

interface TxSeed {
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  type: string
  docType: string | null
  deltaTotal: number
  dayOffset: number
}

/**
 * 演示流水著录（日偏移相对锚点日，时刻取 UTC 正午避开窗口边界歧义）：
 * - G1 正品（5PAE001/SKU01/自营仓）：锚点前 40 天上架 20 件为期初来源，
 *   窗内入库 10 / 退件 3 / 移库 −4（转次品）/ 出库 −6 / 调整 −1 / 盘亏 −2；
 * - G2 次品（同产品次品行）：退件上架 5 / 移库转入 +4 / 处置 −2；
 * - G3 脏账行（5PAE002/J10-001）：无源出库 −5 → 期末为负（anomaly 演示）；
 * - G4 欧洲仓（5PAE001/SKU02-BIG）：入库 8 / 出库 −3。
 */
const TX_SEEDS: TxSeed[] = [
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'PUTAWAY_IN',
    docType: null,
    deltaTotal: 20,
    dayOffset: -40,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'PUTAWAY_IN',
    docType: null,
    deltaTotal: 10,
    dayOffset: -10,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'PUTAWAY_IN',
    docType: 'RETURN',
    deltaTotal: 3,
    dayOffset: -9,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'TRANSFER_OUT',
    docType: null,
    deltaTotal: -4,
    dayOffset: -8,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'DEDUCT_OUT',
    docType: null,
    deltaTotal: -6,
    dayOffset: -7,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'ADJUST',
    docType: null,
    deltaTotal: -1,
    dayOffset: -6,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    type: 'STOCKTAKE_LOSS',
    docType: null,
    deltaTotal: -2,
    dayOffset: -5,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'DEFECTIVE',
    type: 'DEFECTIVE_IN',
    docType: 'RETURN',
    deltaTotal: 5,
    dayOffset: -9,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'DEFECTIVE',
    type: 'TRANSFER_IN',
    docType: null,
    deltaTotal: 4,
    dayOffset: -8,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'DEFECTIVE',
    type: 'DEFECTIVE_DISPOSE',
    docType: null,
    deltaTotal: -2,
    dayOffset: -4,
  },
  {
    customerId: 12,
    warehouseId: 21,
    productId: 33,
    quality: 'POSITIVE',
    type: 'DEDUCT_OUT',
    docType: null,
    deltaTotal: -5,
    dayOffset: -3,
  },
  {
    customerId: 11,
    warehouseId: 22,
    productId: 32,
    quality: 'POSITIVE',
    type: 'PUTAWAY_IN',
    docType: null,
    deltaTotal: 8,
    dayOffset: -12,
  },
  {
    customerId: 11,
    warehouseId: 22,
    productId: 32,
    quality: 'POSITIVE',
    type: 'DEDUCT_OUT',
    docType: null,
    deltaTotal: -3,
    dayOffset: -2,
  },
]

interface BatchSeed {
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  dayOffset: number
  qtyTotal: number
}

/**
 * 演示批次著录（与期间统计期末勾稽：正品 12+8=20、次品 3+4=7、欧洲仓 5）：
 * 库龄段以锚点日计——10 天前批次落 0~30 段、40 天前落 31~60 段、100 天
 * 前落 91~180 段。
 */
const BATCH_SEEDS: BatchSeed[] = [
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    dayOffset: -10,
    qtyTotal: 12,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'POSITIVE',
    dayOffset: -40,
    qtyTotal: 8,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'DEFECTIVE',
    dayOffset: -10,
    qtyTotal: 3,
  },
  {
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    quality: 'DEFECTIVE',
    dayOffset: -40,
    qtyTotal: 4,
  },
  {
    customerId: 11,
    warehouseId: 22,
    productId: 32,
    quality: 'POSITIVE',
    dayOffset: -100,
    qtyTotal: 5,
  },
]

const DAY_MS = 24 * 60 * 60 * 1000

/** 锚点日（UTC 日期串）+ 日偏移 → 日期串（YYYY-MM-DD） */
function dateAtOffset(anchorDate: string, dayOffset: number): string {
  const base = new Date(`${anchorDate}T00:00:00.000Z`)
  return new Date(base.getTime() + dayOffset * DAY_MS).toISOString().slice(0, 10)
}

/** 以锚点时刻构建报表演示数据集（流水时刻 = 偏移日 UTC 正午） */
export function buildMockReportDataset(now: Date = new Date()): MockReportDataset {
  const anchorDate = now.toISOString().slice(0, 10)
  const txs: ReportTxRecord[] = TX_SEEDS.map((seed, index) => ({
    id: index + 1,
    customerId: seed.customerId,
    warehouseId: seed.warehouseId,
    productId: seed.productId,
    quality: seed.quality,
    type: seed.type,
    docType: seed.docType,
    deltaTotal: seed.deltaTotal,
    occurredAtIso: `${dateAtOffset(anchorDate, seed.dayOffset)}T12:00:00.000Z`,
  }))
  const batches: ReportStockBatchRecord[] = BATCH_SEEDS.map((seed) => ({
    customerId: seed.customerId,
    warehouseId: seed.warehouseId,
    productId: seed.productId,
    quality: seed.quality,
    batchNo: dateAtOffset(anchorDate, seed.dayOffset),
    qtyTotal: seed.qtyTotal,
  }))
  return { txs, batches }
}

// ---------------------------------------------------------------------------
// 期间统计本地规则（与 InventoryReportService.periodAnalysis 逐项同语义）
// ---------------------------------------------------------------------------

export interface PeriodAnalysisLocalFilter {
  customerId?: number
  warehouseId?: number
  productId?: number
  /** 窗口下界（含），ISO date-time */
  fromIso: string
  /** 窗口上界（含），ISO date-time */
  toIso: string
}

export interface PeriodAnalysisLocalResult {
  ok: boolean
  /** 失败时为后端同源错误码（页面以 [code] message 呈现） */
  code?: string
  message?: string
  value?: PeriodAnalysisDto
}

type FlowCategory =
  'INBOUND' | 'RETURN' | 'TRANSFER' | 'OUTBOUND' | 'ADJUST' | 'STOCKTAKE' | 'DISPOSAL' | 'NONE'

const FLOW_ORDER: FlowCategory[] = [
  'INBOUND',
  'RETURN',
  'TRANSFER',
  'OUTBOUND',
  'ADJUST',
  'STOCKTAKE',
  'DISPOSAL',
]

function flowCategoryOf(tx: ReportTxRecord): FlowCategory {
  switch (tx.type) {
    case 'PUTAWAY_IN':
    case 'DEFECTIVE_IN':
      return tx.docType === 'RETURN' ? 'RETURN' : 'INBOUND'
    case 'TRANSFER_IN':
    case 'TRANSFER_OUT':
      return 'TRANSFER'
    case 'DEDUCT_OUT':
      return 'OUTBOUND'
    case 'ADJUST':
      return 'ADJUST'
    case 'STOCKTAKE_GAIN':
    case 'STOCKTAKE_LOSS':
      return 'STOCKTAKE'
    case 'DEFECTIVE_DESTROY':
    case 'DEFECTIVE_DISPOSE':
      return 'DISPOSAL'
    default:
      return 'NONE'
  }
}

function compareGroupKey(
  a: { customerId: number; warehouseId: number; productId: number; quality: ReportQuality },
  b: { customerId: number; warehouseId: number; productId: number; quality: ReportQuality },
): number {
  if (a.customerId !== b.customerId) return a.customerId - b.customerId
  if (a.warehouseId !== b.warehouseId) return a.warehouseId - b.warehouseId
  if (a.productId !== b.productId) return a.productId - b.productId
  if (a.quality === b.quality) return 0
  return a.quality === 'POSITIVE' ? -1 : 1
}

export function periodAnalysisLocal(
  txs: ReportTxRecord[],
  filter: PeriodAnalysisLocalFilter,
): PeriodAnalysisLocalResult {
  const { fromIso, toIso } = filter
  if (!fromIso || !toIso || toIso < fromIso) {
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '统计窗口非法：from / to 必填且 to 不得早于 from',
    }
  }
  interface Acc {
    opening: number
    flows: number[]
  }
  const groups = new Map<
    string,
    {
      key: { customerId: number; warehouseId: number; productId: number; quality: ReportQuality }
      acc: Acc
    }
  >()
  for (const tx of txs) {
    if (filter.customerId !== undefined && tx.customerId !== filter.customerId) continue
    if (filter.warehouseId !== undefined && tx.warehouseId !== filter.warehouseId) continue
    if (filter.productId !== undefined && tx.productId !== filter.productId) continue
    // 窗口上界之外的流水整行不入统计（与后端取数口径一致：查至 to 为止）
    if (tx.occurredAtIso > toIso) continue
    const key = {
      customerId: tx.customerId,
      warehouseId: tx.warehouseId,
      productId: tx.productId,
      quality: tx.quality,
    }
    const groupKey = `${key.customerId}|${key.warehouseId}|${key.productId}|${key.quality}`
    let group = groups.get(groupKey)
    if (!group) {
      group = { key, acc: { opening: 0, flows: FLOW_ORDER.map(() => 0) } }
      groups.set(groupKey, group)
    }
    if (tx.occurredAtIso < fromIso) {
      group.acc.opening += tx.deltaTotal
    } else {
      const category = flowCategoryOf(tx)
      if (category !== 'NONE') {
        group.acc.flows[FLOW_ORDER.indexOf(category)] += tx.deltaTotal
      }
    }
  }
  const rows: PeriodRowDto[] = []
  for (const { key, acc } of [...groups.values()].sort((a, b) => compareGroupKey(a.key, b.key))) {
    const closing = acc.opening + acc.flows.reduce((sum, v) => sum + v, 0)
    const active = acc.opening !== 0 || closing !== 0 || acc.flows.some((v) => v !== 0)
    if (!active) continue
    const reasons: string[] = []
    if (acc.opening < 0) reasons.push(`期初库存为负（${acc.opening}）`)
    if (closing < 0) reasons.push(`期末库存为负（${closing}）`)
    rows.push({
      ...key,
      openingQty: acc.opening,
      inboundQty: acc.flows[0]!,
      returnQty: acc.flows[1]!,
      transferQty: acc.flows[2]!,
      outboundQty: acc.flows[3]!,
      adjustQty: acc.flows[4]!,
      stocktakeQty: acc.flows[5]!,
      disposalQty: acc.flows[6]!,
      closingQty: closing,
      anomaly: reasons.length > 0,
      anomalyReasons: reasons,
    })
  }
  const totals: PeriodTotalsDto = {
    openingQty: rows.reduce((s, r) => s + r.openingQty, 0),
    inboundQty: rows.reduce((s, r) => s + r.inboundQty, 0),
    returnQty: rows.reduce((s, r) => s + r.returnQty, 0),
    transferQty: rows.reduce((s, r) => s + r.transferQty, 0),
    outboundQty: rows.reduce((s, r) => s + r.outboundQty, 0),
    adjustQty: rows.reduce((s, r) => s + r.adjustQty, 0),
    stocktakeQty: rows.reduce((s, r) => s + r.stocktakeQty, 0),
    disposalQty: rows.reduce((s, r) => s + r.disposalQty, 0),
    closingQty: rows.reduce((s, r) => s + r.closingQty, 0),
  }
  return {
    ok: true,
    value: {
      rows,
      totals,
      anomalies: rows.filter((r) => r.anomaly),
      from: fromIso,
      to: toIso,
    },
  }
}

// ---------------------------------------------------------------------------
// 库龄分析本地规则（与 InventoryReportService.ageAnalysis 逐项同语义）
// ---------------------------------------------------------------------------

export interface AgeAnalysisLocalFilter {
  customerId?: number
  warehouseId?: number
  productId?: number
  /** 统计日期（YYYY-MM-DD） */
  asOf: string
}

/** HALF_UP 舍入（符号感知，与后端 BigDecimal.setScale(HALF_UP) 同口径） */
function roundHalfUp(value: number, scale: number): number {
  const factor = 10 ** scale
  const rounded = Math.round((Math.abs(value) + Number.EPSILON) * factor) / factor
  return value < 0 ? -rounded : rounded
}

function ageBucketIndex(ageDays: number): number {
  if (ageDays <= 30) return 0
  if (ageDays <= 60) return 1
  if (ageDays <= 90) return 2
  if (ageDays <= 180) return 3
  return 4
}

/** 两日期（YYYY-MM-DD）相差天数（to − from，UTC 口径） */
function daysBetween(fromDate: string, toDate: string): number {
  const from = new Date(`${fromDate}T00:00:00.000Z`).getTime()
  const to = new Date(`${toDate}T00:00:00.000Z`).getTime()
  return Math.round((to - from) / DAY_MS)
}

function weightedAverageAge(qtyAgeSum: number, totalQty: number): number {
  if (totalQty <= 0) return 0
  return roundHalfUp(qtyAgeSum / totalQty, 2)
}

export function ageAnalysisLocal(
  batches: ReportStockBatchRecord[],
  products: ReportProductMeasure[],
  filter: AgeAnalysisLocalFilter,
): AgeAnalysisDto {
  const productById = new Map(products.map((p) => [p.id, p]))
  interface Acc {
    buckets: number[]
    totalQty: number
    qtyAgeSum: number
    weightKg: number
    volumeCbm: number
    declared: number
  }
  const groups = new Map<
    string,
    {
      key: { customerId: number; warehouseId: number; productId: number; quality: ReportQuality }
      acc: Acc
    }
  >()
  for (const row of batches) {
    if (filter.customerId !== undefined && row.customerId !== filter.customerId) continue
    if (filter.warehouseId !== undefined && row.warehouseId !== filter.warehouseId) continue
    if (filter.productId !== undefined && row.productId !== filter.productId) continue
    // asOf 之后的未来批次行不入统计（与仓租日结同口径跳过）
    if (row.batchNo > filter.asOf) continue
    const age = daysBetween(row.batchNo, filter.asOf) + 1
    const key = {
      customerId: row.customerId,
      warehouseId: row.warehouseId,
      productId: row.productId,
      quality: row.quality,
    }
    const groupKey = `${key.customerId}|${key.warehouseId}|${key.productId}|${key.quality}`
    let group = groups.get(groupKey)
    if (!group) {
      group = {
        key,
        acc: {
          buckets: [0, 0, 0, 0, 0],
          totalQty: 0,
          qtyAgeSum: 0,
          weightKg: 0,
          volumeCbm: 0,
          declared: 0,
        },
      }
      groups.set(groupKey, group)
    }
    const acc = group.acc
    acc.buckets[ageBucketIndex(age)] += row.qtyTotal
    acc.totalQty += row.qtyTotal
    acc.qtyAgeSum += row.qtyTotal * age
    const product = productById.get(row.productId)
    if (product) {
      acc.weightKg += product.weightKg * row.qtyTotal
      acc.volumeCbm +=
        ((product.lengthCm * product.widthCm * product.heightCm) / 1_000_000) * row.qtyTotal
      acc.declared += product.declaredPrice * row.qtyTotal
    }
  }
  const rows: AgeRowDto[] = []
  let totalQtyAgeSum = 0
  for (const { key, acc } of [...groups.values()].sort((a, b) => compareGroupKey(a.key, b.key))) {
    totalQtyAgeSum += acc.qtyAgeSum
    const reasons: string[] = []
    if (acc.buckets.some((v) => v < 0)) reasons.push('库龄段件数为负')
    if (acc.totalQty < 0) reasons.push(`在库件数为负（${acc.totalQty}）`)
    rows.push({
      ...key,
      bucket0To30: acc.buckets[0]!,
      bucket31To60: acc.buckets[1]!,
      bucket61To90: acc.buckets[2]!,
      bucket91To180: acc.buckets[3]!,
      bucketOver180: acc.buckets[4]!,
      totalQty: acc.totalQty,
      totalWeightKg: roundHalfUp(acc.weightKg, 4),
      totalVolumeCbm: roundHalfUp(acc.volumeCbm, 6),
      totalDeclaredAmount: roundHalfUp(acc.declared, 4),
      averageAgeDays: weightedAverageAge(acc.qtyAgeSum, acc.totalQty),
      anomaly: reasons.length > 0,
      anomalyReasons: reasons,
    })
  }
  const totals: AgeTotalsDto = {
    bucket0To30: rows.reduce((s, r) => s + r.bucket0To30, 0),
    bucket31To60: rows.reduce((s, r) => s + r.bucket31To60, 0),
    bucket61To90: rows.reduce((s, r) => s + r.bucket61To90, 0),
    bucket91To180: rows.reduce((s, r) => s + r.bucket91To180, 0),
    bucketOver180: rows.reduce((s, r) => s + r.bucketOver180, 0),
    totalQty: rows.reduce((s, r) => s + r.totalQty, 0),
    totalWeightKg: roundHalfUp(
      rows.reduce((s, r) => s + r.totalWeightKg, 0),
      4,
    ),
    totalVolumeCbm: roundHalfUp(
      rows.reduce((s, r) => s + r.totalVolumeCbm, 0),
      6,
    ),
    totalDeclaredAmount: roundHalfUp(
      rows.reduce((s, r) => s + r.totalDeclaredAmount, 0),
      4,
    ),
    averageAgeDays: weightedAverageAge(
      totalQtyAgeSum,
      rows.reduce((s, r) => s + r.totalQty, 0),
    ),
  }
  return { rows, totals, asOf: filter.asOf }
}
