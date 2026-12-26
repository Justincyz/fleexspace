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

import type { DispositionStateDto } from './api'
import { MOCK_PRODUCTS, type ProductRecord } from './masterdata'
import { isExpiredOnWarehouseDate } from './time'

// ---------------------------------------------------------------------------
// 入库单
// ---------------------------------------------------------------------------

export interface InboundLine {
  /** real 服务端行 id（receive 按 lineId 寻址、增量提交；mock 缺省，照 PutawayLine 先例） */
  id?: number
  /** real 服务端产品 id（SKU 经目录回填；mock 缺省） */
  productId?: number
  sku: string
  forecastQty: number
  receivedQty: number
  putawayQty: number
}

/**
 * 入库箱明细（分箱收货，OMS 行级详情回读面，契约 OMS v1.0.14）：
 * putawayOrderId 为该箱生成的上架单数值 ID，未生成时为 null。
 */
export interface InboundBoxRecord {
  boxMarkNo: string
  boxBarcode: string
  sku: string
  qty: number
  /** true = 整箱以箱库存形态上架；false = 散件收货 */
  asBox: boolean
  putawayOrderId: number | null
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
  /** 箱明细：仅行级详情回读面填充（OMS v1.0.14），列表/本地种子无此数据时缺省 */
  boxes?: InboundBoxRecord[]
  createdAtIso: string
  /** 前置计费名单命中快照（名单口径以后端计费设置为准，规格 §7 / WP-09 采纳口径） */
  preCharge: boolean
  /**
   * 装柜方式（契约 OMS v1.0.10，后端 §39①）：PALLETIZED 打板 / FLOOR_LOADED
   * 地堆；null = 未录入（无默认值，整柜卸货费 LOADING_TYPE 条件对 null 不命中）
   */
  loadingType: string | null
  /**
   * 收货阻塞原因留痕（单头 blockedReason 原文，如新品维护门拦截文案；
   * real 由 DTO 映射、mock 缺省/null = 无阻塞）
   */
  blockedReason?: string | null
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
    loadingType: null,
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
    loadingType: null,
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
    loadingType: 'FLOOR_LOADED',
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
    loadingType: null,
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
    loadingType: null,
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
  /** 异常件队列汇集用：落点 = 来源入库单收货暂存库位（后端同口径）；本地新生成行可缺省 */
  stagingLocationCode?: string | null
  /** 异常件队列汇集用：登记时间（后端为差异实体 createdAt）；本地新生成行可缺省 */
  createdAtIso?: string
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
    stagingLocationCode: 'MUSEKW01',
    createdAtIso: '2026-12-04T02:10:00Z',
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
  /** real 服务端行 id（complete-line 寻址；mock 缺省） */
  id?: number
  productId?: number
  locationId?: number | null
  sku: string
  /** 待上架量 = 实收 − 已上架 */
  qty: number
  putawayQty: number
  locationCode: string
}

export interface PutawayOrderRecord {
  /** real 服务端 id（明细/complete-line 寻址；mock 缺省） */
  id?: number
  inboundOrderId?: number
  /** real 按仓列表面回填客户 id（§139；mock 缺省） */
  customerId?: number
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
  /** 服务端数值 id（OMP 认领读面详情寻址，契约 OMP v1.0.38；mock 种子无此字段） */
  id?: number
  code: string
  trackingNo: string
  opType: '直接创建' | '拆包清点'
  customerCode: string | null
  /** 失效日期：单字段（YYYY-MM-DD，仓库时区日历日），三端同显不双标 */
  expiryDate: string
  stagingLocationCode: string
  status: 'pending' | 'claimed' | 'converted' | 'expired'
  createdDate: string
  remark: string
  imageCount: number
  warehouseCode: string
  /** 已转单的入库单号（CONVERTED 时回填，其余 null/缺省） */
  convertedDocNo?: string | null
  /** 到期异常区落点呈现（EXPIRED 时系统虚拟库位，其余 null/缺省） */
  abnormalLocationCode?: string | null
  /** 到期时刻 ISO（EXPIRED 时回填） */
  expiredAtIso?: string | null
  /** 图片 URL 清单（详情呈现计数与链接；mock 种子以 imageCount 为准） */
  imageUrls?: string[]
}

/** 认领状态标签（OMP 监管页与 OMS/WMS 同口径；expired 为服务端 EXPIRED 终态） */
export function claimStatusLabel(status: ClaimRecord['status']): string {
  return { pending: '待认领', claimed: '已认领', converted: '已转单', expired: '已到期' }[status]
}

/** 前端认领状态码 → 后端 Status 枚举名（OMP 列表筛选参数） */
export const CLAIM_STATUS_TO_API: Record<ClaimRecord['status'], string> = {
  pending: 'PENDING_CLAIM',
  claimed: 'CLAIMED',
  converted: 'CONVERTED',
  expired: 'EXPIRED',
}

export interface ClaimQueryFilter {
  /** 后端 Status 枚举名（PENDING_CLAIM/CLAIMED/CONVERTED/EXPIRED） */
  status?: string
  customerCode?: string
  warehouseCode?: string
  /** 单号或跟踪号子串（大小写不敏感，与服务端同口径） */
  keyword?: string
}

/**
 * mock 认领查询（与 OMP 认领读面同语义：筛选 + 服务端分页形状
 * {items,total,page,size}，page 0 起；mock 集合为种子全量、按单号降序
 * 近似服务端 id 降序）。
 */
export function queryMockClaims(
  claims: ClaimRecord[],
  filter: ClaimQueryFilter,
  page: number,
  size: number,
): { items: ClaimRecord[]; total: number; page: number; size: number } {
  const keyword = filter.keyword?.trim().toLowerCase()
  const matched = claims
    .filter((c) => !filter.status || CLAIM_STATUS_TO_API[c.status] === filter.status)
    .filter((c) => !filter.customerCode || c.customerCode === filter.customerCode)
    .filter((c) => !filter.warehouseCode || c.warehouseCode === filter.warehouseCode)
    .filter(
      (c) =>
        !keyword ||
        c.code.toLowerCase().includes(keyword) ||
        c.trackingNo.toLowerCase().includes(keyword),
    )
    .sort((a, b) => b.code.localeCompare(a.code))
  return {
    items: matched.slice(page * size, page * size + size),
    total: matched.length,
    page,
    size,
  }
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
  /** 服务端行 id（real 回读；mock 种子无） */
  id?: number
  sku: string
  qty: number
  goodQty: number
  defectiveQty: number
  locationCode: string
  /** 正品部分是否已上架处置（real 回读；逐行选位只列未处置正品行） */
  goodProcessed?: boolean
  /** 次品部分是否已处置（D0010；mock 本地处置留痕，real 模式以服务端单据为准） */
  defectiveProcessed?: boolean
  /** 次品处置状态代码（处置状态集 code，数据化后不再写死枚举） */
  defectiveDispositionCode?: string | null
  /** 处置出仓留痕单号（返修出仓为 RPR 单号；上架类为空） */
  dispositionDocNo?: string | null
  /** 处置去向留痕（状态要求去向时必填，异常必有落点） */
  dispositionDestination?: string | null
}

export interface ReturnRecord {
  /** 服务端单 id（real 回读；mock 种子无） */
  id?: number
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
// 转运单页面记录（转运页面接线包，2026-12-08；契约 OMS v1.0.8 / WMS v1.0.9，
// 后端 backend/README §30.3）：与后端 TransshipmentOrder / TransshipmentLine /
// TransshipmentBox / TransshipmentTrace 实体同构的页面形状——DTO → 本记录的映射
// 在 api.ts 收口（transshipmentOrderFromDto / transshipmentViewToRecord），
// mock 模式由本节种子 + 本地规则函数（与 TransshipmentService 逐条对齐）供数。
// 状态一律后端枚举名原文（DRAFT 仅服务层初态、REST 建单直接落 PENDING_RECEIPT）；
// 转运全程不生成费用单，计费基数只经行 feeTraceNote 留痕（规格 §5.5）。
// ---------------------------------------------------------------------------

/** 转运单头状态（后端 TransshipmentOrder.Status 枚举名） */
export type TransshipmentOrderStatus =
  'DRAFT' | 'PENDING_RECEIPT' | 'PARTIALLY_RECEIVED' | 'RECEIVED' | 'PARTIALLY_SHIPPED' | 'SHIPPED'

/** 转运行状态（后端 TransshipmentLine.Status 枚举名） */
export type TransshipmentLineStatus = 'PENDING_RECEIPT' | 'RECEIVING' | 'RECEIVED' | 'SHIPPED'

export interface TransshipmentBoxRecord {
  boxNo: number
  /** 逐箱重量（kg，拣货计费分档基数）；后端可为 null */
  weightKg: number | null
  received: boolean
  shipped: boolean
}

export interface TransshipmentLineRecord {
  id: number
  productId: number
  sku: string
  boxCount: number
  receivedBoxCount: number
  relabelQty: number
  status: TransshipmentLineStatus
  /** 计费留痕基数（出库时落：逐箱重量/散箱箱数/实际换标件数）；未出库为 null */
  feeTraceNote: string | null
  boxes: TransshipmentBoxRecord[]
}

export interface TransshipmentTraceRecord {
  action: string
  fromStatus: string | null
  toStatus: string | null
  remark: string | null
  createdBy: string | null
  createdAtIso: string
}

export interface TransshipmentOrderRecord {
  id: number
  code: string
  customerId: number
  /** 客户代码：DTO 只有 customerId，经目录/会话回填；未命中如实呈现数值 ID */
  customerCode: string
  warehouseId: number
  warehouseCode: string
  destinationType: string
  attachmentCount: number
  status: TransshipmentOrderStatus
  createdAtIso: string
  /** 列表端点只回单头：lines / traces 为空，详情端点回填（与出库/入库行级口径一致） */
  lines: TransshipmentLineRecord[]
  traces: TransshipmentTraceRecord[]
}

/** 全行收齐判定（出库关单闸的服务端同源口径：任一行未收齐即拦截） */
export function transshipmentAllReceived(order: TransshipmentOrderRecord): boolean {
  return order.lines.every((l) => l.receivedBoxCount >= l.boxCount)
}

/** 收箱进度汇总（已收箱 / 总箱数，跨行合计；无行时 0/0） */
export function transshipmentBoxProgress(order: TransshipmentOrderRecord): {
  received: number
  total: number
} {
  return {
    received: order.lines.reduce((sum, l) => sum + l.receivedBoxCount, 0),
    total: order.lines.reduce((sum, l) => sum + l.boxCount, 0),
  }
}

function mockTrace(
  action: string,
  fromStatus: string | null,
  toStatus: string | null,
  remark: string | null,
  createdBy: string,
  createdAtIso: string,
): TransshipmentTraceRecord {
  return { action, fromStatus, toStatus, remark, createdBy, createdAtIso }
}

/**
 * mock 种子（页面记录形状）：三单一组覆盖关键状态——
 * ① 部分收货（未收齐，含后端真服务抽验同款逐箱重量 1.814/27.216）；
 * ② 已收齐待出库；③ 已关单（ feeTraceNote + SHIP_LINE 留痕齐全）。
 * 客户均为 5PAE001、仓库 MUSEZIYING（与演示会话同源）。
 */
export const MOCK_TRANSSHIPMENT_ORDERS: TransshipmentOrderRecord[] = [
  {
    id: 101,
    code: 'TOO2612070001',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    destinationType: 'FBA',
    attachmentCount: 1,
    status: 'PARTIALLY_RECEIVED',
    createdAtIso: '2026-12-07T02:00:00Z',
    lines: [
      {
        id: 1001,
        productId: 61,
        sku: 'MUSETESTSKU01',
        boxCount: 2,
        receivedBoxCount: 1,
        relabelQty: 0,
        status: 'RECEIVING',
        feeTraceNote: null,
        boxes: [
          { boxNo: 1, weightKg: 1.814, received: true, shipped: false },
          { boxNo: 2, weightKg: 27.216, received: false, shipped: false },
        ],
      },
    ],
    traces: [
      mockTrace('CREATE', null, 'PENDING_RECEIPT', '建单', 'musetest', '2026-12-07T02:00:00Z'),
      mockTrace(
        'RECEIVE',
        'PENDING_RECEIPT',
        'PARTIALLY_RECEIVED',
        '行 MUSETESTSKU01 收 1 箱',
        'wms-admin',
        '2026-12-07T03:10:00Z',
      ),
    ],
  },
  {
    id: 102,
    code: 'TOO2612070002',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    destinationType: 'OTHER',
    attachmentCount: 0,
    status: 'RECEIVED',
    createdAtIso: '2026-12-07T02:30:00Z',
    lines: [
      {
        id: 1002,
        productId: 61,
        sku: 'MUSETESTSKU01',
        boxCount: 1,
        receivedBoxCount: 1,
        relabelQty: 0,
        status: 'RECEIVED',
        feeTraceNote: null,
        boxes: [{ boxNo: 1, weightKg: 3.5, received: true, shipped: false }],
      },
      {
        id: 1003,
        productId: 62,
        sku: 'MUSETESTSKU02',
        boxCount: 2,
        receivedBoxCount: 2,
        relabelQty: 0,
        status: 'RECEIVED',
        feeTraceNote: null,
        boxes: [
          { boxNo: 1, weightKg: 2.25, received: true, shipped: false },
          { boxNo: 2, weightKg: 2.75, received: true, shipped: false },
        ],
      },
    ],
    traces: [
      mockTrace('CREATE', null, 'PENDING_RECEIPT', '建单', 'musetest', '2026-12-07T02:30:00Z'),
      mockTrace(
        'RECEIVE',
        'PENDING_RECEIPT',
        'PARTIALLY_RECEIVED',
        '行 MUSETESTSKU01 收 1 箱',
        'wms-admin',
        '2026-12-07T04:00:00Z',
      ),
      mockTrace(
        'RECEIVE',
        'PARTIALLY_RECEIVED',
        'RECEIVED',
        '行 MUSETESTSKU02 收 2 箱',
        'wms-admin',
        '2026-12-07T04:05:00Z',
      ),
    ],
  },
  {
    id: 103,
    code: 'TOO2612070003',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    destinationType: 'FBA',
    attachmentCount: 2,
    status: 'SHIPPED',
    createdAtIso: '2026-12-06T02:00:00Z',
    lines: [
      {
        id: 1004,
        productId: 61,
        sku: 'MUSETESTSKU01',
        boxCount: 2,
        receivedBoxCount: 2,
        relabelQty: 4,
        status: 'SHIPPED',
        feeTraceNote: '箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4',
        boxes: [
          { boxNo: 1, weightKg: 1.814, received: true, shipped: true },
          { boxNo: 2, weightKg: 27.216, received: true, shipped: true },
        ],
      },
    ],
    traces: [
      mockTrace('CREATE', null, 'PENDING_RECEIPT', '建单', 'musetest', '2026-12-06T02:00:00Z'),
      mockTrace(
        'RECEIVE',
        'PENDING_RECEIPT',
        'RECEIVED',
        '行 MUSETESTSKU01 收 2 箱',
        'wms-admin',
        '2026-12-06T03:00:00Z',
      ),
      mockTrace(
        'SHIP_LINE',
        'RECEIVED',
        'SHIPPED',
        '行 MUSETESTSKU01 出库，换标 4 件',
        'wms-admin',
        '2026-12-06T05:00:00Z',
      ),
    ],
  },
]

export interface TransshipmentCreateLineInput {
  productId: number
  sku: string
  boxWeightsKg: number[]
}

export interface TransshipmentCreateInput {
  customerId: number
  customerCode: string
  warehouseId: number
  warehouseCode: string
  /** 未选目的地时为 null（提交后端同样回 400 明示，本地同文案） */
  destinationType: string | null
  attachmentCount: number
  lines: TransshipmentCreateLineInput[]
}

export interface TransshipmentLocalResult {
  ok: boolean
  /** 失败时为后端同源文案原文（页面错误区直显）；成功时为成功说明 */
  message: string
  order: TransshipmentOrderRecord | null
}

function cloneTransshipmentOrder(order: TransshipmentOrderRecord): TransshipmentOrderRecord {
  return {
    ...order,
    lines: order.lines.map((l) => ({ ...l, boxes: l.boxes.map((b) => ({ ...b })) })),
    traces: order.traces.map((t) => ({ ...t })),
  }
}

/**
 * mock 建单（与后端 createOrderForAccount + TransshipmentGuardService.validateDraft
 * 逐条对齐）：目的地缺失 → 400 明示文案；FBA 无附件 → 附件守卫文案；无行/行无箱
 * → 明示文案。成功落 PENDING_RECEIPT + CREATE 留痕（docNo 由页面按 ctx 注入）。
 */
export function createTransshipmentLocal(
  input: TransshipmentCreateInput,
  ctx: { id: number; code: string; operator: string; atIso: string; firstLineId: number },
): TransshipmentLocalResult {
  if (input.destinationType === null || input.destinationType === '') {
    return { ok: false, message: '目的地类型（destinationType）必填：FBA / OTHER', order: null }
  }
  if (input.destinationType === 'FBA' && input.attachmentCount <= 0) {
    return {
      ok: false,
      message: '转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单',
      order: null,
    }
  }
  if (input.lines.length === 0) {
    return { ok: false, message: '转运单至少需要一行', order: null }
  }
  for (const line of input.lines) {
    if (line.boxWeightsKg.length === 0) {
      return { ok: false, message: '转运行至少一箱', order: null }
    }
  }
  let lineId = ctx.firstLineId
  const order: TransshipmentOrderRecord = {
    id: ctx.id,
    code: ctx.code,
    customerId: input.customerId,
    customerCode: input.customerCode,
    warehouseId: input.warehouseId,
    warehouseCode: input.warehouseCode,
    destinationType: input.destinationType,
    attachmentCount: input.attachmentCount,
    status: 'PENDING_RECEIPT',
    createdAtIso: ctx.atIso,
    lines: input.lines.map((line) => ({
      id: lineId++,
      productId: line.productId,
      sku: line.sku,
      boxCount: line.boxWeightsKg.length,
      receivedBoxCount: 0,
      relabelQty: 0,
      status: 'PENDING_RECEIPT',
      feeTraceNote: null,
      boxes: line.boxWeightsKg.map((weightKg, idx) => ({
        boxNo: idx + 1,
        weightKg,
        received: false,
        shipped: false,
      })),
    })),
    traces: [mockTrace('CREATE', null, 'PENDING_RECEIPT', '建单', ctx.operator, ctx.atIso)],
  }
  return { ok: true, message: `转运单已创建：${ctx.code}`, order }
}

/**
 * mock 逐箱收货（与后端 receiveBoxes 逐条对齐）：0 箱/超待收 → VALIDATION_FAILED
 * 文案；已进入出库阶段 → ILLEGAL_STATE_TRANSITION 文案；按箱号顺序收未收箱，
 * 单据状态按全行收齐与否落 RECEIVED / PARTIALLY_RECEIVED，落 RECEIVE 留痕。
 */
export function receiveTransshipmentBoxesLocal(
  order: TransshipmentOrderRecord,
  lineId: number,
  boxCount: number,
  ctx: { operator: string; atIso: string },
): TransshipmentLocalResult {
  if (boxCount < 1) {
    return { ok: false, message: '收货箱数至少为 1，不可提交 0 箱收货', order: null }
  }
  const next = cloneTransshipmentOrder(order)
  const line = next.lines.find((l) => l.id === lineId)
  if (!line) return { ok: false, message: `转运行不存在: ${lineId}`, order: null }
  if (next.status === 'SHIPPED' || next.status === 'PARTIALLY_SHIPPED') {
    return {
      ok: false,
      message: `转运单已进入出库阶段，不可再收货: ${next.status}`,
      order: null,
    }
  }
  const pending = line.boxes.filter((b) => !b.received)
  if (boxCount > pending.length) {
    return {
      ok: false,
      message: `待收箱仅 ${pending.length} 箱，不可收 ${boxCount} 箱`,
      order: null,
    }
  }
  for (const box of pending.slice(0, boxCount)) box.received = true
  line.receivedBoxCount += boxCount
  line.status = line.receivedBoxCount >= line.boxCount ? 'RECEIVED' : 'RECEIVING'
  const from = next.status
  next.status = transshipmentAllReceived(next) ? 'RECEIVED' : 'PARTIALLY_RECEIVED'
  next.traces.push(
    mockTrace(
      'RECEIVE',
      from,
      next.status,
      `行 ${line.sku} 收 ${boxCount} 箱`,
      ctx.operator,
      ctx.atIso,
    ),
  )
  return { ok: true, message: `行 ${line.sku} 已收 ${boxCount} 箱`, order: next }
}

/**
 * mock 按行出库（与后端 shipLine 逐条对齐）：★任一行未收齐 → 整单拦截——
 * 拦截事实落 SHIP_BLOCKED 留痕（独立于失败保留，返回的 order 含该留痕、状态不变），
 * message 为服务层原文；本行已出库 → 明示；成功落 feeTraceNote 计费留痕基数
 * （与后端拼接格式逐字一致）、全行出库 SHIPPED / 否则 PARTIALLY_SHIPPED，
 * 落 SHIP_LINE 留痕。全程不生成费用单（本地同样无费用记录）。
 */
export function shipTransshipmentLineLocal(
  order: TransshipmentOrderRecord,
  lineId: number,
  relabelQty: number,
  ctx: { operator: string; atIso: string },
): TransshipmentLocalResult {
  const next = cloneTransshipmentOrder(order)
  const line = next.lines.find((l) => l.id === lineId)
  if (!line) return { ok: false, message: `转运行不存在: ${lineId}`, order: null }
  if (!transshipmentAllReceived(next)) {
    next.traces.push(
      mockTrace(
        'SHIP_BLOCKED',
        next.status,
        next.status,
        `未收齐禁止出库关单：行 ${line.sku} 已收 ${line.receivedBoxCount}/${line.boxCount} 箱`,
        ctx.operator,
        ctx.atIso,
      ),
    )
    return {
      ok: false,
      message: `未收齐禁止出库关单：尚有箱未到仓（行 ${line.sku} 已收 ${line.receivedBoxCount}/${line.boxCount} 箱），未收箱保留收货入口`,
      order: next,
    }
  }
  if (line.status === 'SHIPPED') {
    return { ok: false, message: '本行已出库', order: null }
  }
  for (const box of line.boxes) box.shipped = true
  line.relabelQty = Math.max(0, relabelQty)
  line.status = 'SHIPPED'
  const weights = line.boxes.map((b) => (b.weightKg === null ? '?' : String(b.weightKg))).join(',')
  line.feeTraceNote = `箱重(kg)=${weights}; 散箱出库=${line.boxCount}箱; 实际换标件数=${line.relabelQty}`
  const from = next.status
  next.status = next.lines.every((l) => l.status === 'SHIPPED') ? 'SHIPPED' : 'PARTIALLY_SHIPPED'
  next.traces.push(
    mockTrace(
      'SHIP_LINE',
      from,
      next.status,
      `行 ${line.sku} 出库，换标 ${line.relabelQty} 件`,
      ctx.operator,
      ctx.atIso,
    ),
  )
  return { ok: true, message: `行 ${line.sku} 已出库`, order: next }
}

// ---------------------------------------------------------------------------
// 退件单页面记录（OMS 退货出库页接线包，2026-12-10；退货出库页 real 列表
// 接线小包同日续，契约 OMS v1.0.20 现行，后端 OmsReturnController /
// ReturnService / ReturnQueryService）：与后端 ReturnOrder / ReturnLine
// 实体同构的页面形状——DTO → 本记录的映射在 api.ts 收口
// （omsReturnOrderToRecord / omsReturnOrderSummaryToRecord），mock 模式由
// 本节种子 + 本地规则函数供数。
// 口径钉（与后端逐条对齐）：
// - 退货出库 = 客户对 **FBA 退件单**发起出库申请（POST
//   /api/oms/return-orders/{id}/request-return-outbound），服务端仅置
//   returnOutboundRequested 标记、无状态守卫；非 FBA 回 400
//   VALIDATION_FAILED「退货出库仅适用于 FBA 退件」（TC-WP04-012）；
//   申请面定界先于守卫——他人单回 404、本⼈非 FBA 仍回 400。
// - 列表 GET /api/oms/return-orders 客户维度服务端分页（后端退件列表补
//   面包 backend/README §64 新增）：范围由账号归属客户定死，status /
//   requested / warehouseId / keyword / 创建时间窗 [from, to] 双闭筛选 +
//   分页、id 降序、只回单头；本地规则 pageOmsReturnOrdersLocal 与之逐项
//   同语义（仓库以代码定界、时间窗按 createdAtIso 双闭比较）。
// - 详情/lines 已定界收口（account 必填，他人单 404 不泄露存在性）：本地
//   规则按演示客户定界、未命中同 404 语义，与 real 现行面一致（§40 登记
//   的租户维度差异自此消除）。
// - 行次品处置呈现走处置状态配置集解析（§37 同路）：real 回读
//   GET /api/oms/disposition-states?scope=RETURN_LINE、mock 用
//   MOCK_OMS_RETURN_DISPOSITION_STATES，名称未命中回落代码原文。
// ---------------------------------------------------------------------------

/** 退件类型（后端 ReturnOrder.Type 枚举名） */
export type ReturnOrderType = 'BUYER' | 'PLATFORM' | 'PROVIDER'

/** 退件单状态（后端 ReturnOrder.Status 枚举名） */
export type ReturnOrderStatus = 'FORECAST' | 'RECEIVED' | 'COUNTING' | 'COUNTED' | 'PROCESSED'

/** 到仓状态（后端 ReturnOrder.ArrivalStatus 枚举名；F3 口径：收货登记事件驱动） */
export type ReturnArrivalStatus = 'NOT_ARRIVED' | 'ARRIVED'

export interface ReturnOrderPageLine {
  id: number
  productId: number
  /** SKU（real 由产品目录回填、mock 种子自带；未命中回落数值 ID 呈现） */
  sku: string
  forecastQty: number
  countedGoodQty: number
  countedDefectiveQty: number
  goodProcessed: boolean
  defectiveProcessed: boolean
  /** 次品处置状态代码（D0010 数据化；未处置为 null） */
  defectiveDispositionCode: string | null
  /** 出仓类处置执行单据号（返修 = RPR 单号；留痕） */
  dispositionDocNo: string | null
  /** 出仓类处置去向（落点留痕） */
  dispositionDestination: string | null
}

export interface ReturnOrderPageRecord {
  id: number
  docNo: string
  type: ReturnOrderType
  customerCode: string
  warehouseCode: string
  trackingNo: string | null
  /** 平台退件移除单号（非必填） */
  removalOrderNo: string | null
  fba: boolean
  status: ReturnOrderStatus
  arrivalStatus: ReturnArrivalStatus
  /** 退货出库申请标记（仅 FBA 适用） */
  returnOutboundRequested: boolean
  createdAtIso: string
  lines: ReturnOrderPageLine[]
}

/**
 * OMS 退货出库页 mock 种子（仅供本页 mock 模式与页面测试，不进全局演示
 * 基线）：演示客户 5PAE001 四单覆盖申请主链各态——已清点待申请（次品已
 * 返修处置）/ 已处理已申请（次品走演示自定义态）/ 非 FBA（申请拒绝原文）/
 * 未到仓 FBA（无状态守卫、可申请）；另 5PAE002 一单钉客户定界不出现。
 */
export const MOCK_OMS_RETURN_ORDERS: ReturnOrderPageRecord[] = [
  {
    id: 501,
    docNo: 'RT2612080501',
    type: 'BUYER',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-RTN-FBA-001',
    removalOrderNo: null,
    fba: true,
    status: 'COUNTED',
    arrivalStatus: 'ARRIVED',
    returnOutboundRequested: false,
    createdAtIso: '2026-12-08T02:00:00Z',
    lines: [
      {
        id: 5011,
        productId: 31,
        sku: 'MUSETESTSKU01',
        forecastQty: 3,
        countedGoodQty: 2,
        countedDefectiveQty: 1,
        goodProcessed: false,
        defectiveProcessed: true,
        defectiveDispositionCode: 'REPAIR_RETURN',
        dispositionDocNo: 'RPR00000501',
        dispositionDestination: '商家售后仓（本地演示）',
      },
    ],
  },
  {
    id: 502,
    docNo: 'RT2612080502',
    type: 'PLATFORM',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-RTN-FBA-002',
    removalOrderNo: 'FBA-REM-0502',
    fba: true,
    status: 'PROCESSED',
    arrivalStatus: 'ARRIVED',
    returnOutboundRequested: true,
    createdAtIso: '2026-12-07T02:00:00Z',
    lines: [
      {
        id: 5021,
        productId: 32,
        sku: 'MUSETESTSKU02',
        forecastQty: 2,
        countedGoodQty: 0,
        countedDefectiveQty: 2,
        goodProcessed: true,
        defectiveProcessed: true,
        defectiveDispositionCode: 'RTN_VENDOR_RECHECK',
        dispositionDocNo: 'RPR00000502',
        dispositionDestination: '供方复检中心（本地演示）',
      },
    ],
  },
  {
    id: 503,
    docNo: 'RT2612080503',
    type: 'BUYER',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-RTN-003',
    removalOrderNo: null,
    fba: false,
    status: 'RECEIVED',
    arrivalStatus: 'ARRIVED',
    returnOutboundRequested: false,
    createdAtIso: '2026-12-09T02:00:00Z',
    lines: [
      {
        id: 5031,
        productId: 31,
        sku: 'MUSETESTSKU01',
        forecastQty: 1,
        countedGoodQty: 0,
        countedDefectiveQty: 0,
        goodProcessed: false,
        defectiveProcessed: false,
        defectiveDispositionCode: null,
        dispositionDocNo: null,
        dispositionDestination: null,
      },
    ],
  },
  {
    id: 504,
    docNo: 'RT2612090504',
    type: 'BUYER',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-RTN-FBA-004',
    removalOrderNo: null,
    fba: true,
    status: 'FORECAST',
    arrivalStatus: 'NOT_ARRIVED',
    returnOutboundRequested: false,
    createdAtIso: '2026-12-09T06:00:00Z',
    lines: [
      {
        id: 5041,
        productId: 31,
        sku: 'MUSETESTSKU01',
        forecastQty: 5,
        countedGoodQty: 0,
        countedDefectiveQty: 0,
        goodProcessed: false,
        defectiveProcessed: false,
        defectiveDispositionCode: null,
        dispositionDocNo: null,
        dispositionDestination: null,
      },
    ],
  },
  {
    id: 505,
    docNo: 'RT2612090505',
    type: 'BUYER',
    customerCode: '5PAE002',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-RTN-FBA-005',
    removalOrderNo: null,
    fba: true,
    status: 'COUNTED',
    arrivalStatus: 'ARRIVED',
    returnOutboundRequested: false,
    createdAtIso: '2026-12-09T07:00:00Z',
    lines: [
      {
        id: 5051,
        productId: 31,
        sku: 'MUSETESTSKU01',
        forecastQty: 1,
        countedGoodQty: 1,
        countedDefectiveQty: 0,
        goodProcessed: false,
        defectiveProcessed: false,
        defectiveDispositionCode: null,
        dispositionDocNo: null,
        dispositionDestination: null,
      },
    ],
  },
]

export interface OmsReturnOrderLocalQuery {
  customerCode: string
  status?: string
  /** 申请状态筛选（true = 已申请 / false = 未申请；缺省全部） */
  requested?: boolean
  /** 仓库筛选（本地以仓库代码定界；real 模式下发数值 warehouseId） */
  warehouseCode?: string
  /** 关键词：单号 / 跟踪号包含匹配（不分大小写） */
  keyword?: string
  /** 创建时间窗下界（含），ISO date-time */
  createdFrom?: string
  /** 创建时间窗上界（含），ISO date-time */
  createdTo?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

/** 本地筛选（与后端 ReturnQueryService.pageForCustomer 逐项同语义，id 降序） */
function filterOmsReturnOrdersLocal(
  orders: ReturnOrderPageRecord[],
  query: OmsReturnOrderLocalQuery,
): ReturnOrderPageRecord[] {
  const keyword = query.keyword?.trim().toLowerCase() ?? ''
  const fromMs = query.createdFrom ? Date.parse(query.createdFrom) : null
  const toMs = query.createdTo ? Date.parse(query.createdTo) : null
  return orders
    .filter((o) => o.customerCode === query.customerCode)
    .filter((o) => !query.status || o.status === query.status)
    .filter((o) => query.requested === undefined || o.returnOutboundRequested === query.requested)
    .filter((o) => !query.warehouseCode || o.warehouseCode === query.warehouseCode)
    .filter(
      (o) =>
        !keyword ||
        o.docNo.toLowerCase().includes(keyword) ||
        (o.trackingNo ?? '').toLowerCase().includes(keyword),
    )
    .filter((o) => fromMs === null || Date.parse(o.createdAtIso) >= fromMs)
    .filter((o) => toMs === null || Date.parse(o.createdAtIso) <= toMs)
    .sort((a, b) => b.id - a.id)
}

/** mock 列表（全量）：客户定界 + 筛选 + id 降序 */
export function listOmsReturnOrdersLocal(
  orders: ReturnOrderPageRecord[],
  query: OmsReturnOrderLocalQuery,
): ReturnOrderPageRecord[] {
  return filterOmsReturnOrdersLocal(orders, query)
}

export interface OmsReturnOrderLocalPage {
  items: ReturnOrderPageRecord[]
  total: number
  page: number
  size: number
}

/**
 * mock 列表（分页）：与 real 列表端点同形回 {items, total, page, size}——
 * 筛选全集先定界过滤、再按 page/size 切片（服务端分页同语义）。
 */
export function pageOmsReturnOrdersLocal(
  orders: ReturnOrderPageRecord[],
  query: OmsReturnOrderLocalQuery,
): OmsReturnOrderLocalPage {
  const page = query.page ?? 0
  const size = query.size ?? 20
  const filtered = filterOmsReturnOrdersLocal(orders, query)
  return {
    items: filtered.slice(page * size, page * size + size),
    total: filtered.length,
    page,
    size,
  }
}

/** mock 详情：客户定界未命中回 null（他人/不存在不泄露，同 404 语义） */
export function getOmsReturnOrderLocal(
  orders: ReturnOrderPageRecord[],
  customerCode: string,
  id: number,
): ReturnOrderPageRecord | null {
  return orders.find((o) => o.id === id && o.customerCode === customerCode) ?? null
}

export interface OmsReturnOutboundLocalResult {
  ok: boolean
  /** 失败时的错误码（与 real 模式 ApiError 同形呈现 `[code] message`） */
  code: 'NOT_FOUND' | 'VALIDATION_FAILED' | null
  message: string
  order: ReturnOrderPageRecord | null
}

/**
 * 申请退货出库（本地规则，与 ReturnService.requestReturnOutbound 逐条
 * 同源）：定界未命中回「退件单不存在: {id}」；非 FBA 回「退货出库仅适用于
 * FBA 退件」；无状态守卫，成功仅置申请标记（已申请再申请同为置真、无
 * 副作用差异）。返回新记录对象，调用方回填本地集。
 */
export function requestOmsReturnOutboundLocal(
  orders: ReturnOrderPageRecord[],
  customerCode: string,
  id: number,
): OmsReturnOutboundLocalResult {
  const found = getOmsReturnOrderLocal(orders, customerCode, id)
  if (!found) return { ok: false, code: 'NOT_FOUND', message: `退件单不存在: ${id}`, order: null }
  if (!found.fba)
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '退货出库仅适用于 FBA 退件',
      order: null,
    }
  const next: ReturnOrderPageRecord = { ...found, returnOutboundRequested: true }
  return { ok: true, code: null, message: `退件单 ${found.docNo} 已申请退货出库`, order: next }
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

// ---------------------------------------------------------------------------
// 异常件处理（规格 §10.1 / §3.3 出库组「异常件处理」；后端 WMS 异常件包
// backend/README §25，契约 WMS v1.0.7；处置数据驱动化 v1.0.17 / §56）
//
// 队列三来源汇集：① 现场登记异常件 SITE_PARCEL（本节 ExceptionParcelRecord，
// 破损/缺货，仓库现场发现的包裹级异常）；② 待认领/到期认领单 CLAIM_ORDER；
// ③ 待确认收货差异 INBOUND_DISCREPANCY。处置动作只作用于现场件；认领/差异
// 只读汇集、处置走各自既有流程（认领 → 到仓扫描页、差异 → 收货页）。
// 核心原则「异常必有落点」：登记落点必填、关闭必须有去向、销毁走二次确认
// → 待审批 → 审批/驳回，全程动作留痕。关闭去向自 v1.0.17 起数据化：
// dispositionCode 指向处置状态配置集 EXCEPTION_PARCEL 面状态（内置四态
// EXC_TO_DEFECTIVE / EXC_RETURNED / EXC_DISPOSE / EXC_RESTORED + 自定义态，
// 不再写死枚举），destination 填了即留痕（dispositionDestination）；转认领
// 关闭走 convertedClaimDocNo、不占处置状态。
// 本节纯函数为 mock 模式本地口径，与后端 ExceptionParcelService 规则逐条对齐；
// real 模式走 api.ts 的异常件端点组，页面 Record 形状两模式共用。
// ---------------------------------------------------------------------------

/** 现场异常件类型（规格 §10.1 原文两类） */
export type ExceptionParcelType = 'DAMAGED' | 'SHORTAGE'
export type ExceptionParcelStatus = 'PENDING' | 'DESTRUCTION_PENDING' | 'CLOSED'
export type ExceptionParcelActionType =
  | 'REGISTER'
  | 'MOVE_TO_ABNORMAL_ZONE'
  | 'CONVERT_TO_CLAIM'
  | 'CONFIRM_DISPOSITION'
  | 'REQUEST_DESTRUCTION'
  | 'APPROVE_DESTRUCTION'
  | 'REJECT_DESTRUCTION'

export interface ExceptionParcelActionRecord {
  id: string
  action: ExceptionParcelActionType
  fromStatus: string | null
  toStatus: string | null
  detail: string | null
  remark: string | null
  createdBy: string | null
  createdAtIso: string
}

export interface ExceptionParcelRecord {
  /** 页面内键：mock 为本地键，real 为后端数值 id 的字符串形 */
  id: string
  docNo: string
  warehouseCode: string
  customerCode: string | null
  trackingNo: string | null
  sku: string | null
  qty: number
  type: ExceptionParcelType
  sourceDocNo: string | null
  /** 当前物理落点库位代码（real 模式经队列行回填；详情直取时可能为 ID 形，见 api.ts 映射） */
  locationCode: string
  status: ExceptionParcelStatus
  /** 关闭去向 = 处置状态配置集代码（EXCEPTION_PARCEL 面；未关闭/转认领关闭为 null） */
  dispositionCode: string | null
  /** 处置去向留痕（confirm 时 destination 填了即录，未关闭为 null） */
  dispositionDestination: string | null
  defectiveLocationCode: string | null
  convertedClaimDocNo: string | null
  remark: string | null
  closedAtIso: string | null
  registeredAtIso: string
  actions: ExceptionParcelActionRecord[]
}

/** 队列归一类型（跨三来源） */
export type ExceptionQueueType =
  'DAMAGED' | 'SHORTAGE' | 'OVERAGE' | 'UNCLAIMED' | 'EXPIRED_UNCLAIMED'
export type ExceptionQueueSource = 'SITE_PARCEL' | 'CLAIM_ORDER' | 'INBOUND_DISCREPANCY'
export type ExceptionQueueName = 'WMS_EXCEPTION' | 'CLAIM' | 'DISCREPANCY_CONFIRM'
export type ExceptionQueueStatusFilter = 'OPEN' | 'CLOSED' | 'ALL'

/** 异常件队列行（三来源归一视图，与后端 QueueItem 字段一一对应） */
export interface ExceptionQueueRow {
  /** 行内动作/动态 testid 的稳定业务键：`${source}:${sourceId}` */
  key: string
  source: ExceptionQueueSource
  sourceId: string
  docNo: string | null
  type: ExceptionQueueType
  /** 来源实体状态原文（不硬套前端状态机，页面标签层回落原文） */
  status: string
  queue: ExceptionQueueName
  warehouseCode: string
  customerCode: string | null
  trackingNo: string | null
  sku: string | null
  qty: number
  locationCode: string | null
  refDocNo: string | null
  registeredAtIso: string
  /** 关闭去向 = 处置状态配置集代码（EXCEPTION_PARCEL 面；未关闭为 null） */
  dispositionCode: string | null
}

export type ExceptionRowAction =
  | 'detail'
  | 'move'
  | 'convert'
  | 'disposition'
  | 'request-destruction'
  | 'approve-destruction'
  | 'reject-destruction'
  | 'goto-claim'
  | 'goto-discrepancy'

/**
 * 行内动作集（§25.4 口径：source 决定动作集，现场件再按状态分流）：
 * 认领/差异行只读汇集，只给跳转既有处置入口；现场件 PENDING 给全处置动作、
 * DESTRUCTION_PENDING 只给销毁审批两动作、CLOSED 只给详情。
 */
export function exceptionQueueRowActions(row: ExceptionQueueRow): ExceptionRowAction[] {
  if (row.source === 'CLAIM_ORDER') return ['goto-claim']
  if (row.source === 'INBOUND_DISCREPANCY') return ['goto-discrepancy']
  if (row.status === 'PENDING')
    return ['detail', 'move', 'convert', 'disposition', 'request-destruction']
  if (row.status === 'DESTRUCTION_PENDING')
    return ['detail', 'approve-destruction', 'reject-destruction']
  return ['detail']
}

export const MOCK_EXCEPTION_PARCELS: ExceptionParcelRecord[] = [
  {
    id: 'mock-ex-1',
    docNo: 'EX2612070001',
    warehouseCode: 'MUSEZIYING',
    customerCode: '5PAE001',
    trackingNo: 'MUSETEST-TRK-201',
    sku: 'MUSETESTSKU01',
    qty: 2,
    type: 'DAMAGED',
    sourceDocNo: 'IB2612060002',
    locationCode: 'MUSEKW01',
    status: 'PENDING',
    dispositionCode: null,
    dispositionDestination: null,
    defectiveLocationCode: null,
    convertedClaimDocNo: null,
    remark: '收货清点发现外箱破损、内件挤压',
    closedAtIso: null,
    registeredAtIso: '2026-12-06T03:20:00Z',
    actions: [
      {
        id: 'mock-ex-1-a1',
        action: 'REGISTER',
        fromStatus: null,
        toStatus: 'PENDING',
        detail: '落点 MUSEKW01，件数 2',
        remark: '收货清点发现外箱破损、内件挤压',
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-06T03:20:00Z',
      },
    ],
  },
  {
    id: 'mock-ex-2',
    docNo: 'EX2612070002',
    warehouseCode: 'MUSEZIYING',
    customerCode: null,
    trackingNo: 'MUSETEST-TRK-202',
    sku: null,
    qty: 1,
    type: 'SHORTAGE',
    sourceDocNo: null,
    locationCode: 'Virtual_Location',
    status: 'PENDING',
    dispositionCode: null,
    dispositionDestination: null,
    defectiveLocationCode: null,
    convertedClaimDocNo: null,
    remark: '巡检发现包裹短少，已移入异常区待核',
    closedAtIso: null,
    registeredAtIso: '2026-12-06T04:05:00Z',
    actions: [
      {
        id: 'mock-ex-2-a1',
        action: 'REGISTER',
        fromStatus: null,
        toStatus: 'PENDING',
        detail: '落点 MUSEKW01，件数 1',
        remark: null,
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-06T04:00:00Z',
      },
      {
        id: 'mock-ex-2-a2',
        action: 'MOVE_TO_ABNORMAL_ZONE',
        fromStatus: 'PENDING',
        toStatus: 'PENDING',
        detail: 'MUSEKW01 → Virtual_Location',
        remark: '巡检发现包裹短少，已移入异常区待核',
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-06T04:05:00Z',
      },
    ],
  },
  {
    id: 'mock-ex-3',
    docNo: 'EX2612070003',
    warehouseCode: 'MUSEZIYING',
    customerCode: '5PAE001',
    trackingNo: 'MUSETEST-TRK-203',
    sku: 'MUSETESTSKU01',
    qty: 1,
    type: 'DAMAGED',
    sourceDocNo: 'IB2612060003',
    locationCode: 'MUSEKW02',
    status: 'DESTRUCTION_PENDING',
    dispositionCode: null,
    dispositionDestination: null,
    defectiveLocationCode: null,
    convertedClaimDocNo: null,
    remark: '液体渗漏污染，无修复价值',
    closedAtIso: null,
    registeredAtIso: '2026-12-05T06:15:00Z',
    actions: [
      {
        id: 'mock-ex-3-a1',
        action: 'REGISTER',
        fromStatus: null,
        toStatus: 'PENDING',
        detail: '落点 MUSEKW02，件数 1',
        remark: '液体渗漏污染，无修复价值',
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-05T06:15:00Z',
      },
      {
        id: 'mock-ex-3-a2',
        action: 'REQUEST_DESTRUCTION',
        fromStatus: 'PENDING',
        toStatus: 'DESTRUCTION_PENDING',
        detail: '销毁申请（二次确认已完成）',
        remark: null,
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-05T06:40:00Z',
      },
    ],
  },
  {
    id: 'mock-ex-4',
    docNo: 'EX2612070004',
    warehouseCode: 'MUSEZIYING',
    customerCode: '5PAE001',
    trackingNo: 'MUSETEST-TRK-204',
    sku: 'MUSETESTSKU02-BIG',
    qty: 1,
    type: 'SHORTAGE',
    sourceDocNo: 'IB2612060005',
    locationCode: 'MUSEKW01',
    status: 'CLOSED',
    dispositionCode: 'EXC_RETURNED',
    dispositionDestination: null,
    defectiveLocationCode: null,
    convertedClaimDocNo: null,
    remark: null,
    closedAtIso: '2026-12-05T08:00:00Z',
    registeredAtIso: '2026-12-05T05:30:00Z',
    actions: [
      {
        id: 'mock-ex-4-a1',
        action: 'REGISTER',
        fromStatus: null,
        toStatus: 'PENDING',
        detail: '落点 MUSEKW01，件数 1',
        remark: null,
        createdBy: '仓库操作员A',
        createdAtIso: '2026-12-05T05:30:00Z',
      },
      {
        id: 'mock-ex-4-a2',
        action: 'CONFIRM_DISPOSITION',
        fromStatus: 'PENDING',
        toStatus: 'CLOSED',
        detail: 'dispositionCode=EXC_RETURNED',
        remark: null,
        createdBy: '仓库主管B',
        createdAtIso: '2026-12-05T08:00:00Z',
      },
    ],
  },
]

/**
 * 现场异常件 → 队列行（OMS 只读面行形状，与 WMS 队列行同一归一形状）：
 * source 恒 SITE_PARCEL、queue 恒 WMS_EXCEPTION（责任队列在仓库侧，OMS 只读
 * 呈现），落点 locationCode 直传（登记必填、恒非空）。
 */
export function exceptionParcelQueueRowOf(parcel: ExceptionParcelRecord): ExceptionQueueRow {
  return {
    key: `SITE_PARCEL:${parcel.id}`,
    source: 'SITE_PARCEL',
    sourceId: parcel.id,
    docNo: parcel.docNo,
    type: parcel.type,
    status: parcel.status,
    queue: 'WMS_EXCEPTION',
    warehouseCode: parcel.warehouseCode,
    customerCode: parcel.customerCode,
    trackingNo: parcel.trackingNo,
    sku: parcel.sku,
    qty: parcel.qty,
    locationCode: parcel.locationCode,
    refDocNo: parcel.sourceDocNo,
    registeredAtIso: parcel.registeredAtIso,
    dispositionCode: parcel.dispositionCode,
  }
}

export interface OmsExceptionParcelLocalQuery {
  /** 当前演示客户代码（定界：仅 customerCode 相等件可见） */
  customerCode: string
  status?: string
  type?: string
  warehouseCode?: string
  /** 登记时间窗下界（ISO-8601 UTC，含界；与后端 createdFrom 同口径） */
  createdFrom?: string
  /** 登记时间窗上界（ISO-8601 UTC，含界；与后端 createdTo 同口径） */
  createdTo?: string
  /** 0 起页码（缺省 0） */
  page?: number
  /** 每页条数（缺省 20，与后端缺省同值） */
  size?: number
}

export interface OmsExceptionParcelLocalPage {
  items: ExceptionQueueRow[]
  total: number
  page: number
  size: number
}

/**
 * OMS 异常件列表本地查询（mock）：与后端 GET /api/oms/exception-parcels
 * （ExceptionParcelQueryService.pageForCustomer）逐项同语义——客户定界
 * （customerCode 相等才可见；无主件 customerCode 为 null 永不命中、他客户件
 * 不出现），status / type / 仓库可选等值筛选，创建时间窗 [from, to] 双闭
 * （时刻比较），降序（登记时间倒序、同刻单号倒序，拟后端 id 降序）服务端式
 * 分页，只回队列行（单据本体与留痕走详情）。
 */
export function listOmsExceptionParcelsLocal(
  parcels: ExceptionParcelRecord[],
  query: OmsExceptionParcelLocalQuery,
): OmsExceptionParcelLocalPage {
  const page = query.page ?? 0
  const size = query.size ?? 20
  const fromMs = query.createdFrom ? Date.parse(query.createdFrom) : null
  const toMs = query.createdTo ? Date.parse(query.createdTo) : null
  const filtered = parcels
    .filter((p) => p.customerCode !== null && p.customerCode === query.customerCode)
    .filter((p) => !query.status || p.status === query.status)
    .filter((p) => !query.type || p.type === query.type)
    .filter((p) => !query.warehouseCode || p.warehouseCode === query.warehouseCode)
    .filter((p) => fromMs === null || Date.parse(p.registeredAtIso) >= fromMs)
    .filter((p) => toMs === null || Date.parse(p.registeredAtIso) <= toMs)
    .sort((a, b) => {
      const byTime = Date.parse(b.registeredAtIso) - Date.parse(a.registeredAtIso)
      return byTime !== 0 ? byTime : b.docNo.localeCompare(a.docNo)
    })
  const items = filtered.slice(page * size, page * size + size).map(exceptionParcelQueueRowOf)
  return { items, total: filtered.length, page, size }
}

/**
 * OMS 异常件详情本地查询（mock）：id 与客户定界双命中才回记录；他人件、
 * 无主件、不存在一律 null——与后端 404 NOT_FOUND「不泄露存在性」同语义，
 * 页面以同一文案呈现。
 */
export function getOmsExceptionParcelLocal(
  parcels: ExceptionParcelRecord[],
  customerCode: string,
  id: string,
): ExceptionParcelRecord | null {
  const found = parcels.find((p) => p.id === id)
  if (!found || found.customerCode === null || found.customerCode !== customerCode) return null
  return found
}

export interface ExceptionParcelInput {
  type: string
  locationCode: string
  qty: number
  trackingNo?: string
  customerCode?: string | null
  sku?: string | null
  sourceDocNo?: string
  remark?: string
}

/**
 * 登记校验（与后端 RegisterRequest 必填口径对齐）：类型（DAMAGED/SHORTAGE）、
 * 落点库位必填；件数缺省 1、须为 ≥1 的整数。
 */
export function validateExceptionParcelInput(input: ExceptionParcelInput): string[] {
  const errors: string[] = []
  if (input.type !== 'DAMAGED' && input.type !== 'SHORTAGE')
    errors.push('异常类型必填（破损 DAMAGED / 缺货 SHORTAGE）')
  if (!input.locationCode.trim()) errors.push('落点库位必填（异常必有落点）')
  if (!Number.isInteger(input.qty) || input.qty < 1) errors.push('件数须为不小于 1 的整数')
  return errors
}

export interface ExceptionOpResult {
  ok: boolean
  /** 失败时的明示文案（页面错误区直显）；成功时为结果说明 */
  message: string
  parcel: ExceptionParcelRecord
}

function withAction(
  parcel: ExceptionParcelRecord,
  action: ExceptionParcelActionType,
  patch: Partial<ExceptionParcelRecord>,
  meta: { operator: string; atIso: string; detail: string | null; remark?: string | null },
): ExceptionParcelRecord {
  const next: ExceptionParcelRecord = {
    ...parcel,
    ...patch,
    actions: [
      ...parcel.actions,
      {
        id: `${parcel.id}-a${parcel.actions.length + 1}`,
        action,
        fromStatus: parcel.status,
        toStatus: patch.status ?? parcel.status,
        detail: meta.detail,
        remark: meta.remark ?? null,
        createdBy: meta.operator,
        createdAtIso: meta.atIso,
      },
    ],
  }
  return next
}

function illegalState(parcel: ExceptionParcelRecord, op: string): ExceptionOpResult {
  return {
    ok: false,
    message: `ILLEGAL_STATE_TRANSITION：异常件当前状态 ${parcel.status} 不允许${op}`,
    parcel,
  }
}

/** 登记现场异常件（校验先行；登记即入队并留痕） */
export function registerExceptionParcel(
  input: ExceptionParcelInput,
  ctx: { docNo: string; id: string; warehouseCode: string; operator: string; atIso: string },
): { ok: boolean; errors: string[]; parcel: ExceptionParcelRecord | null } {
  const errors = validateExceptionParcelInput(input)
  if (errors.length) return { ok: false, errors, parcel: null }
  const base: ExceptionParcelRecord = {
    id: ctx.id,
    docNo: ctx.docNo,
    warehouseCode: ctx.warehouseCode,
    customerCode: input.customerCode ?? null,
    trackingNo: input.trackingNo?.trim() ? input.trackingNo.trim() : null,
    sku: input.sku ?? null,
    qty: input.qty,
    type: input.type as ExceptionParcelType,
    sourceDocNo: input.sourceDocNo?.trim() ? input.sourceDocNo.trim() : null,
    locationCode: input.locationCode,
    status: 'PENDING',
    dispositionCode: null,
    dispositionDestination: null,
    defectiveLocationCode: null,
    convertedClaimDocNo: null,
    remark: input.remark?.trim() ? input.remark.trim() : null,
    closedAtIso: null,
    registeredAtIso: ctx.atIso,
    actions: [],
  }
  const parcel = withAction(
    base,
    'REGISTER',
    {},
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: `落点 ${base.locationCode}，件数 ${base.qty}`,
      remark: base.remark,
    },
  )
  return { ok: true, errors: [], parcel }
}

/** 移入异常区：落点转系统虚拟库位；已在异常区重复移入拦截（后端 400 同口径） */
export function moveExceptionParcelToAbnormalZone(
  parcel: ExceptionParcelRecord,
  ctx: { operator: string; atIso: string; remark?: string; abnormalLocationCode?: string },
): ExceptionOpResult {
  if (parcel.status !== 'PENDING') return illegalState(parcel, '移入异常区')
  const target = ctx.abnormalLocationCode ?? 'Virtual_Location'
  if (parcel.locationCode === target) {
    return {
      ok: false,
      message: `异常件 ${parcel.docNo} 已在异常区（${target}），不可重复移入`,
      parcel,
    }
  }
  const next = withAction(
    parcel,
    'MOVE_TO_ABNORMAL_ZONE',
    { locationCode: target },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: `${parcel.locationCode} → ${target}`,
      remark: ctx.remark,
    },
  )
  return { ok: true, message: `已移入异常区：${parcel.locationCode} → ${target}`, parcel: next }
}

/** 转认领：生成认领单承接并以认领单号为去向关闭；无跟踪号不可转（后端 400 同口径） */
export function convertExceptionParcelToClaim(
  parcel: ExceptionParcelRecord,
  ctx: { claimDocNo: string; operator: string; atIso: string; remark?: string },
): ExceptionOpResult {
  if (parcel.status !== 'PENDING') return illegalState(parcel, '转认领')
  if (!parcel.trackingNo) {
    return { ok: false, message: `异常件 ${parcel.docNo} 无跟踪号，不可转认领`, parcel }
  }
  const next = withAction(
    parcel,
    'CONVERT_TO_CLAIM',
    { status: 'CLOSED', convertedClaimDocNo: ctx.claimDocNo, closedAtIso: ctx.atIso },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: `生成认领单 ${ctx.claimDocNo} 承接（落点承接当前库位 ${parcel.locationCode}）`,
      remark: ctx.remark,
    },
  )
  return { ok: true, message: `已转认领并关闭：认领单 ${ctx.claimDocNo}`, parcel: next }
}

/**
 * 确认处置并关闭（数据驱动，ExceptionParcelService.confirmDisposition +
 * DispositionStateService.resolve 同源）：按 dispositionCode 在配置集中解析
 * EXCEPTION_PARCEL 面启用态并执行其落点动作——守卫顺序与文案照后端原文：
 * 未指定代码 / 状态不存在 / 已停用 / 非异常件面 / DISPOSE 动作（指向销毁
 * 三段链）/ 去向必填缺失 / 转次品前置（客户与产品未明、入账库位非次品区）。
 * destination 填了即留痕（dispositionDestination），与后端同口径。
 */
export function confirmExceptionParcelDisposition(
  parcel: ExceptionParcelRecord,
  states: DispositionStateDto[],
  input: {
    dispositionCode: string
    destination?: string | null
    defectiveLocationCode?: string | null
  },
  ctx: {
    defectiveLocationCodes: string[]
    operator: string
    atIso: string
    remark?: string
  },
): ExceptionOpResult {
  if (parcel.status !== 'PENDING') return illegalState(parcel, '确认处置')
  const code = input.dispositionCode?.trim() ?? ''
  if (!code) {
    return {
      ok: false,
      message: '关闭异常件必须指定处置去向（处置状态），不允许无落点关闭',
      parcel,
    }
  }
  const state = states.find((s) => s.code === code)
  if (!state) {
    return { ok: false, message: `处置状态不存在: ${code}`, parcel }
  }
  if (!state.enabled) {
    return { ok: false, message: `处置状态已停用: ${code}`, parcel }
  }
  if (state.scope !== 'EXCEPTION_PARCEL') {
    return {
      ok: false,
      message: `处置状态不适用于异常件（非异常件面状态）: ${state.code}`,
      parcel,
    }
  }
  if (state.actionType === 'DISPOSE') {
    return {
      ok: false,
      message: '销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置',
      parcel,
    }
  }
  const destination = input.destination?.trim() ? input.destination.trim() : null
  if (state.destinationRequired && !destination) {
    return {
      ok: false,
      message: `处置状态「${state.name}」必须指定去向（处置必有落点）`,
      parcel,
    }
  }
  let defectiveLocationCode: string | null = null
  if (state.actionType === 'PUTAWAY_DEFECTIVE') {
    if (!parcel.customerCode || !parcel.sku) {
      return { ok: false, message: '转次品须先明确异常件的客户与产品', parcel }
    }
    defectiveLocationCode = input.defectiveLocationCode ?? parcel.locationCode
    if (!ctx.defectiveLocationCodes.includes(defectiveLocationCode)) {
      return { ok: false, message: '转次品入账库位必须位于次品区', parcel }
    }
  }
  const detailParts = [`dispositionCode=${state.code}`]
  if (destination) detailParts.push(`destination=${destination}`)
  if (defectiveLocationCode) {
    detailParts.push(`defectiveLocationCode=${defectiveLocationCode}`, `qty=${parcel.qty}`)
  }
  const next = withAction(
    parcel,
    'CONFIRM_DISPOSITION',
    {
      status: 'CLOSED',
      dispositionCode: state.code,
      dispositionDestination: destination,
      defectiveLocationCode,
      closedAtIso: ctx.atIso,
    },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: detailParts.join('; '),
      remark: ctx.remark,
    },
  )
  return { ok: true, message: `已确认处置并关闭（${state.name}）`, parcel: next }
}

/** 销毁申请：须二次确认（未确认 → DESTRUCTION_APPROVAL_REQUIRED 口径），提交后待审批 */
export function requestExceptionParcelDestruction(
  parcel: ExceptionParcelRecord,
  ctx: { confirmed: boolean; operator: string; atIso: string; remark?: string },
): ExceptionOpResult {
  if (parcel.status !== 'PENDING') return illegalState(parcel, '申请销毁')
  if (!ctx.confirmed) {
    return {
      ok: false,
      message: 'DESTRUCTION_APPROVAL_REQUIRED：销毁申请须二次确认后提交审批',
      parcel,
    }
  }
  const next = withAction(
    parcel,
    'REQUEST_DESTRUCTION',
    { status: 'DESTRUCTION_PENDING' },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: '销毁申请（二次确认已完成）',
      remark: ctx.remark,
    },
  )
  return { ok: true, message: '销毁申请已提交，进入待审批', parcel: next }
}

/** 销毁审批通过：以销毁为去向关闭 */
export function approveExceptionParcelDestruction(
  parcel: ExceptionParcelRecord,
  ctx: { operator: string; atIso: string; remark?: string },
): ExceptionOpResult {
  if (parcel.status !== 'DESTRUCTION_PENDING') return illegalState(parcel, '销毁审批')
  const next = withAction(
    parcel,
    'APPROVE_DESTRUCTION',
    { status: 'CLOSED', dispositionCode: 'EXC_DISPOSE', closedAtIso: ctx.atIso },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: '销毁审批通过，以销毁为去向关闭',
      remark: ctx.remark,
    },
  )
  return { ok: true, message: '销毁审批通过，异常件已以销毁去向关闭', parcel: next }
}

/** 销毁审批驳回：回待处理，落点不变，继续留在队列 */
export function rejectExceptionParcelDestruction(
  parcel: ExceptionParcelRecord,
  ctx: { operator: string; atIso: string; remark?: string },
): ExceptionOpResult {
  if (parcel.status !== 'DESTRUCTION_PENDING') return illegalState(parcel, '销毁驳回')
  const next = withAction(
    parcel,
    'REJECT_DESTRUCTION',
    { status: 'PENDING' },
    {
      operator: ctx.operator,
      atIso: ctx.atIso,
      detail: '销毁审批驳回，回待处理',
      remark: ctx.remark,
    },
  )
  return { ok: true, message: '销毁申请已驳回，异常件回待处理', parcel: next }
}

/** 差异行来源状态原文（与后端 InboundDiscrepancy 状态枚举对齐） */
const DISCREPANCY_API_STATUS: Record<DiscrepancyStatus, string> = {
  pending_topup: 'PENDING_CONFIRM',
  overage_pending: 'PENDING_CONFIRM',
  closed_topup: 'TOPUP_RECEIVED',
  closed_customer: 'CONFIRMED',
}

/**
 * 异常件队列汇集（mock 模式本地口径，与后端 listQueue 同规则）：三来源按仓汇集，
 * type/status 筛选（status 缺省 OPEN = 未出清），按登记时间倒序。
 * 认领行到期判定走 claimEffectiveStatus（仓库时区），落点走 claimLandingLocation
 * （到期转异常区虚拟库位）；差异行件数 = 差异件数、落点 = 来源入库单收货暂存库位。
 */
export function buildExceptionQueue(input: {
  parcels: ExceptionParcelRecord[]
  claims: ClaimRecord[]
  discrepancies: DiscrepancyRecord[]
  warehouseCode: string
  nowIso: string
  warehouseTimeZone: string
  type?: ExceptionQueueType | ''
  status?: ExceptionQueueStatusFilter
}): ExceptionQueueRow[] {
  const statusFilter = input.status ?? 'OPEN'
  const rows: ExceptionQueueRow[] = []
  const push = (row: ExceptionQueueRow, closed: boolean) => {
    if (input.type && row.type !== input.type) return
    if (statusFilter === 'OPEN' && closed) return
    if (statusFilter === 'CLOSED' && !closed) return
    rows.push(row)
  }
  for (const p of input.parcels) {
    if (p.warehouseCode !== input.warehouseCode) continue
    push(
      {
        key: `SITE_PARCEL:${p.id}`,
        source: 'SITE_PARCEL',
        sourceId: p.id,
        docNo: p.docNo,
        type: p.type,
        status: p.status,
        queue: 'WMS_EXCEPTION',
        warehouseCode: p.warehouseCode,
        customerCode: p.customerCode,
        trackingNo: p.trackingNo,
        sku: p.sku,
        qty: p.qty,
        locationCode: p.locationCode,
        refDocNo: p.sourceDocNo,
        registeredAtIso: p.registeredAtIso,
        dispositionCode: p.dispositionCode,
      },
      p.status === 'CLOSED',
    )
  }
  for (const c of input.claims) {
    if (c.warehouseCode !== input.warehouseCode) continue
    const effective = claimEffectiveStatus(c, input.nowIso, input.warehouseTimeZone)
    const type: ExceptionQueueType = effective === 'expired' ? 'EXPIRED_UNCLAIMED' : 'UNCLAIMED'
    const status =
      effective === 'expired'
        ? 'EXPIRED'
        : effective === 'pending'
          ? 'PENDING_CLAIM'
          : effective === 'claimed'
            ? 'CLAIMED'
            : 'CONVERTED'
    push(
      {
        key: `CLAIM_ORDER:${c.code}`,
        source: 'CLAIM_ORDER',
        sourceId: c.code,
        docNo: c.code,
        type,
        status,
        queue: 'CLAIM',
        warehouseCode: c.warehouseCode,
        customerCode: c.customerCode,
        trackingNo: c.trackingNo,
        sku: null,
        qty: 1,
        locationCode: claimLandingLocation(c, effective),
        refDocNo: c.code,
        registeredAtIso: `${c.createdDate}T00:00:00Z`,
        dispositionCode: null,
      },
      effective === 'claimed' || effective === 'converted',
    )
  }
  for (const d of input.discrepancies) {
    const order = MOCK_INBOUND_ORDERS.find((o) => o.code === d.inboundOrderCode)
    if (order && order.warehouseCode !== input.warehouseCode) continue
    const closed = d.status === 'closed_topup' || d.status === 'closed_customer'
    push(
      {
        key: `INBOUND_DISCREPANCY:${d.id}`,
        source: 'INBOUND_DISCREPANCY',
        sourceId: d.id,
        docNo: null,
        type: d.kind === 'overage' ? 'OVERAGE' : 'SHORTAGE',
        status: DISCREPANCY_API_STATUS[d.status],
        queue: 'DISCREPANCY_CONFIRM',
        warehouseCode: input.warehouseCode,
        customerCode: d.customerCode,
        trackingNo: null,
        sku: d.sku,
        qty: d.diffQty,
        locationCode: d.stagingLocationCode ?? null,
        refDocNo: d.inboundOrderCode,
        registeredAtIso: d.createdAtIso ?? '',
        dispositionCode: null,
      },
      closed,
    )
  }
  return rows.sort((a, b) => b.registeredAtIso.localeCompare(a.registeredAtIso))
}

// ---------------------------------------------------------------------------
// 库存分质量呈现 / 箱库存 / 选箱引导 / OMP 运维处置
// （库存分质量对齐 + WP-04 新端点接线包 2026-12-08；后端 backend/README
// §33.2 分质量口径与 §34 端点口径的前端页面形状与 mock 本地规则）
// ---------------------------------------------------------------------------

/**
 * 库存汇总页面形状（与后端 StockSummary 十字段逐字对齐）：
 * total / available / locked / inTransit 为全质量汇总；positive* 为正品分项、
 * defective* 为次品分项，分项之和恒等于全质量汇总。消费口径（§33.2）：
 * 可出库可用以 positiveAvailable 为准，defectiveAvailable 单列次品可用，
 * 不得再以全质量 available 推断可出库量。
 */
export interface StockSummaryRecord {
  customerCode: string
  /** 产品呈现名：mock 为 SKU；real 模式无产品目录端点时如实呈现数值产品 ID */
  sku: string
  warehouseCode: string
  total: number
  available: number
  locked: number
  inTransit: number
  positiveTotal: number
  positiveAvailable: number
  positiveLocked: number
  defectiveTotal: number
  defectiveAvailable: number
  defectiveLocked: number
}

/**
 * mock 派生口径：StockRecord 的 availableQty / lockedQty 沿 OMS 可选品与
 * 客户产品库存既有消费口径为正品可用 / 正品锁定；defectiveQty 为次品总量
 * （次品不参与出库锁定：次品锁定 0、次品可用 = 次品总量）；在途不在
 * StockRecord 账面内（由入库单三量差额另行推导），汇总呈现置 0。
 */
export function stockSummaryFromStockRecord(rec: StockRecord): StockSummaryRecord {
  const positiveTotal = rec.availableQty + rec.lockedQty
  return {
    customerCode: rec.customerCode,
    sku: rec.sku,
    warehouseCode: rec.warehouseCode,
    total: positiveTotal + rec.defectiveQty,
    available: rec.availableQty + rec.defectiveQty,
    locked: rec.lockedQty,
    inTransit: 0,
    positiveTotal,
    positiveAvailable: rec.availableQty,
    positiveLocked: rec.lockedQty,
    defectiveTotal: rec.defectiveQty,
    defectiveAvailable: rec.defectiveQty,
    defectiveLocked: 0,
  }
}

/**
 * 库位库存页面形状（目录端点接线包 2026-12-08；后端 GET /api/wms/inventory/
 * location-stock 账本行粒度：客户 × 产品 × 库位 × 批次 × 质量，总/可用/
 * 锁定/在途在行上分列）。呈现字段（客户代码 / SKU / 库位代码 / 库区）由
 * 目录回填，目录未命中时如实呈现数值 ID，不臆造代码。
 */
export interface LocationStockRecord {
  id: number
  customerId: number
  customerCode: string
  warehouseId: number
  productId: number
  sku: string
  locationId: number
  locationCode: string
  /** 所属库区代码 / 类型（库位目录回填；未命中为空串 / null） */
  zoneCode: string
  zoneType: string | null
  /** 批次（上架日，YYYY-MM-DD；无批次为 null） */
  batchNo: string | null
  expiryDate: string | null
  /** 质量：POSITIVE 正品 / DEFECTIVE 次品（后端枚举名原文） */
  quality: string
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
  qtyInTransit: number
}

/**
 * 库存流水页面形状（目录端点接线包 2026-12-08；后端 GET /api/wms/inventory/
 * transactions：变动三量 delta*、变动后三量 after*、单据号 docNo、操作人、
 * 仓库时区本地时间 warehouseLocalTime）。SKU 由产品目录回填，未命中如实
 * 呈现数值 ID；type 为后端 TxType 枚举名原文（页面标签层映射中文，未登记
 * 值回落原文，不硬套）。
 */
export interface StockTransactionRecord {
  id: number
  inventoryId: number
  customerId: number
  customerCode: string
  warehouseId: number
  productId: number
  sku: string
  type: string
  docType: string | null
  docNo: string | null
  deltaTotal: number
  deltaAvailable: number
  deltaLocked: number
  afterTotal: number
  afterAvailable: number
  afterLocked: number
  operator: string | null
  remark: string | null
  /** 发生时刻（UTC ISO-8601） */
  occurredAtIso: string
  /** 仓库时区本地时间（后端 LocalDateTime 串，页面原样呈现为仓库时区口径） */
  warehouseLocalTime: string | null
}

/** 箱库存页面形状（与后端 BoxInventory 实体逐字对齐 + 目录回填呈现字段） */
export interface BoxInventoryRecord {
  id: number
  customerId: number
  customerCode: string
  warehouseId: number
  warehouseCode: string
  productId: number
  sku: string
  locationId: number
  locationCode: string
  /** 批次号 = 上架日期（YYYY-MM-DD，与产品库存同口径） */
  batchNo: string
  boxBarcode: string
  qtyBoxes: number
  qtyPerBox: number
  status: 'IN_STOCK' | 'DEPLETED'
}

/**
 * 箱库存 mock 样例（与 MOCK_STOCK 同仓同客户同产品保形：MUSEZIYING /
 * 5PAE001 / MUSETESTSKU01 主库位 MUSEKW01；数值 ID 为 mock 呈现用，
 * 与 real 模式服务端 ID 不同源）。第二行为已拆空行——列表端点只回尚有
 * 箱数的行，mock 列表呈现同口径过滤（见 wmsBoxInventoryRows）。
 */
export const MOCK_BOX_INVENTORY: BoxInventoryRecord[] = [
  {
    id: 1,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: 101,
    locationCode: 'MUSEKW01',
    batchNo: '2026-12-04',
    boxBarcode: 'MUSEBOX-261204-01',
    qtyBoxes: 2,
    qtyPerBox: 6,
    status: 'IN_STOCK',
  },
  {
    id: 2,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: 32,
    sku: 'MUSETESTSKU02-BIG',
    locationId: 101,
    locationCode: 'MUSEKW01',
    batchNo: '2026-12-05',
    boxBarcode: 'MUSEBOX-261205-01',
    qtyBoxes: 3,
    qtyPerBox: 2,
    status: 'IN_STOCK',
  },
  {
    id: 3,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: 101,
    locationCode: 'MUSEKW01',
    batchNo: '2026-12-01',
    boxBarcode: 'MUSEBOX-261201-01',
    qtyBoxes: 0,
    qtyPerBox: 6,
    status: 'DEPLETED',
  },
]

/** 箱库存列表口径（与服务端 listAvailable 一致：只回尚有箱数的行） */
export function wmsBoxInventoryRows(
  rows: BoxInventoryRecord[],
  filter: { customerCode: string; warehouseCode: string; sku?: string },
): BoxInventoryRecord[] {
  return rows.filter(
    (r) =>
      r.qtyBoxes > 0 &&
      r.customerCode === filter.customerCode &&
      r.warehouseCode === filter.warehouseCode &&
      (!filter.sku || r.sku === filter.sku),
  )
}

export interface BoxConvertLocalResult {
  ok: boolean
  /** 失败时为后端同源明示文案（页面以 [VALIDATION_FAILED] 前缀呈现） */
  message: string
  row?: BoxInventoryRecord
  /** 本次转入产品库存的件数 = 箱数 × 每箱件数 */
  convertedQty?: number
}

/**
 * 拆箱转产品本地规则（与 BoxInventoryService.convertToProducts 逐条对齐）：
 * 行不存在 → NOT_FOUND 文案；箱数越界（≤0 或 > 在箱数）→ VALIDATION_FAILED
 * 文案「拆箱数量必须在 1..{qtyBoxes} 之间: {boxes}」；成功按整箱扣减、
 * 箱数归零落 DEPLETED，件数入产品库存（同库位同批次、正品口径）。
 */
export function convertBoxInventoryLocal(
  rows: BoxInventoryRecord[],
  id: number,
  boxes: number,
): BoxConvertLocalResult {
  const row = rows.find((r) => r.id === id)
  if (!row) return { ok: false, message: `箱库存不存在: ${id}` }
  if (boxes <= 0 || boxes > row.qtyBoxes) {
    return { ok: false, message: `拆箱数量必须在 1..${row.qtyBoxes} 之间: ${boxes}` }
  }
  const next: BoxInventoryRecord = {
    ...row,
    qtyBoxes: row.qtyBoxes - boxes,
    status: row.qtyBoxes - boxes === 0 ? 'DEPLETED' : row.status,
  }
  return { ok: true, message: '拆箱转产品完成', row: next, convertedQty: boxes * row.qtyPerBox }
}

/** 选箱引导页面形状（与后端 BoxFrameSelection 逐字对齐 + mock 呈现用库位代码） */
export interface BoxFrameGuideRecord {
  kind: 'BOX_FRAME' | 'LOOSE_PRODUCT_GUIDANCE' | 'NONE'
  boxInventoryIds: number[]
  productLocationIds: number[]
  /** mock 呈现用库位代码（real 模式无库位目录回填时为空，页面回落数值 ID 呈现） */
  productLocationCodes: string[]
}

/**
 * 选箱引导本地规则（与 TransshipmentGuardService.selectBoxFrame 逐条对齐）：
 * 有可用箱库存 → BOX_FRAME（箱行 id 清单）；无箱但有散件可用 → LOOSE_
 * PRODUCT_GUIDANCE（有可用量的库位）；两者皆无 → NONE（两列皆空）。
 * 散件可用以正品可用口径判定（mock StockRecord.availableQty 即正品可用）。
 */
export function selectBoxFrameLocal(input: {
  boxes: BoxInventoryRecord[]
  stock: StockSummaryRecord | null
  stockLocationCode?: string
  stockLocationId?: number
}): BoxFrameGuideRecord {
  if (input.boxes.length > 0) {
    return {
      kind: 'BOX_FRAME',
      boxInventoryIds: input.boxes.map((b) => b.id),
      productLocationIds: [],
      productLocationCodes: [],
    }
  }
  if (input.stock && input.stock.positiveAvailable > 0) {
    return {
      kind: 'LOOSE_PRODUCT_GUIDANCE',
      boxInventoryIds: [],
      productLocationIds: input.stockLocationId !== undefined ? [input.stockLocationId] : [],
      productLocationCodes: input.stockLocationCode ? [input.stockLocationCode] : [],
    }
  }
  return { kind: 'NONE', boxInventoryIds: [], productLocationIds: [], productLocationCodes: [] }
}

// ---------------------------------------------------------------------------
// 库存调整 / 盘点单详情（waveCode 销项 + 库存调整/盘点详情接线包
// 2026-12-08；契约 WMS v1.0.13，后端 backend/README §36）：
// POST /api/wms/inventory/adjustments 即时生效、流水留痕（type=ADJUST）；
// GET /api/wms/inventory/adjustments 为调整记录（流水 ADJUST 子集）；
// GET /api/wms/inventory/stocktakes/{id} 回盘点单头 + 全部盘点行留痕
// （bookQty / countedQty / diffQty）。mock 模式以本地规则同文案运行。
// ---------------------------------------------------------------------------

/**
 * 可调整库存行（调整表单的行选择形状）：real 模式由库位库存列表
 * （GET /api/wms/inventory/location-stock 的 LocationStockRecord）供行；
 * mock 模式由 MOCK_ADJUSTABLE_ROWS 供行。hasTransactions 为「是否产生过
 * 流水」——无流水的幽灵行后端拒绝调整（守卫原文见 adjustInventoryLocal）。
 */
export interface AdjustableInventoryRow {
  id: number
  customerId: number
  customerCode: string
  warehouseId: number
  productId: number
  sku: string
  locationId: number
  locationCode: string
  batchNo: string | null
  /** 质量：POSITIVE 正品 / DEFECTIVE 次品（后端枚举名原文） */
  quality: string
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
  hasTransactions: boolean
}

/** LocationStockRecord → 调整行形状（real 模式：库位库存行均有账本流水） */
export function adjustableRowFromLocationStock(rec: LocationStockRecord): AdjustableInventoryRow {
  return {
    id: rec.id,
    customerId: rec.customerId,
    customerCode: rec.customerCode,
    warehouseId: rec.warehouseId,
    productId: rec.productId,
    sku: rec.sku,
    locationId: rec.locationId,
    locationCode: rec.locationCode,
    batchNo: rec.batchNo,
    quality: rec.quality,
    qtyTotal: rec.qtyTotal,
    qtyAvailable: rec.qtyAvailable,
    qtyLocked: rec.qtyLocked,
    hasTransactions: true,
  }
}

/**
 * 可调整行 mock 样例（与 MOCK_STOCK 同仓同客户保形：MUSEZIYING / 5PAE001；
 * 数值 ID 为 mock 呈现用，与 real 模式服务端 ID 不同源）。第 3 行为无流水
 * 幽灵行（数量全 0、无任何流水），供 mock 模式演示幽灵行守卫原文。
 */
export const MOCK_ADJUSTABLE_ROWS: AdjustableInventoryRow[] = [
  {
    id: 1,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: 101,
    locationCode: 'MUSEKW01',
    batchNo: '2026-12-04',
    quality: 'POSITIVE',
    qtyTotal: 7,
    qtyAvailable: 7,
    qtyLocked: 0,
    hasTransactions: true,
  },
  {
    id: 2,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: 102,
    locationCode: 'MUSEKW02',
    batchNo: '2026-12-04',
    quality: 'DEFECTIVE',
    qtyTotal: 1,
    qtyAvailable: 1,
    qtyLocked: 0,
    hasTransactions: true,
  },
  {
    id: 3,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    productId: 32,
    sku: 'MUSETESTSKU02-BIG',
    locationId: 101,
    locationCode: 'MUSEKW01',
    batchNo: null,
    quality: 'POSITIVE',
    qtyTotal: 0,
    qtyAvailable: 0,
    qtyLocked: 0,
    hasTransactions: false,
  },
]

/**
 * 调整记录 mock 样例（页面形状与库存流水同构 StockTransactionRecord，
 * type 恒 ADJUST；与 MOCK_ADJUSTABLE_ROWS 第 1 行账面对齐：调整前
 * 总量 8 → 调整 −1 → 7）。
 */
export const MOCK_INVENTORY_ADJUSTMENTS: StockTransactionRecord[] = [
  {
    id: 9001,
    inventoryId: 1,
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    productId: 31,
    sku: 'MUSETESTSKU01',
    type: 'ADJUST',
    docType: 'ADJUST',
    docNo: 'ADJ-MOCK-0001',
    deltaTotal: -1,
    deltaAvailable: -1,
    deltaLocked: 0,
    afterTotal: 7,
    afterAvailable: 7,
    afterLocked: 0,
    operator: '仓库主管',
    remark: null,
    occurredAtIso: '2026-12-07T02:30:00Z',
    warehouseLocalTime: '2026-12-07 10:30:00',
  },
]

export interface InventoryAdjustLocalResult {
  ok: boolean
  /** 失败时的错误码（与后端 ErrorCode 枚举名一致，页面以 [code] 前缀呈现） */
  code: 'VALIDATION_FAILED' | 'NOT_FOUND' | null
  /** 失败时为后端同源明示文案；成功时为完成文案 */
  message: string
  /** 调整后的行（成功时） */
  row?: AdjustableInventoryRow
  /** 本次调整落账的流水记录（成功时；docNo 省略时已按服务端同规则生成） */
  record?: StockTransactionRecord
}

/**
 * 库存调整本地规则（与 InventoryService.adjust 逐条对齐，守卫顺序同源）：
 * ① delta = 0 → VALIDATION_FAILED「调整量不可为 0」（先于行查找）；
 * ② 行不存在 → NOT_FOUND「库存行不存在: <id>」；
 * ③ 无流水幽灵行 → VALIDATION_FAILED「仅可调整产生过流水的库存（inventory=<id>）」；
 * ④ 可用 + delta < 0 → VALIDATION_FAILED「调整后可用库存为负（available=<n>, delta=<m>）」。
 * 成功：总量 / 可用同步 ±delta（锁定不动），落一条 ADJUST 流水；docNo 省略
 * 时按服务端规则生成 `ADJ-<行号>-<毫秒时间戳>`（nowMs 由调用方注入便于测试）。
 */
export function adjustInventoryLocal(
  rows: AdjustableInventoryRow[],
  input: { inventoryId: number; delta: number; docNo?: string | null },
  ctx: { operator: string; nowMs: number; nextRecordId: number },
): InventoryAdjustLocalResult {
  if (input.delta === 0) {
    return { ok: false, code: 'VALIDATION_FAILED', message: '调整量不可为 0' }
  }
  const row = rows.find((r) => r.id === input.inventoryId)
  if (!row) {
    return { ok: false, code: 'NOT_FOUND', message: `库存行不存在: ${input.inventoryId}` }
  }
  if (!row.hasTransactions) {
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: `仅可调整产生过流水的库存（inventory=${input.inventoryId}）`,
    }
  }
  if (row.qtyAvailable + input.delta < 0) {
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: `调整后可用库存为负（available=${row.qtyAvailable}, delta=${input.delta}）`,
    }
  }
  const next: AdjustableInventoryRow = {
    ...row,
    qtyTotal: row.qtyTotal + input.delta,
    qtyAvailable: row.qtyAvailable + input.delta,
  }
  const docNo = input.docNo?.trim() ? input.docNo.trim() : `ADJ-${row.id}-${ctx.nowMs}`
  const record: StockTransactionRecord = {
    id: ctx.nextRecordId,
    inventoryId: row.id,
    customerId: row.customerId,
    customerCode: row.customerCode,
    warehouseId: row.warehouseId,
    productId: row.productId,
    sku: row.sku,
    type: 'ADJUST',
    docType: 'ADJUST',
    docNo,
    deltaTotal: input.delta,
    deltaAvailable: input.delta,
    deltaLocked: 0,
    afterTotal: next.qtyTotal,
    afterAvailable: next.qtyAvailable,
    afterLocked: next.qtyLocked,
    operator: ctx.operator,
    remark: null,
    occurredAtIso: new Date(ctx.nowMs).toISOString(),
    warehouseLocalTime: null,
  }
  return { ok: true, code: null, message: '库存调整完成', row: next, record }
}

// ---------------------------------------------------------------------------
// 移库（D-49-01 修复 2026-12-12；契约 WMS 移库两段式，内核 TC-WP03-006/007）：
// POST /api/wms/inventory/transfers {fromInventoryId*, toLocationId*, qty*,
// docNo?} 创建即离源行进 IN_TRANSIT（在途量由移库单承载、不可锁定不双算），
// POST /{id}/complete 落目标库位行；目标质量由目标库区类型定死（次品区 →
// DEFECTIVE、其余 → POSITIVE，跨质量区移库即属性转换）；不收费，流水
// TRANSFER_OUT / TRANSFER_IN 两条。目标库位选择面只列启用库位且排除系统
// 虚拟位（Virtual_Location，TC-WP03-006 选择器腿口径）。mock 本地规则与
// InventoryService.createTransfer / completeTransfer 守卫同序同文案。
// ---------------------------------------------------------------------------

/** 移库单页面形状（与后端 TransferOrder 实体对齐 + 目录回填呈现字段） */
export interface TransferOrderRecord {
  id: number
  docNo: string | null
  fromInventoryId: number
  toLocationId: number | null
  /** 目标库位代码（目录回填；real 未命中回落数值 ID 串） */
  toLocationCode: string
  customerCode: string
  sku: string
  batchNo: string | null
  fromQuality: string
  toQuality: string
  qty: number
  /** IN_TRANSIT 在途 / COMPLETED 已完成 / CANCELLED 已取消（后端枚举名原文，§143） */
  status: string
  /** 创建时间（real 服务端回读；mock 本地生成时刻；滞留筛选口径） */
  createdAt?: string | null
}

/**
 * 目标库位可选口径（TC-WP03-006）：只列启用库位、排除系统虚拟位。
 * real 目录条目以 systemVirtual 标记、mock 库位以 system 标记，两形同判。
 */
export function isTransferTargetLocation(loc: {
  enabled: boolean
  systemVirtual?: boolean
  system?: boolean
}): boolean {
  return loc.enabled && !loc.systemVirtual && !loc.system
}

export interface InventoryTransferLocalResult {
  ok: boolean
  /** 失败时的错误码（与后端 ErrorCode 枚举名一致，页面以 [code] 前缀呈现） */
  code: 'VALIDATION_FAILED' | 'NOT_FOUND' | 'INSUFFICIENT_STOCK' | null
  message: string
  /** 移库后的全部库存行（成功时；源行已扣、目标行已落） */
  rows?: AdjustableInventoryRow[]
  /** 移库单（成功时，状态 COMPLETED——mock 同页串联创建 + 完成两段） */
  order?: TransferOrderRecord
}

/**
 * 移库本地规则（mock；与后端两段式净效果同口径）：守卫顺序对齐
 * createTransfer——① qty ≤ 0 → VALIDATION_FAILED「移库数量必须为正」；
 * ② 源行不存在 → NOT_FOUND「库存行不存在」；③ 可用不足 →
 * INSUFFICIENT_STOCK「源行可用库存不足」。成功：源行总量/可用扣 qty，
 * 目标同客户/产品/批次/目标质量行并入（无则新建行，locationId 取
 * ctx.nextRowId 派生占位——mock 行 ID 与 real 服务端 ID 不同源），
 * 总量守恒；目标质量由目标库区类型定死。
 */
export function transferInventoryLocal(
  rows: AdjustableInventoryRow[],
  input: {
    fromInventoryId: number
    toLocationCode: string
    /** 目标库区类型（real 目录 zoneType 枚举名 / mock 库区 type 中文，二形同判） */
    toZoneType: string
    qty: number
    docNo?: string | null
  },
  ctx: { nextOrderId: number; nextRowId: number; nowMs: number },
): InventoryTransferLocalResult {
  if (input.qty <= 0) {
    return { ok: false, code: 'VALIDATION_FAILED', message: `移库数量必须为正: ${input.qty}` }
  }
  const source = rows.find((r) => r.id === input.fromInventoryId)
  if (!source) {
    return { ok: false, code: 'NOT_FOUND', message: `库存行不存在: ${input.fromInventoryId}` }
  }
  if (source.qtyAvailable < input.qty) {
    return {
      ok: false,
      code: 'INSUFFICIENT_STOCK',
      message: `源行可用库存不足：可用 ${source.qtyAvailable}，需 ${input.qty}`,
    }
  }
  const toQuality =
    input.toZoneType === 'DEFECTIVE' || input.toZoneType === '次品区' ? 'DEFECTIVE' : 'POSITIVE'
  const nextRows = rows.map((r) =>
    r.id === source.id
      ? { ...r, qtyTotal: r.qtyTotal - input.qty, qtyAvailable: r.qtyAvailable - input.qty }
      : { ...r },
  )
  const targetIdx = nextRows.findIndex(
    (r) =>
      r.customerId === source.customerId &&
      r.productId === source.productId &&
      r.locationCode === input.toLocationCode &&
      r.batchNo === source.batchNo &&
      r.quality === toQuality,
  )
  if (targetIdx >= 0) {
    const t = nextRows[targetIdx]!
    nextRows[targetIdx] = {
      ...t,
      qtyTotal: t.qtyTotal + input.qty,
      qtyAvailable: t.qtyAvailable + input.qty,
    }
  } else {
    nextRows.push({
      id: ctx.nextRowId,
      customerId: source.customerId,
      customerCode: source.customerCode,
      warehouseId: source.warehouseId,
      productId: source.productId,
      sku: source.sku,
      locationId: ctx.nextRowId,
      locationCode: input.toLocationCode,
      batchNo: source.batchNo,
      quality: toQuality,
      qtyTotal: input.qty,
      qtyAvailable: input.qty,
      qtyLocked: 0,
      hasTransactions: true,
    })
  }
  const order: TransferOrderRecord = {
    id: ctx.nextOrderId,
    docNo: input.docNo?.trim() ? input.docNo.trim() : `TRF-${ctx.nowMs}`,
    fromInventoryId: source.id,
    toLocationId: null,
    toLocationCode: input.toLocationCode,
    customerCode: source.customerCode,
    sku: source.sku,
    batchNo: source.batchNo,
    fromQuality: source.quality,
    toQuality,
    qty: input.qty,
    status: 'COMPLETED',
    createdAt: new Date(ctx.nowMs).toISOString(),
  }
  return { ok: true, code: null, message: '移库完成', rows: nextRows, order }
}

/** 盘点行页面形状（与后端 StocktakeLine 实体逐字对齐；实盘 / 差异未提交时为 null） */
export interface StocktakeLineRecord {
  id: number
  stocktakeId: number
  inventoryId: number
  bookQty: number
  countedQty: number | null
  diffQty: number | null
}

/**
 * 盘点单单头页面形状（列表行粒度）：盘点单无独立单号字段，以 id 标识；
 * 范围类型 scopeType = PRODUCT 按产品 / LOCATION 按库位，
 * 状态 status = IN_PROGRESS / COMPLETED / CANCELLED（后端枚举名原文）。
 * 客户 / 仓库 / 产品 / 库位呈现字段由目录回填（real）或样例直带（mock）。
 */
export interface StocktakeSummaryRecord {
  id: number
  scopeType: string
  status: string
  customerId: number
  customerCode: string
  warehouseId: number
  warehouseCode: string
  productId: number | null
  sku: string | null
  locationId: number | null
  locationCode: string | null
  createdAtIso: string
}

/** 盘点单详情页面形状（单头 + 全部盘点行留痕） */
export interface StocktakeDetailRecord extends StocktakeSummaryRecord {
  lines: StocktakeLineRecord[]
}

/**
 * 盘点单 mock 样例（与 MOCK_STOCK 同仓同客户保形）：#1 已完成（两行，
 * 一行盘亏 −1 留痕）；#2 进行中（实盘 / 差异未落，呈现「—」）。
 */
export const MOCK_STOCKTAKES: StocktakeDetailRecord[] = [
  {
    id: 1,
    scopeType: 'PRODUCT',
    status: 'COMPLETED',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: null,
    locationCode: null,
    createdAtIso: '2026-12-06T01:00:00Z',
    lines: [
      { id: 1, stocktakeId: 1, inventoryId: 1, bookQty: 8, countedQty: 7, diffQty: -1 },
      { id: 2, stocktakeId: 1, inventoryId: 2, bookQty: 1, countedQty: 1, diffQty: 0 },
    ],
  },
  {
    id: 2,
    scopeType: 'LOCATION',
    status: 'IN_PROGRESS',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: null,
    sku: null,
    locationId: 101,
    locationCode: 'MUSEKW01',
    createdAtIso: '2026-12-07T03:00:00Z',
    lines: [{ id: 3, stocktakeId: 2, inventoryId: 1, bookQty: 7, countedQty: null, diffQty: null }],
  },
]

/** 盘点单详情本地查询（mock）：未命中回 null，页面按后端同文案呈现 NOT_FOUND */
export function stocktakeDetailLocal(
  stocktakes: StocktakeDetailRecord[],
  id: number,
): StocktakeDetailRecord | null {
  return stocktakes.find((s) => s.id === id) ?? null
}

/** 盘点单详情记录 → 单头记录（剥离行明细；列表呈现粒度） */
export function stocktakeSummaryOf(detail: StocktakeDetailRecord): StocktakeSummaryRecord {
  return {
    id: detail.id,
    scopeType: detail.scopeType,
    status: detail.status,
    customerId: detail.customerId,
    customerCode: detail.customerCode,
    warehouseId: detail.warehouseId,
    warehouseCode: detail.warehouseCode,
    productId: detail.productId,
    sku: detail.sku,
    locationId: detail.locationId,
    locationCode: detail.locationCode,
    createdAtIso: detail.createdAtIso,
  }
}

export interface StocktakeListLocalQuery {
  /** 仓库必填维度（与后端列表端点同口径：他仓单不出现） */
  warehouseId: number
  status?: string
  scopeType?: string
  customerId?: number
  /** 创建时间窗下界（ISO-8601 UTC，含界；与后端 createdAt >= from 同口径） */
  from?: string
  /** 创建时间窗上界（ISO-8601 UTC，含界；与后端 createdAt <= to 同口径） */
  to?: string
  /** 0 起页码（缺省 0） */
  page?: number
  /** 每页条数（缺省 50，与后端缺省同值） */
  size?: number
}

export interface StocktakeListLocalPage {
  items: StocktakeSummaryRecord[]
  total: number
  page: number
  size: number
}

/**
 * 盘点单列表本地查询（mock）：与后端 GET /api/wms/inventory/stocktakes
 * （InventoryQueryService.stocktakes + pageStocktakes JPQL）逐项同语义——
 * 仓库必填维度，status / scopeType / customerId 可选等值筛选，创建时间窗
 * [from, to] 双闭（时刻比较），按 id 降序服务端式分页，只回单头集
 * （行明细仍走详情）。本地集以详情记录承载，列表项剥离 lines 呈单头。
 */
export function listStocktakesLocal(
  stocktakes: StocktakeDetailRecord[],
  query: StocktakeListLocalQuery,
): StocktakeListLocalPage {
  const page = query.page ?? 0
  const size = query.size ?? 50
  const fromMs = query.from ? Date.parse(query.from) : null
  const toMs = query.to ? Date.parse(query.to) : null
  const filtered = stocktakes
    .filter((s) => s.warehouseId === query.warehouseId)
    .filter((s) => !query.status || s.status === query.status)
    .filter((s) => !query.scopeType || s.scopeType === query.scopeType)
    .filter((s) => query.customerId === undefined || s.customerId === query.customerId)
    .filter((s) => fromMs === null || Date.parse(s.createdAtIso) >= fromMs)
    .filter((s) => toMs === null || Date.parse(s.createdAtIso) <= toMs)
    .sort((a, b) => b.id - a.id)
  const items = filtered.slice(page * size, page * size + size).map(stocktakeSummaryOf)
  return { items, total: filtered.length, page, size }
}

export interface StocktakeLocalResult {
  ok: boolean
  /** 失败时的错误码（与后端 ErrorCode 枚举名一致，页面以 [code] 前缀呈现） */
  code: 'VALIDATION_FAILED' | 'ILLEGAL_STATE_TRANSITION' | null
  /** 失败时为后端同源明示文案；成功时为完成文案 */
  message: string
  /** 操作后的盘点单（成功时） */
  order?: StocktakeDetailRecord
  /** 提交落账后的库存行集（仅提交成功时；总量 / 可用同步 ±差异，锁定不动） */
  rows?: AdjustableInventoryRow[]
}

/**
 * 盘点发起本地规则（与 InventoryService.startStocktake 逐条同源，守卫顺序一致）：
 * ① 按产品缺 productId → VALIDATION_FAILED「按产品盘点必须给 productId」；
 *   按库位缺 locationId → VALIDATION_FAILED「按库位盘点必须给 locationId」；
 * ② 范围（客户 × 仓 × 产品 / 库位）内无库存行 → VALIDATION_FAILED「盘点范围内无库存」；
 * ③ 范围行已被进行中盘点冻结 → VALIDATION_FAILED「范围内已有进行中的盘点（inventory=<id>）」。
 * 成功：新单 IN_PROGRESS，行以发起时点总量快照为账面数（counted / diff 为 null）。
 * 呈现字段（客户 / 仓 / SKU / 库位代码）由调用方按目录回填注入 ctx。
 */
export function startStocktakeLocal(
  rows: AdjustableInventoryRow[],
  stocktakes: StocktakeDetailRecord[],
  input: {
    customerId: number
    warehouseId: number
    scopeType: string
    productId?: number | null
    locationId?: number | null
  },
  ctx: {
    nextId: number
    nextLineId: number
    customerCode: string
    warehouseCode: string
    sku: string | null
    locationCode: string | null
    nowIso: string
  },
): StocktakeLocalResult {
  if (
    input.scopeType === 'PRODUCT' &&
    (input.productId === undefined || input.productId === null)
  ) {
    return { ok: false, code: 'VALIDATION_FAILED', message: '按产品盘点必须给 productId' }
  }
  if (
    input.scopeType === 'LOCATION' &&
    (input.locationId === undefined || input.locationId === null)
  ) {
    return { ok: false, code: 'VALIDATION_FAILED', message: '按库位盘点必须给 locationId' }
  }
  const scopeRows = rows.filter(
    (r) =>
      r.customerId === input.customerId &&
      r.warehouseId === input.warehouseId &&
      (input.scopeType === 'PRODUCT'
        ? r.productId === input.productId
        : r.locationId === input.locationId),
  )
  if (scopeRows.length === 0) {
    return { ok: false, code: 'VALIDATION_FAILED', message: '盘点范围内无库存' }
  }
  const frozenIds = new Set(
    stocktakes
      .filter((s) => s.status === 'IN_PROGRESS')
      .flatMap((s) => s.lines.map((l) => l.inventoryId)),
  )
  const overlap = scopeRows.find((r) => frozenIds.has(r.id))
  if (overlap) {
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: `范围内已有进行中的盘点（inventory=${overlap.id}）`,
    }
  }
  const order: StocktakeDetailRecord = {
    id: ctx.nextId,
    scopeType: input.scopeType,
    status: 'IN_PROGRESS',
    customerId: input.customerId,
    customerCode: ctx.customerCode,
    warehouseId: input.warehouseId,
    warehouseCode: ctx.warehouseCode,
    productId: input.scopeType === 'PRODUCT' ? (input.productId ?? null) : null,
    sku: input.scopeType === 'PRODUCT' ? ctx.sku : null,
    locationId: input.scopeType === 'LOCATION' ? (input.locationId ?? null) : null,
    locationCode: input.scopeType === 'LOCATION' ? ctx.locationCode : null,
    createdAtIso: ctx.nowIso,
    lines: scopeRows.map((r, i) => ({
      id: ctx.nextLineId + i,
      stocktakeId: ctx.nextId,
      inventoryId: r.id,
      bookQty: r.qtyTotal,
      countedQty: null,
      diffQty: null,
    })),
  }
  return { ok: true, code: null, message: '盘点已发起', order }
}

/**
 * 盘点提交本地规则（与 InventoryService.submitStocktake 逐条同源）：
 * ① 非进行中 → ILLEGAL_STATE_TRANSITION「只有进行中的盘点单可提交，当前状态: <status>」；
 * ② 任一行缺实盘数 / 实盘为负 → VALIDATION_FAILED「缺合法实盘数（inventory=<id>）」
 *   （全行必填报销，后端逐行校验、事务回滚——本地先全量校验再落账，净效果一致）；
 * ③ D0002：盘亏超过可用量（被锁定占用）→ VALIDATION_FAILED
 *   「盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=<id>）」，
 *   页面只呈现后端 / 本地同源原文，不本地推演替代口径。
 * 成功：差异即时落账（行总量 / 可用 ±差异、锁定不动），行落 counted / diff，
 * 单状态 COMPLETED（提交即落账，无独立审核 / 过账环节）。
 */
export function submitStocktakeLocal(
  rows: AdjustableInventoryRow[],
  order: StocktakeDetailRecord,
  countedByInventoryId: Record<number, number | undefined>,
): StocktakeLocalResult {
  if (order.status !== 'IN_PROGRESS') {
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: `只有进行中的盘点单可提交，当前状态: ${order.status}`,
    }
  }
  const diffs = new Map<number, number>()
  for (const line of order.lines) {
    const counted = countedByInventoryId[line.inventoryId]
    if (counted === undefined || counted === null || counted < 0) {
      return {
        ok: false,
        code: 'VALIDATION_FAILED',
        message: `缺合法实盘数（inventory=${line.inventoryId}）`,
      }
    }
    const row = rows.find((r) => r.id === line.inventoryId)
    if (!row) {
      return {
        ok: false,
        code: 'VALIDATION_FAILED',
        message: `缺合法实盘数（inventory=${line.inventoryId}）`,
      }
    }
    const diff = counted - line.bookQty
    if (row.qtyAvailable + diff < 0) {
      return {
        ok: false,
        code: 'VALIDATION_FAILED',
        message: `盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=${row.id}）`,
      }
    }
    diffs.set(line.inventoryId, diff)
  }
  const nextRows = rows.map((r) => {
    const diff = diffs.get(r.id)
    return diff === undefined || diff === 0
      ? r
      : { ...r, qtyTotal: r.qtyTotal + diff, qtyAvailable: r.qtyAvailable + diff }
  })
  const nextOrder: StocktakeDetailRecord = {
    ...order,
    status: 'COMPLETED',
    lines: order.lines.map((l) => ({
      ...l,
      countedQty: countedByInventoryId[l.inventoryId] ?? null,
      diffQty: diffs.get(l.inventoryId) ?? 0,
    })),
  }
  return { ok: true, code: null, message: '盘点提交完成', order: nextOrder, rows: nextRows }
}

/**
 * 盘点取消本地规则（与 InventoryService.cancelStocktake 同源）：非进行中 →
 * ILLEGAL_STATE_TRANSITION「只有进行中的盘点单可取消，当前状态: <status>」；
 * 成功落 CANCELLED（解冻不落账，行量不变）。
 */
export function cancelStocktakeLocal(order: StocktakeDetailRecord): StocktakeLocalResult {
  if (order.status !== 'IN_PROGRESS') {
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: `只有进行中的盘点单可取消，当前状态: ${order.status}`,
    }
  }
  return {
    ok: true,
    code: null,
    message: '盘点已取消',
    order: { ...order, status: 'CANCELLED' },
  }
}

// ---------------------------------------------------------------------------
// OMP 运维处置 mock 样例与本地规则（完成取消 / 认领到期手动触发）
// ---------------------------------------------------------------------------

/**
 * 运维处置 · 取消中入库单 mock 样例（状态 cancelling = 后端 CANCELLING；
 * 前端入库状态机六态外状态，与 INBOUND_STATUS_FROM_API 的回落口径一致，
 * 页面标签层原文呈现）。real 模式无 OMP 入库单列表端点（契约只有
 * {id}/complete-cancel 动作端点），列表缺口如实登记于 frontend/README §19。
 */
export const MOCK_OPS_INBOUND_ORDERS: InboundOrderRecord[] = [
  {
    code: 'PO2612070011',
    customerCode: '5PAE002',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-OPS-CXL-1',
    boxMark: 'OPS-CXL-1',
    expectedArrivalDate: '2026-12-09',
    status: 'cancelling',
    lines: [],
    createdAtIso: '2026-12-07T01:00:00Z',
    preCharge: false,
    loadingType: null,
  },
  {
    code: 'PO2612070012',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    trackingNo: 'MUSETEST-OPS-CXL-2',
    boxMark: 'OPS-CXL-2',
    expectedArrivalDate: '2026-12-10',
    status: 'cancelling',
    lines: [],
    createdAtIso: '2026-12-07T02:00:00Z',
    preCharge: false,
    loadingType: null,
  },
]

export interface CompleteCancelLocalResult {
  ok: boolean
  /** 失败时为后端同源明示文案（页面以 [ILLEGAL_STATE_TRANSITION] 前缀呈现） */
  message: string
  order?: InboundOrderRecord
}

/**
 * 完成取消本地规则（与 InboundService.completeCancel 对齐）：仅 CANCELLING
 * 可完成、落终态 CANCELLED；其余状态回「入库单处于「{状态标签}」状态，
 * 不可完成取消」（状态标签与后端 STATUS_LABEL 同口径，此处收口已知三态）。
 */
export function completeCancelLocal(order: InboundOrderRecord): CompleteCancelLocalResult {
  if (order.status !== 'cancelling') {
    const label =
      { cancelling: '取消中', cancelled: '已取消', completed: '已完成' }[order.status] ??
      order.status
    return { ok: false, message: `入库单处于「${label}」状态，不可完成取消` }
  }
  return { ok: true, message: '已完成取消', order: { ...order, status: 'cancelled' } }
}

/**
 * 运维处置 · 认领到期 mock 补充样例：一条已过失效日的待认领单（与后端
 * 真服务抽验「失效日 = 仓时区昨日」同形态），使 mock 手动触发首跑有
 * expiredCount = 1 的保形呈现；MOCK_CLAIMS 两单在演示时点均未到期。
 */
export const MOCK_OPS_EXPIRED_CLAIM: ClaimRecord = {
  code: 'IC2611280ZZ',
  trackingNo: 'MUSETEST-CLAIM-OPS-EXPIRED',
  opType: '直接创建',
  customerCode: '5PAE001',
  expiryDate: '2026-12-01',
  stagingLocationCode: 'MUSEKW01',
  status: 'pending',
  createdDate: '2026-11-01',
  remark: '无预报包裹，失效日已过（运维触发演示样例）',
  imageCount: 1,
  warehouseCode: 'MUSEZIYING',
}

/**
 * 认领到期手动触发本地规则（与 ClaimService.expireClaims 口径一致）：
 * 仅待认领（pending）且仓库时区今日已过失效日的单据落到期；返回本次
 * 到期单号清单（计数即 expiredCount），已到期单重复触发不再计数。
 */
export function claimExpiryRunLocal(
  claims: ClaimRecord[],
  alreadyExpiredCodes: ReadonlySet<string>,
  nowIso: string,
  warehouseTimeZone: string,
): string[] {
  return claims
    .filter(
      (c) =>
        !alreadyExpiredCodes.has(c.code) &&
        claimEffectiveStatus(c, nowIso, warehouseTimeZone) === 'expired',
    )
    .map((c) => c.code)
}

// ---------------------------------------------------------------------------
// 换标作业记录（TC-WP07-013 落点包）：本地规则与后端 RelabelWorkService
// 逐条同源——建单守卫（退件单须已结束清点、正品部分未处理、计划件数
// 1 ~ 清点正品数、同行唯一未完成作业）、状态机（待处理 → 待拣货 →
// 处理中 → 已处理）、完成录实际件数（0 = 核销完成、不构成计费凭证）。
// 记录形状与后端 RelabelWorkRecord 实体 / api.ts RelabelWorkRecordDto 一致。
// ---------------------------------------------------------------------------

export type RelabelWorkStatusLocal = 'PENDING' | 'TO_PICK' | 'PROCESSING' | 'COMPLETED'

export interface RelabelWorkRecordLocal {
  id: number
  docNo: string
  returnOrderId: number
  returnLineId: number
  customerId: number
  warehouseId: number
  productId: number
  newFnsku: string | null
  newFnskuBarcode: string | null
  plannedQty: number
  completedQty: number
  status: RelabelWorkStatusLocal
  createdBy: string | null
  updatedBy: string | null
  createdAt: string
  updatedAt: string
}

export interface RelabelWorkLocalResult {
  ok: boolean
  /** 失败时的错误码（与 real 模式 ApiError 同形呈现 `[code] message`） */
  code: 'NOT_FOUND' | 'ILLEGAL_STATE_TRANSITION' | 'VALIDATION_FAILED' | null
  message: string
  record: RelabelWorkRecordLocal | null
}

const RELABEL_STATUS_LABEL: Record<RelabelWorkStatusLocal, string> = {
  PENDING: '待处理',
  TO_PICK: '待拣货',
  PROCESSING: '处理中',
  COMPLETED: '已处理',
}

/** 作业状态中文名（页签/列表呈现与后端原文一致） */
export function relabelWorkStatusLabel(status: RelabelWorkStatusLocal): string {
  return RELABEL_STATUS_LABEL[status]
}

/**
 * 换标服务页 mock 种子（仅供换标页 mock 模式与页面测试，不进全局演示
 * 基线）：演示仓 MUSEZIYING（id 1）两条——退件单 501 行 5011 一条处理中
 * （计划 2 件）、退件单 504 行 5041 一条已处理（计划/实际 3 件，计费
 * 凭证样例）；另演示客户二（id 8）一条待处理，钉 OMS 客户定界不出现。
 */
export const MOCK_RELABEL_WORK_RECORDS: RelabelWorkRecordLocal[] = [
  {
    id: 9001,
    docNo: 'FRST00009001',
    returnOrderId: 501,
    returnLineId: 5011,
    customerId: 7,
    warehouseId: 1,
    productId: 31,
    newFnsku: 'X002RELABEL1',
    newFnskuBarcode: 'X002RELABEL1',
    plannedQty: 2,
    completedQty: 0,
    status: 'PROCESSING',
    createdBy: 'wms-admin',
    updatedBy: 'wms-admin',
    createdAt: '2026-12-08T03:00:00Z',
    updatedAt: '2026-12-08T03:30:00Z',
  },
  {
    id: 9002,
    docNo: 'FRST00009002',
    returnOrderId: 504,
    returnLineId: 5041,
    customerId: 7,
    warehouseId: 1,
    productId: 31,
    newFnsku: 'X002RELABEL2',
    newFnskuBarcode: 'X002RELABEL2',
    plannedQty: 3,
    completedQty: 3,
    status: 'COMPLETED',
    createdBy: 'wms-admin',
    updatedBy: 'wms-admin',
    createdAt: '2026-12-07T03:00:00Z',
    updatedAt: '2026-12-07T05:00:00Z',
  },
  {
    id: 9003,
    docNo: 'FRST00009003',
    returnOrderId: 505,
    returnLineId: 5051,
    customerId: 8,
    warehouseId: 1,
    productId: 32,
    newFnsku: null,
    newFnskuBarcode: null,
    plannedQty: 1,
    completedQty: 0,
    status: 'PENDING',
    createdBy: 'wms-admin',
    updatedBy: 'wms-admin',
    createdAt: '2026-12-08T04:00:00Z',
    updatedAt: '2026-12-08T04:00:00Z',
  },
]

/** WMS 队列（按仓库列，status 省略 = 全部；id 升序，与后端队列口径一致） */
export function listWmsRelabelWorkRecordsLocal(
  records: RelabelWorkRecordLocal[],
  warehouseId: number,
  status?: RelabelWorkStatusLocal,
): RelabelWorkRecordLocal[] {
  return records
    .filter((r) => r.warehouseId === warehouseId && (status == null || r.status === status))
    .slice()
    .sort((a, b) => a.id - b.id)
}

/** 按退件单回查（id 升序） */
export function listRelabelWorkRecordsByReturnOrderLocal(
  records: RelabelWorkRecordLocal[],
  returnOrderId: number,
): RelabelWorkRecordLocal[] {
  return records
    .filter((r) => r.returnOrderId === returnOrderId)
    .slice()
    .sort((a, b) => a.id - b.id)
}

/** 该行是否存在未完成换标作业（正品上架守卫，与后端 hasOpenRecordForLine 同源） */
export function hasOpenRelabelWorkForLineLocal(
  records: RelabelWorkRecordLocal[],
  returnLineId: number,
): boolean {
  return records.some((r) => r.returnLineId === returnLineId && r.status !== 'COMPLETED')
}

/** 已完成记录的实际换标件数合计（计费触发量；与后端 actualRelabeledQty 同源） */
export function relabelActualQtyLocal(
  records: RelabelWorkRecordLocal[],
  returnOrderId: number,
): number {
  return records
    .filter((r) => r.returnOrderId === returnOrderId && r.status === 'COMPLETED')
    .reduce((sum, r) => sum + r.completedQty, 0)
}

export interface CreateRelabelWorkLocalInput {
  order: ReturnOrderPageRecord
  lineId: number
  customerId: number
  warehouseId: number
  plannedQty: number
  newFnsku?: string | null
  newFnskuBarcode?: string | null
  /** 新记录 id 与任务号（调用方按本地集生成，保持纯函数可测） */
  nextId: number
  docNo: string
  nowIso: string
}

/**
 * 建立换标作业记录（本地规则，与 RelabelWorkService.create 逐条同源）：
 * 退件单须已结束清点（COUNTED）；行须属单且正品部分未处理；计划件数
 * 1 ~ 清点正品数；同行同时只许一张未完成作业。成功回新记录（PENDING）。
 */
export function createRelabelWorkRecordLocal(
  records: RelabelWorkRecordLocal[],
  input: CreateRelabelWorkLocalInput,
): RelabelWorkLocalResult {
  const { order, lineId } = input
  if (order.status !== 'COUNTED')
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '退件单未完成清点，不可建立换标作业',
      record: null,
    }
  const line = order.lines.find((l) => l.id === lineId)
  if (!line)
    return { ok: false, code: 'NOT_FOUND', message: `退件行不存在: ${lineId}`, record: null }
  if (line.goodProcessed)
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '该行正品已上架处置，不可再建立换标作业',
      record: null,
    }
  if (!Number.isInteger(input.plannedQty) || input.plannedQty < 1)
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '计划换标件数必须大于 0',
      record: null,
    }
  if (input.plannedQty > line.countedGoodQty)
    return {
      ok: false,
      code: 'VALIDATION_FAILED',
      message: `计划换标件数不得超过清点正品数 ${line.countedGoodQty}`,
      record: null,
    }
  if (hasOpenRelabelWorkForLineLocal(records, lineId))
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '该行已有未完成的换标作业记录',
      record: null,
    }
  const record: RelabelWorkRecordLocal = {
    id: input.nextId,
    docNo: input.docNo,
    returnOrderId: order.id,
    returnLineId: lineId,
    customerId: input.customerId,
    warehouseId: input.warehouseId,
    productId: line.productId,
    newFnsku: input.newFnsku?.trim() ? input.newFnsku.trim() : null,
    newFnskuBarcode: input.newFnskuBarcode?.trim() ? input.newFnskuBarcode.trim() : null,
    plannedQty: input.plannedQty,
    completedQty: 0,
    status: 'PENDING',
    createdBy: 'wms-admin',
    updatedBy: 'wms-admin',
    createdAt: input.nowIso,
    updatedAt: input.nowIso,
  }
  return { ok: true, code: null, message: `换标作业 ${record.docNo} 已建立`, record }
}

function relabelTransitionLocal(
  records: RelabelWorkRecordLocal[],
  id: number,
  from: RelabelWorkStatusLocal,
  to: RelabelWorkStatusLocal,
  nowIso: string,
  wrongStateMessage: string,
  completedQty?: number,
): RelabelWorkLocalResult {
  const found = records.find((r) => r.id === id)
  if (!found)
    return { ok: false, code: 'NOT_FOUND', message: `换标作业记录不存在: ${id}`, record: null }
  if (found.status !== from)
    return {
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: wrongStateMessage,
      record: null,
    }
  if (to === 'COMPLETED') {
    if (
      completedQty == null ||
      !Number.isInteger(completedQty) ||
      completedQty < 0 ||
      completedQty > found.plannedQty
    )
      return {
        ok: false,
        code: 'VALIDATION_FAILED',
        message: `实际换标件数须在 0 ~ 计划件数 ${found.plannedQty} 之间`,
        record: null,
      }
  }
  const record: RelabelWorkRecordLocal = {
    ...found,
    status: to,
    completedQty: to === 'COMPLETED' ? (completedQty as number) : found.completedQty,
    updatedAt: nowIso,
  }
  return { ok: true, code: null, message: `换标作业 ${found.docNo} 已更新`, record }
}

/** 确认并开始处理（待处理 → 待拣货；与后端 start 同源） */
export function startRelabelWorkLocal(
  records: RelabelWorkRecordLocal[],
  id: number,
  nowIso: string,
): RelabelWorkLocalResult {
  return relabelTransitionLocal(
    records,
    id,
    'PENDING',
    'TO_PICK',
    nowIso,
    '只有待处理的换标作业可开始处理',
  )
}

/** 拣货确认（待拣货 → 处理中；与后端 pick 同源） */
export function pickRelabelWorkLocal(
  records: RelabelWorkRecordLocal[],
  id: number,
  nowIso: string,
): RelabelWorkLocalResult {
  return relabelTransitionLocal(
    records,
    id,
    'TO_PICK',
    'PROCESSING',
    nowIso,
    '只有待拣货的换标作业可确认拣货',
  )
}

/** 完成换标作业（处理中 → 已处理，录实际件数；0 = 核销完成、不构成计费凭证） */
export function completeRelabelWorkLocal(
  records: RelabelWorkRecordLocal[],
  id: number,
  completedQty: number,
  nowIso: string,
): RelabelWorkLocalResult {
  return relabelTransitionLocal(
    records,
    id,
    'PROCESSING',
    'COMPLETED',
    nowIso,
    '只有处理中的换标作业可完成',
    completedQty,
  )
}

/** OMS 列表（客户维度只读：只回本客户记录，id 降序，与后端读面同源） */
export function listOmsRelabelWorkRecordsLocal(
  records: RelabelWorkRecordLocal[],
  customerId: number,
): RelabelWorkRecordLocal[] {
  return records
    .filter((r) => r.customerId === customerId)
    .slice()
    .sort((a, b) => b.id - a.id)
}

/** OMS 详情（客户维度只读：他人记录回 null，不泄露存在性） */
export function getOmsRelabelWorkRecordLocal(
  records: RelabelWorkRecordLocal[],
  customerId: number,
  id: number,
): RelabelWorkRecordLocal | null {
  return records.find((r) => r.id === id && r.customerId === customerId) ?? null
}
