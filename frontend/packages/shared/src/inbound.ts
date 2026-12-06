/**
 * 入库链数据契约与口径 —— 第 3 波（入库链 7 页 + 认领/销毁呈现）。
 * 口径一律收在本模块，页面只呈现、不散写（README-前端进度 既有约定）。
 *
 * 口径来源（后端 WP-04/WP-09 已落口径，backend/README-后端进度.md §8/§13）：
 * - 少收 → 差异记录 + 补收队列（仓库待办与 OMS 客户双端可见、同源）；按实收计费；
 *   补收达预报量关闭差异（TOPUP_RECEIVED），客户亦可确认少收结案。
 * - 超收双闸：仓库设置开关（默认关）+ 收货员二次确认，缺一不可。
 * - 部分上架不生成费用单：费用单于「全部上架完成」时按整单数量生成（规格 §5.1）；
 *   前置计费名单客户例外——费用单于「收货完成」时按实收数量生成（同生成器、幂等）。
 * - 在途量 = Σ(预报 − 实收) + Σ(实收 − 已上架)。
 * - 新品维护门：首入仓产品未做新品维护 → 收货拦截，单据停在已提交并显式提示（不静默卡单）。
 * - 到仓扫描双通道（扫码枪/手工录入同一匹配）：跟踪号 → 入库单号 → 箱唛 → 退件跟踪号；
 *   全部未命中 → 可生成认领单（canCreateClaim）。
 * - 认领单：失效日期 = 建单日（仓库时区日历日）+ 30 天，单字段存储、三端同显
 *   （后端已修复领星 WMS/OMS ±1 天漂移）；到期 → EXPIRED + 包裹移异常区
 *   （系统虚拟库位兜底，落点永不为空）+ 客户可见；已认领/已转单不再到期；认领本身不收费。
 * - 销毁（规格 §10.2 #10 / WP-04）：申请须二次确认（缺失 → DESTRUCTION_APPROVAL_REQUIRED），
 *   生成待审批审计；审批通过后与库存流水同事务执行；审计呈现落点/数量/操作人/审批人/时间。
 *   领星「一键销毁无确认无审批无留痕」为实测缺陷，不复刻。
 * - 转运（批次 D 缺陷修正）：多箱少收后不得关单——未收齐前关单入口硬拦截。
 * - 退件（复核 F3）：退件到仓状态定于收货登记时点。
 */

import { MOCK_PRODUCTS, type ProductRecord } from './masterdata'
import { isExpiredOnWarehouseDate } from './time'

// ---------------------------------------------------------------------------
// 入库单
// ---------------------------------------------------------------------------

export interface InboundLine {
  sku: string
  forecastQty: number
  receivedQty: number
  putawayQty: number
}

export interface InboundOrderRecord {
  code: string
  customerCode: string
  warehouseCode: string
  trackingNo: string
  boxMark: string
  expectedArrivalDate: string
  /** inboundOrderMachine 状态码 */
  status: string
  lines: InboundLine[]
  createdAtIso: string
  /** 前置计费名单命中快照（名单口径以后端计费设置为准，规格 §7 / WP-09 采纳口径） */
  preCharge: boolean
}

export const MOCK_INBOUND_ORDERS: InboundOrderRecord[] = [
  {
    code: 'IB2612060001',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-TRK-001',
    boxMark: 'MUSEBOX-001',
    expectedArrivalDate: '2026-12-07',
    status: 'submitted',
    lines: [{ sku: 'MUSETESTSKU03-LONG', forecastQty: 10, receivedQty: 0, putawayQty: 0 }],
    createdAtIso: '2026-12-05T02:00:00Z',
    preCharge: false,
  },
  {
    code: 'IB2612060002',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-TRK-002',
    boxMark: 'MUSEBOX-002',
    expectedArrivalDate: '2026-12-06',
    status: 'receiving',
    lines: [
      { sku: 'MUSETESTSKU01', forecastQty: 10, receivedQty: 7, putawayQty: 0 },
      { sku: 'MUSETESTSKU02-BIG', forecastQty: 2, receivedQty: 2, putawayQty: 0 },
    ],
    createdAtIso: '2026-12-04T02:00:00Z',
    preCharge: false,
  },
  {
    code: 'IB2612060003',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-TRK-003',
    boxMark: 'MUSEBOX-003',
    expectedArrivalDate: '2026-12-05',
    status: 'putaway_in_progress',
    lines: [{ sku: 'MUSETESTSKU01', forecastQty: 12, receivedQty: 12, putawayQty: 5 }],
    createdAtIso: '2026-12-03T02:00:00Z',
    preCharge: false,
  },
  {
    code: 'IB2612060004',
    customerCode: '5PAE002',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-TRK-004',
    boxMark: 'MUSEBOX-004',
    expectedArrivalDate: '2026-12-05',
    status: 'received',
    lines: [{ sku: 'MUSE-J10-001', forecastQty: 10, receivedQty: 10, putawayQty: 0 }],
    createdAtIso: '2026-12-03T02:00:00Z',
    preCharge: true,
  },
  {
    code: 'IB2612060005',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-TRK-005',
    boxMark: 'MUSEBOX-005',
    expectedArrivalDate: '2026-12-04',
    status: 'completed',
    lines: [{ sku: 'MUSETESTSKU01', forecastQty: 5, receivedQty: 5, putawayQty: 5 }],
    createdAtIso: '2026-12-02T02:00:00Z',
    preCharge: false,
  },
]

export function orderForecastQty(order: InboundOrderRecord): number {
  return order.lines.reduce((s, l) => s + l.forecastQty, 0)
}

export function orderReceivedQty(order: InboundOrderRecord): number {
  return order.lines.reduce((s, l) => s + l.receivedQty, 0)
}

export function orderPutawayQty(order: InboundOrderRecord): number {
  return order.lines.reduce((s, l) => s + l.putawayQty, 0)
}

/** 在途量 = Σ(预报 − 实收) + Σ(实收 − 已上架)（WP-04 口径） */
export function orderInTransitQty(order: InboundOrderRecord): number {
  return order.lines.reduce(
    (s, l) => s + (l.forecastQty - l.receivedQty) + (l.receivedQty - l.putawayQty),
    0,
  )
}

// ---------------------------------------------------------------------------
// 费用单生成口径（部分上架不生成 / 前置计费）
// ---------------------------------------------------------------------------

export interface FeeDocState {
  generated: boolean
  /** 生成触发点：收货完成（前置计费）/ 上架完成（常规） */
  trigger: '收货完成' | '上架完成' | null
  note: string
}

export function feeDocState(order: InboundOrderRecord): FeeDocState {
  if (order.preCharge) {
    const received = orderReceivedQty(order) > 0 && order.status !== 'submitted'
    return received ||
      order.status === 'received' ||
      order.status === 'putaway_in_progress' ||
      order.status === 'completed'
      ? {
          generated: true,
          trigger: '收货完成',
          note: '前置计费客户：入库费用单已于收货完成时按实收数量生成（规格 §7 前置计费口径，WP-09 采纳）',
        }
      : {
          generated: false,
          trigger: '收货完成',
          note: '前置计费客户：费用单将于收货完成时按实收数量生成',
        }
  }
  const fullyPutaway =
    orderPutawayQty(order) >= orderReceivedQty(order) && orderReceivedQty(order) > 0
  if (fullyPutaway || order.status === 'completed') {
    return {
      generated: true,
      trigger: '上架完成',
      note: '费用单已于全部上架完成时按整单数量生成（规格 §5.1）',
    }
  }
  if (orderReceivedQty(order) > 0 && orderPutawayQty(order) > 0) {
    return {
      generated: false,
      trigger: '上架完成',
      note: '部分上架不生成费用单：费用单于全部上架完成时按整单数量生成（规格 §5.1）',
    }
  }
  return {
    generated: false,
    trigger: '上架完成',
    note: '费用单将于全部上架完成时按整单数量生成（规格 §5.1）',
  }
}

// ---------------------------------------------------------------------------
// 收货：新品维护门 / 少收差异 / 超收双闸
// ---------------------------------------------------------------------------

/** 新品维护门：返回未维护（isNewPending）而被拦截收货的 SKU 列表 */
export function receivingBlockers(
  order: InboundOrderRecord,
  products: ProductRecord[] = MOCK_PRODUCTS,
): string[] {
  return order.lines
    .map((l) => l.sku)
    .filter((sku) => {
      const p = products.find((x) => x.sku === sku && x.customerCode === order.customerCode)
      return p?.isNewPending === true
    })
}

export type DiscrepancyStatus =
  'pending_topup' | 'closed_topup' | 'closed_customer' | 'overage_pending'

export interface DiscrepancyRecord {
  id: string
  inboundOrderCode: string
  customerCode: string
  sku: string
  kind: 'shortage' | 'overage'
  forecastQty: number
  receivedQty: number
  diffQty: number
  /** 补收队列：少收差异同源生成，WMS 待办与 OMS 客户双端可见 */
  status: DiscrepancyStatus
  closeReason: string | null
}

export const MOCK_DISCREPANCIES: DiscrepancyRecord[] = [
  {
    id: 'DISC-261206-001',
    inboundOrderCode: 'IB2612060002',
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU01',
    kind: 'shortage',
    forecastQty: 10,
    receivedQty: 7,
    diffQty: 3,
    status: 'pending_topup',
    closeReason: null,
  },
]

export interface ReceivingResult {
  ok: boolean
  errors: string[]
  order: InboundOrderRecord
  discrepancies: DiscrepancyRecord[]
}

/**
 * 提交收货（纯函数）：实收/预报预填后录入。
 * - 新品未维护 → 整体拦截（errors 含 SKU），单据状态不变。
 * - 少收 → 生成差异记录并进入补收队列（双端可见）。
 * - 超收 → 须仓库开关开启且二次确认，否则拦截；双闸放行后生成 OVERAGE 差异记录入队
 *   （异常标记 + 队列落点，与后端 InboundService 口径对齐，QA 第 14 轮 S3-2）。
 */
export function submitReceiving(
  order: InboundOrderRecord,
  inputs: Record<string, number>,
  opts: { overageAllowed: boolean; secondConfirmed: boolean },
  products: ProductRecord[] = MOCK_PRODUCTS,
): ReceivingResult {
  const blockers = receivingBlockers(order, products)
  if (blockers.length) {
    return {
      ok: false,
      errors: blockers.map(
        (sku) => `${sku} 首入仓未做新品维护，收货拦截：请先在新品维护页录入实测尺寸/重量`,
      ),
      order,
      discrepancies: [],
    }
  }
  const errors: string[] = []
  for (const line of order.lines) {
    const qty = inputs[line.sku] ?? line.receivedQty
    if (qty > line.forecastQty) {
      if (!opts.overageAllowed) {
        errors.push(
          `${line.sku} 超收 ${qty - line.forecastQty} 件：仓库超收开关未开启（默认关），超收拦截`,
        )
      } else if (!opts.secondConfirmed) {
        errors.push(`${line.sku} 超收须收货员二次确认（超收双闸：开关 + 二次确认）`)
      }
    }
    if (qty < 0) errors.push(`${line.sku} 实收数量不得为负`)
  }
  if (errors.length) return { ok: false, errors, order, discrepancies: [] }

  const discrepancies: DiscrepancyRecord[] = []
  const lines = order.lines.map((line) => {
    const qty = inputs[line.sku] ?? line.receivedQty
    if (qty < line.forecastQty) {
      discrepancies.push({
        id: `DISC-${order.code}-${line.sku}`,
        inboundOrderCode: order.code,
        customerCode: order.customerCode,
        sku: line.sku,
        kind: 'shortage',
        forecastQty: line.forecastQty,
        receivedQty: qty,
        diffQty: line.forecastQty - qty,
        status: 'pending_topup',
        closeReason: null,
      })
    }
    if (qty > line.forecastQty) {
      // 超收经双闸放行 → OVERAGE 差异记录入队（后端 InboundService 同口径，QA 第 14 轮 S3-2）
      discrepancies.push({
        id: `DISC-${order.code}-${line.sku}`,
        inboundOrderCode: order.code,
        customerCode: order.customerCode,
        sku: line.sku,
        kind: 'overage',
        forecastQty: line.forecastQty,
        receivedQty: qty,
        diffQty: qty - line.forecastQty,
        status: 'overage_pending',
        closeReason: null,
      })
    }
    return { ...line, receivedQty: qty }
  })
  const allReceived = lines.every((l) => l.receivedQty >= 0)
  const next: InboundOrderRecord = {
    ...order,
    lines,
    status: allReceived ? 'received' : order.status,
  }
  return { ok: true, errors: [], order: next, discrepancies }
}

/** 补收：累计补收达预报量 → 差异关闭（TOPUP_RECEIVED） */
export function applyTopUp(disc: DiscrepancyRecord, topUpQty: number): DiscrepancyRecord {
  const received = disc.receivedQty + topUpQty
  if (received >= disc.forecastQty) {
    return {
      ...disc,
      receivedQty: disc.forecastQty,
      diffQty: 0,
      status: 'closed_topup',
      closeReason: 'TOPUP_RECEIVED（补收达预报量）',
    }
  }
  return { ...disc, receivedQty: received, diffQty: disc.forecastQty - received }
}

/** 客户确认少收结案（OMS 侧确认入口，与 WMS 补收队列同源） */
export function confirmShortageByCustomer(disc: DiscrepancyRecord): DiscrepancyRecord {
  return { ...disc, status: 'closed_customer', closeReason: '客户确认少收结案' }
}

/** 客户确认超收结案（OMS 侧确认入口，OVERAGE 记录的出清路径） */
export function confirmOverageByCustomer(disc: DiscrepancyRecord): DiscrepancyRecord {
  return { ...disc, status: 'closed_customer', closeReason: '客户确认超收结案' }
}

// ---------------------------------------------------------------------------
// 上架
// ---------------------------------------------------------------------------

export interface PutawayLine {
  sku: string
  /** 待上架量 = 实收 − 已上架 */
  qty: number
  putawayQty: number
  locationCode: string
}

export interface PutawayOrderRecord {
  code: string
  inboundOrderCode: string
  warehouseCode: string
  status: 'pending' | 'in_progress' | 'done'
  lines: PutawayLine[]
}

export const MOCK_PUTAWAY_ORDERS: PutawayOrderRecord[] = [
  {
    code: 'PO2612060001',
    inboundOrderCode: 'IB2612060003',
    warehouseCode: 'MUSEZIYING',
    status: 'in_progress',
    lines: [{ sku: 'MUSETESTSKU01', qty: 12, putawayQty: 5, locationCode: 'MUSEKW01' }],
  },
  {
    code: 'PO2612060002',
    inboundOrderCode: 'IB2612060005',
    warehouseCode: 'MUSEZIYING',
    status: 'done',
    lines: [{ sku: 'MUSETESTSKU01', qty: 5, putawayQty: 5, locationCode: 'MUSEKW01' }],
  },
]

export function putawayProgress(po: PutawayOrderRecord): {
  total: number
  done: number
  complete: boolean
} {
  const total = po.lines.reduce((s, l) => s + l.qty, 0)
  const done = po.lines.reduce((s, l) => s + l.putawayQty, 0)
  return { total, done, complete: total > 0 && done >= total }
}

/** 库位现有库存（演示种子，与库存查询同源） */
export const MOCK_LOCATION_STOCK: Array<{ locationCode: string; sku: string; qty: number }> = [
  { locationCode: 'MUSEKW01', sku: 'MUSETESTSKU01', qty: 7 },
  { locationCode: 'MUSEKW01', sku: 'MUSETESTSKU02-BIG', qty: 2 },
  { locationCode: 'MUSEKW02', sku: 'MUSETESTSKU01', qty: 1 },
]

/** 混放判定：目标库位已存放其他 SKU → 须混放确认弹窗 */
export function mixedSkusAtLocation(locationCode: string, sku: string): string[] {
  return MOCK_LOCATION_STOCK.filter((r) => r.locationCode === locationCode && r.sku !== sku).map(
    (r) => r.sku,
  )
}

// ---------------------------------------------------------------------------
// 到仓扫描匹配（双通道同规则）
// ---------------------------------------------------------------------------

export interface ArrivalMatch {
  kind: 'inbound' | 'return' | 'transshipment' | 'none'
  refCode: string | null
  /** 全部未命中 → 可生成认领单（无预报包裹认领入口，一期做识别与提示） */
  canCreateClaim: boolean
}

export function matchArrivalScan(
  code: string,
  data: {
    orders?: InboundOrderRecord[]
    returns?: ReturnRecord[]
    transshipments?: TransshipmentRecord[]
  } = {},
): ArrivalMatch {
  const orders = data.orders ?? MOCK_INBOUND_ORDERS
  const returns = data.returns ?? MOCK_RETURNS
  const transshipments = data.transshipments ?? MOCK_TRANSSHIPMENTS
  const key = code.trim()
  if (!key) return { kind: 'none', refCode: null, canCreateClaim: false }
  // 匹配顺序：跟踪号 → 入库单号 → 箱唛 → 退件跟踪号（WP-04 修复领星跟踪号未命中）
  const byTracking = orders.find((o) => o.trackingNo === key)
  if (byTracking) return { kind: 'inbound', refCode: byTracking.code, canCreateClaim: false }
  const byCode = orders.find((o) => o.code === key)
  if (byCode) return { kind: 'inbound', refCode: byCode.code, canCreateClaim: false }
  const byBox = orders.find((o) => o.boxMark === key)
  if (byBox) return { kind: 'inbound', refCode: byBox.code, canCreateClaim: false }
  const byReturn = returns.find((r) => r.trackingNo === key)
  if (byReturn) return { kind: 'return', refCode: byReturn.code, canCreateClaim: false }
  const byTrans = transshipments.find((t) => t.trackingNo === key)
  if (byTrans) return { kind: 'transshipment', refCode: byTrans.code, canCreateClaim: false }
  return { kind: 'none', refCode: null, canCreateClaim: true }
}

// ---------------------------------------------------------------------------
// 认领单（失效日期单字段 / +30 天 / 到期落点）
// ---------------------------------------------------------------------------

export interface ClaimRecord {
  code: string
  trackingNo: string
  opType: '直接创建' | '拆包清点'
  customerCode: string | null
  /** 失效日期：单字段（YYYY-MM-DD，仓库时区日历日），三端同显不双标 */
  expiryDate: string
  stagingLocationCode: string
  status: 'pending' | 'claimed' | 'converted'
  createdDate: string
  remark: string
  imageCount: number
  warehouseCode: string
}

export const MOCK_CLAIMS: ClaimRecord[] = [
  {
    code: 'IC2612010RS',
    trackingNo: 'MUSETEST-CLAIM-S1',
    opType: '直接创建',
    customerCode: '5PAE001',
    expiryDate: '2026-12-30',
    stagingLocationCode: 'MUSEKW01',
    status: 'pending',
    createdDate: '2026-11-30',
    remark: '无预报包裹，待认领留置',
    imageCount: 2,
    warehouseCode: 'MUSEZIYING',
  },
  {
    code: 'IC2612050AB',
    trackingNo: 'MUSETEST-CLAIM-S2',
    opType: '拆包清点',
    customerCode: '5PAE001',
    expiryDate: '2027-01-04',
    stagingLocationCode: 'MUSEKW01',
    status: 'claimed',
    createdDate: '2026-12-05',
    remark: '已认领转入库单',
    imageCount: 0,
    warehouseCode: 'MUSEZIYING',
  },
]

/** 失效日期 = 建单日（仓库时区日历日 YYYY-MM-DD）+ 30 天，纯日期运算、三端一致 */
export function claimExpiryFrom(createdDate: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(createdDate)
  if (!m) throw new Error(`建单日格式须为 YYYY-MM-DD: ${createdDate}`)
  const d = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3])))
  d.setUTCDate(d.getUTCDate() + 30)
  const y = d.getUTCFullYear()
  const mo = String(d.getUTCMonth() + 1).padStart(2, '0')
  const da = String(d.getUTCDate()).padStart(2, '0')
  return `${y}-${mo}-${da}`
}

/** 生效状态：已认领/已转单永不到期；待认领且仓库时区今日 > 失效日 → 已到期 */
export function claimEffectiveStatus(
  claim: ClaimRecord,
  nowIso: string,
  warehouseTimeZone: string,
): 'pending' | 'claimed' | 'converted' | 'expired' {
  if (claim.status !== 'pending') return claim.status
  return isExpiredOnWarehouseDate(claim.expiryDate, nowIso, warehouseTimeZone)
    ? 'expired'
    : 'pending'
}

/** 落点永不为空：到期件移异常区（系统虚拟库位兜底） */
export function claimLandingLocation(
  claim: ClaimRecord,
  effectiveStatus: ReturnType<typeof claimEffectiveStatus>,
): string {
  return effectiveStatus === 'expired' ? 'Virtual_Location（异常区）' : claim.stagingLocationCode
}

export function validateClaimInput(input: { trackingNo: string; imageCount: number }): string[] {
  const errors: string[] = []
  if (!input.trackingNo.trim()) errors.push('跟踪号必填')
  if (input.imageCount > 10) errors.push('图片最多 10 张')
  if (input.imageCount < 0) errors.push('图片数量不得为负')
  return errors
}

// ---------------------------------------------------------------------------
// 退件 / 转运
// ---------------------------------------------------------------------------

export interface ReturnLine {
  sku: string
  qty: number
  goodQty: number
  defectiveQty: number
  locationCode: string
}

export interface ReturnRecord {
  code: string
  trackingNo: string
  customerCode: string
  warehouseCode: string
  /** returnOrderMachine 状态码 */
  status: 'forecast' | 'received' | 'counted' | 'putaway' | 'disposed'
  lines: ReturnLine[]
  /** 到仓时点 = 收货登记时点（复核 F3 定案） */
  arrivedAtIso: string | null
}

export const MOCK_RETURNS: ReturnRecord[] = [
  {
    code: 'RT2612060001',
    trackingNo: 'MUSETEST-RTN-001',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    status: 'received',
    lines: [{ sku: 'MUSETESTSKU01', qty: 3, goodQty: 0, defectiveQty: 0, locationCode: '' }],
    arrivedAtIso: '2026-12-06T01:00:00Z',
  },
  {
    code: 'RT2612060002',
    trackingNo: 'MUSETEST-RTN-002',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    status: 'counted',
    lines: [
      { sku: 'MUSETESTSKU01', qty: 3, goodQty: 2, defectiveQty: 1, locationCode: 'MUSEKW01' },
    ],
    arrivedAtIso: '2026-12-05T01:00:00Z',
  },
]

export interface TransshipmentRecord {
  code: string
  trackingNo: string
  customerCode: string
  warehouseCode: string
  boxCount: number
  receivedBoxCount: number
  /** transshipmentMachine 状态码（部分收货进度由 receivedBoxCount 承载，状态不另造） */
  status: 'created' | 'received' | 'picked' | 'outbound' | 'completed'
}

export const MOCK_TRANSSHIPMENTS: TransshipmentRecord[] = [
  {
    code: 'TS2612060001',
    trackingNo: 'MUSETEST-TS-001',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    boxCount: 3,
    receivedBoxCount: 2,
    status: 'created',
  },
  {
    code: 'TS2612060002',
    trackingNo: 'MUSETEST-TS-002',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    boxCount: 1,
    receivedBoxCount: 1,
    status: 'received',
  },
]

/** 转运关单闸：未收齐全部箱 → 不得关单（批次 D 缺陷修正：少收后出库即关单、未收箱再无入口） */
export function transshipmentCloseBlock(ts: TransshipmentRecord): string | null {
  if (ts.receivedBoxCount < ts.boxCount) {
    return `已收 ${ts.receivedBoxCount}/${ts.boxCount} 箱，未收齐不得关单：未收箱保留收货入口`
  }
  return null
}

// ---------------------------------------------------------------------------
// 库存查询 / 客户产品库存
// ---------------------------------------------------------------------------

export interface StockRecord {
  customerCode: string
  sku: string
  warehouseCode: string
  availableQty: number
  lockedQty: number
  defectiveQty: number
  locationCode: string
}

export const MOCK_STOCK: StockRecord[] = [
  {
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU01',
    warehouseCode: 'MUSEZIYING',
    availableQty: 7,
    lockedQty: 0,
    defectiveQty: 1,
    locationCode: 'MUSEKW01',
  },
  {
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU02-BIG',
    warehouseCode: 'MUSEZIYING',
    availableQty: 2,
    lockedQty: 0,
    defectiveQty: 0,
    locationCode: 'MUSEKW01',
  },
  {
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU04-HEAVY',
    warehouseCode: 'MUSEZIYING',
    availableQty: 0,
    lockedQty: 0,
    defectiveQty: 0,
    locationCode: 'MUSEKW01',
  },
  {
    customerCode: '5PAE002',
    sku: 'MUSE-J10-001',
    warehouseCode: 'MUSEZIYING',
    availableQty: 10,
    lockedQty: 0,
    defectiveQty: 0,
    locationCode: 'MUSEKW01',
  },
]

export interface StockFlowRecord {
  id: string
  sku: string
  type: '上架' | '锁定' | '出库' | '销毁' | '调整'
  qtyDelta: number
  locationCode: string
  atIso: string
  operator: string
  refCode: string
}

export const MOCK_STOCK_FLOWS: StockFlowRecord[] = [
  {
    id: 'SF-001',
    sku: 'MUSETESTSKU01',
    type: '上架',
    qtyDelta: 5,
    locationCode: 'MUSEKW01',
    atIso: '2026-12-04T03:00:00Z',
    operator: '仓库操作员A',
    refCode: 'PO2612060002',
  },
  {
    id: 'SF-002',
    sku: 'MUSETESTSKU01',
    type: '上架',
    qtyDelta: 5,
    locationCode: 'MUSEKW01',
    atIso: '2026-12-06T02:00:00Z',
    operator: '仓库操作员A',
    refCode: 'PO2612060001',
  },
  {
    id: 'SF-003',
    sku: 'MUSETESTSKU01',
    type: '销毁',
    qtyDelta: -1,
    locationCode: 'MUSEKW02',
    atIso: '2026-12-05T04:00:00Z',
    operator: '仓库操作员A',
    refCode: 'DEST-261205-002',
  },
]

export interface CustomerStockRow extends StockRecord {
  productName: string
  inTransitQty: number
  totalQty: number
}

/** 客户产品库存行：总库存 = 可用 + 锁定（不含在途，在途单列） */
export function customerStockRows(
  customerCode: string,
  orders: InboundOrderRecord[] = MOCK_INBOUND_ORDERS,
  stock: StockRecord[] = MOCK_STOCK,
): CustomerStockRow[] {
  return stock
    .filter((s) => s.customerCode === customerCode)
    .map((s) => {
      const product = MOCK_PRODUCTS.find((p) => p.sku === s.sku && p.customerCode === customerCode)
      const inTransitQty = orders
        .filter((o) => o.customerCode === customerCode)
        .reduce((sum, o) => {
          const line = o.lines.find((l) => l.sku === s.sku)
          if (!line) return sum
          return sum + (line.forecastQty - line.receivedQty) + (line.receivedQty - line.putawayQty)
        }, 0)
      return {
        ...s,
        productName: product?.name ?? s.sku,
        inTransitQty,
        totalQty: s.availableQty + s.lockedQty,
      }
    })
}

/** OMS 产品选择器口径：只列可用库存 > 0 的产品（第 3 波 #23） */
export function omsSelectableStockProducts(customerCode: string): CustomerStockRow[] {
  return customerStockRows(customerCode).filter((r) => r.availableQty > 0)
}

/** OMS 新建入库单可选产品：已审核通过（驳回产品不得被入库单引用，TC-WP02-004） */
export function omsInboundSelectableProducts(customerCode: string): ProductRecord[] {
  return MOCK_PRODUCTS.filter((p) => p.customerCode === customerCode && p.status === '已审核')
}

// ---------------------------------------------------------------------------
// 销毁（二次确认 + 审批 + 留痕）
// ---------------------------------------------------------------------------

export interface DestroyRecord {
  code: string
  sku: string
  qty: number
  locationCode: string
  reason: string
  status: 'pending_approval' | 'executed' | 'rejected'
  requester: string
  approver: string | null
  requestedAtIso: string
  decidedAtIso: string | null
}

export const MOCK_DESTROY_REQUESTS: DestroyRecord[] = [
  {
    code: 'DEST-261206-001',
    sku: 'MUSETESTSKU01',
    qty: 1,
    locationCode: 'MUSEKW02',
    reason: '次品破损，无修复价值',
    status: 'pending_approval',
    requester: '仓库操作员A',
    approver: null,
    requestedAtIso: '2026-12-06T02:30:00Z',
    decidedAtIso: null,
  },
  {
    code: 'DEST-261205-002',
    sku: 'MUSETESTSKU01',
    qty: 1,
    locationCode: 'MUSEKW02',
    reason: '次品污染',
    status: 'executed',
    requester: '仓库操作员A',
    approver: '仓库主管B',
    requestedAtIso: '2026-12-05T03:30:00Z',
    decidedAtIso: '2026-12-05T04:00:00Z',
  },
]

/** 销毁提交闸：缺二次确认 → DESTRUCTION_APPROVAL_REQUIRED（WP-04 错误码口径） */
export function destroySubmitGate(input: { secondConfirmed: boolean }): string | null {
  return input.secondConfirmed
    ? null
    : 'DESTRUCTION_APPROVAL_REQUIRED：销毁申请须二次确认后提交审批'
}

/** 审批决定：通过 → 已执行（落点/数量/操作人/审批人/时间全留痕）；驳回 → 已驳回 */
export function destroyDecide(
  record: DestroyRecord,
  decision: 'approve' | 'reject',
  approver: string,
  nowIso: string,
): DestroyRecord {
  if (record.status !== 'pending_approval') return record
  return {
    ...record,
    status: decision === 'approve' ? 'executed' : 'rejected',
    approver,
    decidedAtIso: nowIso,
  }
}
