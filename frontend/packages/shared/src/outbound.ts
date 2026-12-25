import { MOCK_PRODUCTS, MOCK_CUSTOMERS, type CustomerRecord } from './masterdata'
import { MOCK_STOCK, customerStockRows, type StockRecord } from './inbound'
import {
  MOCK_CHANNELS,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_FUEL_RULES,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  bandPriceFor,
  matchZone,
  trialFreight,
  trialOperationFees,
  type Freight,
  type TrialResult,
} from './pricing'
import { moneyToMicro, sumMoney } from './money'
import { LB_TO_KG, volumetricWeightKg, volumetricWeightLb } from './units'

/**
 * 出库链共享口径（第 4 波）：OMS 建单/提交、异常落点、WMS 波次/拣货/复核/称重打包/
 * 快捷出库、截单与回库上架、OMS 首页仪表盘。
 * 字段名与错误码对齐 contracts v1.0.1（oms/wms.openapi.yaml）与后端已落口径
 * （WP-05 §9 / WP-06 §12 / WP-09 §13）：页面只呈现与调用本模块，不散写口径。
 */

// ---------------------------------------------------------------------------
// 数据契约（字段名对齐契约 OutboundCreate / SubmitResult / OMS 视图）
// ---------------------------------------------------------------------------

/** 契约 channelType 枚举 */
export type ChannelTypeCode = 'WAREHOUSE_LABEL' | 'UPLOAD_LABEL' | 'NO_SERVICE'
/** 契约 addressType 枚举：区分型附加费的计费依据（TC-WP08-024 触发源） */
export type AddressType = 'RESIDENTIAL' | 'COMMERCIAL'

export type OmsOutboundStatus =
  'draft' | 'pending_submit' | 'warehouse_processing' | 'exception' | 'shipped' | 'cancelled'

export type WmsOutboundStatus =
  'pending' | 'picking' | 'pending_review' | 'pending_outbound' | 'shipped'

export type InterceptionStatus = 'NONE' | 'REQUESTED'
/** 截单阶段快照（后端 InterceptionService 口径：发起时按 WMS 状态定格） */
export type InterceptionStage = 'PRE_WAVE' | 'IN_WAVE' | 'PICKED' | 'PACKED'

export interface OutboundLineRecord {
  sku: string
  qty: number
  /** 已锁定量：提交校验通过后才锁定（F1 先校验后锁定）；校验失败恒为 0 */
  lockedQty: number
}

export interface OutboundParcelRecord {
  parcelNo: number
  weightKg: number | null
  lengthCm: number | null
  widthCm: number | null
  heightCm: number | null
  /** 物流跟踪号（详情端点 DTO 有此字段；本地作业流未回填时缺省） */
  trackingNo?: string | null
  /** 分区：出库完成时定格（§9.2 分区出库即定，不学领星先「-」后补填） */
  zone: string | null
  status: 'pending' | 'shipped' | 'removed'
}

export interface OutboundOrderRecord {
  id: number
  code: string
  customerCode: string
  warehouseCode: string
  channelCode: string
  channelType: ChannelTypeCode
  recipientName: string
  recipientCountry: string
  recipientState: string
  recipientCity: string
  recipientAddress: string
  recipientZip: string
  addressType: AddressType | null
  currency: string
  labelFileRef: string | null
  lines: OutboundLineRecord[]
  omsStatus: OmsOutboundStatus
  wmsStatus: WmsOutboundStatus | null
  interceptionStatus: InterceptionStatus
  waveCode: string | null
  parcels: OutboundParcelRecord[]
  /** 复核标记：包裹复核与复核/验货两路写同一字段（TC-WP05-006） */
  reviewed: boolean
  reviewedQty: number
  /** 称重录入的实重（kg）；计费重 = max(称重值, 体积重) */
  weighedWeightKg: number | null
  /** 出库定格分区（订单级呈现与已出库列表） */
  zone: string | null
  /** 最近一次试算金额（6 位规范字符串）；提交门槛与出库费用同源 */
  trialAmount: string | null
  feeAmount: string | null
  feeDocCode: string | null
  /** 波次内标记异常（确认）后的挂起标记：锁定保留、移出波次（TC-WP05-005） */
  abnormalHold: boolean
  createdAtIso: string
  /**
   * 详情异常记录（盘点 A18）：OMS 详情 exceptions[] 映射入记录（含已出清全量）；
   * 列表行未拉详情时缺省 undefined（与「详情已拉、无异常」空数组区分）。
   */
  exceptions?: OutboundExceptionRecord[]
  /** 多仓选仓留痕（D0018）：比较承运商/选中 zone/候选留痕；未启用选仓为 null */
  routingCarrier: string | null
  routingZone: number | null
  routingTrace: string | null
}

export interface OutboundExceptionRecord {
  id: string
  outboundCode: string
  customerCode: string
  /** 分区称重校验 / BALANCE_NEGATIVE / ORDER_LIMIT_EXCEEDED / 波次确认异常 */
  type: string
  reason: string
  status: 'OPEN' | 'RESOLVED' | 'CANCELLED'
  omsVisible: boolean
  createdAtIso: string
}

export interface InterceptionRequestRecord {
  id: string
  outboundCode: string
  customerCode: string
  warehouseCode: string
  stage: InterceptionStage
  /** CANCELLED = 截单中异常处置释放取消同事务收口终态（backend §142，契约 WMS v1.0.29） */
  status: 'REQUESTED' | 'COMPLETED' | 'REJECTED' | 'CANCELLED'
  completionMode: 'DIRECT_CANCEL' | 'RETURN_TO_STOCK' | null
  rejectReason: string | null
  returnToStockDocNo: string | null
  createdAtIso: string
}

export interface ReturnToStockLine {
  sku: string
  qty: number
  /** 回库库位 = 原锁定库位（截单闭环：货必须落回物理库位） */
  locationCode: string
}

export interface ReturnToStockRecord {
  code: string
  interceptionId: string
  outboundCode: string
  lines: ReturnToStockLine[]
  status: 'COMPLETED'
}

export interface WaveRecord {
  code: string
  warehouseCode: string
  /** 手工波次规则名为 null 属正常（TC-WP05-004） */
  ruleName: string | null
  orderCodes: string[]
  /** real 服务端波内订单数（真列表面 orderCount，空波次 0；mock 缺省以 orderCodes 计） */
  orderCount?: number
  status: 'picking' | 'picking_done' | 'dissolved'
  picker: string | null
}

export interface WaveRule {
  name: string
  capacity: number
  /** 不足量单独成波开关：关时候选 < 上限不成波且须报真实原因（TC-WP05-003） */
  allowPartial: boolean
}

// ---------------------------------------------------------------------------
// 基础口径：可选产品 / 可下单金额 / 脱敏 / 计费重
// ---------------------------------------------------------------------------

/**
 * OMS 出库选品口径（TC-WP05-002 / TC-WP10-004）：只列有可用库存的 SKU；
 * 可用量取正品可用（次品量在 defectiveQty 独立列、不进可用），次品不可被选中。
 */
export function outboundSelectableProducts(
  customerCode: string,
  warehouseCode: string,
  stock: StockRecord[] = MOCK_STOCK,
) {
  return customerStockRows(customerCode, undefined, stock).filter(
    (r) => r.warehouseCode === warehouseCode && r.availableQty > 0,
  )
}

/** 可用库存查询（指定客户/仓库/SKU），无记录为 0 */
export function availableQtyOf(
  customerCode: string,
  warehouseCode: string,
  sku: string,
  stock: StockRecord[] = MOCK_STOCK,
): number {
  return (
    stock.find(
      (s) => s.customerCode === customerCode && s.warehouseCode === warehouseCode && s.sku === sku,
    )?.availableQty ?? 0
  )
}

/** 可下单金额 = 余额 + 未过期授信（按单据币种；D0007 门槛与 WP-09 台账同口径） */
export function orderableAmount(customer: CustomerRecord, currency = 'USD'): string {
  const balance = customer.balances[currency] ?? '0'
  const creditValid =
    customer.creditExpiry === null || customer.creditExpiry >= new Date().toISOString().slice(0, 10)
  return sumMoney([balance, creditValid ? customer.creditLimit : '0'])
}

function moneyGt(a: string, b: string): boolean {
  return moneyToMicro(a) > moneyToMicro(b)
}
function moneyLt(a: string, b: string): boolean {
  return moneyToMicro(a) < moneyToMicro(b)
}

/** OMS 详情收件信息脱敏（姓名保留首字、地址保留前段，规格 #25） */
export function maskRecipientName(name: string): string {
  if (!name) return ''
  return `${name.slice(0, 1)}***`
}
export function maskRecipientAddress(address: string): string {
  if (address.length <= 6) return '***'
  return `${address.slice(0, 6)}***`
}

/** 渠道绑定的物流费（无绑定返回 null，如上传面单渠道不做分区/称重校验） */
export function freightForChannel(channelCode: string): Freight | null {
  const channel = MOCK_CHANNELS.find((c) => c.code === channelCode)
  if (!channel?.freightId) return null
  return MOCK_FREIGHTS.find((f) => f.id === channel.freightId) ?? null
}

/** 单件体积重（kg）：按渠道物流费单位制换算（英制 in³/除数 → lb → kg；公制 cm³/除数 → kg） */
function pieceVolumetricKg(order: OutboundOrderRecord, sku: string): number {
  const p = MOCK_PRODUCTS.find((x) => x.sku === sku && x.customerCode === order.customerCode)
  if (!p) return 0
  const freight = freightForChannel(order.channelCode)
  if (!freight) return volumetricWeightKg(p.lengthCm, p.widthCm, p.heightCm)
  if (freight.unit === 'lb') {
    return (
      volumetricWeightLb(p.lengthCm / 2.54, p.widthCm / 2.54, p.heightCm / 2.54, freight.divisor) *
      LB_TO_KG
    )
  }
  return volumetricWeightKg(p.lengthCm, p.widthCm, p.heightCm, freight.divisor)
}

/** 订单计费重（kg 口径换算）：Σ max(实重, 体积重) × 成单量（后端校验同口径） */
export function orderBillingWeightKg(order: OutboundOrderRecord): number {
  let total = 0
  for (const line of order.lines) {
    const p = MOCK_PRODUCTS.find((x) => x.sku === line.sku && x.customerCode === order.customerCode)
    if (!p) continue
    total += Math.max(p.weightKg, pieceVolumetricKg(order, line.sku)) * line.qty
  }
  return total
}

/** 订单体积重合计（kg）：Σ 体积重 × 件数（称重计费重取大的一侧） */
export function orderVolumetricWeightKg(order: OutboundOrderRecord): number {
  let total = 0
  for (const line of order.lines) total += pieceVolumetricKg(order, line.sku) * line.qty
  return total
}

// ---------------------------------------------------------------------------
// 提交链（契约 SubmitResult）：截断确认 → 校验落点 → D0007 试算门槛 → 锁定
// ---------------------------------------------------------------------------

export interface TruncationNotice {
  sku: string
  requestedQty: number
  availableQty: number
}

export type SubmitOutcome =
  'SUBMITTED' | 'TRUNCATION_CONFIRMATION_REQUIRED' | 'VALIDATION_FAILED_ABNORMAL' | 'ERROR'

export interface SubmitResult {
  outcome: SubmitOutcome
  /** 错误码（契约 Error）：ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED / INSUFFICIENT_STOCK */
  errorCode: string | null
  message: string
  truncations: TruncationNotice[]
  order: OutboundOrderRecord
  exception: OutboundExceptionRecord | null
}

/** 分区/称重校验（F1：校验在锁定之前，只读判定）：失败返回原因，成功返回 null */
export function validateOutboundDestination(order: OutboundOrderRecord): string | null {
  const freight = freightForChannel(order.channelCode)
  if (!freight) return null
  const scheme = MOCK_ZONE_SCHEMES.find((s) => s.id === freight.zoneSchemeId)
  if (!scheme) return null
  const match = matchZone(scheme, order.recipientCountry, order.recipientZip)
  if (!match) return '分区称重校验：收件邮编超出物流渠道的分区范围'
  const billingWeight = orderBillingWeightKg(order)
  const weightInFreightUnit = freight.unit === 'lb' ? billingWeight / LB_TO_KG : billingWeight
  if (bandPriceFor(freight, match.row.zone, weightInFreightUnit) === null) {
    return '分区称重校验：计费重超出物流渠道的重量段范围'
  }
  return null
}

export interface SubmitContext {
  customer: CustomerRecord
  /** 与实扣同源的试算金额（6 位规范字符串），由页面经 pricing 试算函数算得 */
  trialAmount: string
  confirmTruncation?: boolean
  stock?: StockRecord[]
}

/**
 * 提交出库单（规格 §5.2 + D0007）：
 * ① 超量 → 不成单不锁定，返回逐行双值明示待客户确认（TC-WP05-001）；
 * ② 分区/称重校验失败 → 落 OMS 异常单、**不锁定库存**（F1 / TC-WP06-001/002）；
 * ③ 试算门槛：可下单须覆盖试算（ORDERABLE_INSUFFICIENT）、试算不得超限制下单金额
 *    （ORDER_LIMIT_EXCEEDED），均明示两金额拦截（TC-WP06-003/004/005）；
 * ④ 通过 → 逐行锁定、OMS/WMS 双状态同步推进（秒级一致，不学领星滞后）。
 */
export function submitOutbound(order: OutboundOrderRecord, ctx: SubmitContext): SubmitResult {
  const stock = ctx.stock ?? MOCK_STOCK
  // ① 截断确认协议
  const truncations: TruncationNotice[] = []
  for (const line of order.lines) {
    const available = availableQtyOf(order.customerCode, order.warehouseCode, line.sku, stock)
    if (line.qty > available) {
      truncations.push({ sku: line.sku, requestedQty: line.qty, availableQty: available })
    }
  }
  let effective = order
  if (truncations.length && !ctx.confirmTruncation) {
    return {
      outcome: 'TRUNCATION_CONFIRMATION_REQUIRED',
      errorCode: null,
      message:
        '下单数量超过可用库存，须客户确认截断后按可用量成单：' +
        truncations
          .map((t) => `${t.sku} 申请 ${t.requestedQty} 件 / 可用 ${t.availableQty} 件`)
          .join('；'),
      truncations,
      order,
      exception: null,
    }
  }
  if (truncations.length && ctx.confirmTruncation) {
    const zeroLine = truncations.find((t) => t.availableQty <= 0)
    if (zeroLine) {
      return {
        outcome: 'ERROR',
        errorCode: 'INSUFFICIENT_STOCK',
        message: `${zeroLine.sku} 可用库存为 0，确认截断后仍无法成单，明确拒绝（不静默截断、不成 0 量单）`,
        truncations,
        order,
        exception: null,
      }
    }
    effective = {
      ...order,
      lines: order.lines.map((l) => {
        const t = truncations.find((x) => x.sku === l.sku)
        return t ? { ...l, qty: t.availableQty } : l
      }),
    }
  }
  // ② 校验落点（先校验后锁定）
  const validationReason = validateOutboundDestination(effective)
  if (validationReason) {
    const exception: OutboundExceptionRecord = {
      id: `EXC-${effective.code}`,
      outboundCode: effective.code,
      customerCode: effective.customerCode,
      type: '分区称重校验',
      reason: validationReason,
      status: 'OPEN',
      omsVisible: true,
      createdAtIso: new Date().toISOString(),
    }
    return {
      outcome: 'VALIDATION_FAILED_ABNORMAL',
      errorCode: null,
      message: `提交校验失败，订单已落 OMS 异常队列（不锁定库存）：${validationReason}`,
      truncations: [],
      order: { ...effective, omsStatus: 'exception' },
      exception,
    }
  }
  // ③ D0007 试算门槛
  const orderable = orderableAmount(ctx.customer, effective.currency)
  if (moneyGt(ctx.trialAmount, '0') && moneyLt(orderable, ctx.trialAmount)) {
    return {
      outcome: 'ERROR',
      errorCode: 'ORDERABLE_INSUFFICIENT',
      message: `可下单金额不足：本单试算 ${ctx.trialAmount} ${effective.currency}，可下单金额 ${orderable} ${effective.currency}，提交拦截`,
      truncations: [],
      order: effective,
      exception: null,
    }
  }
  if (!moneyGt(ctx.trialAmount, '0') && !moneyGt(orderable, '0')) {
    return {
      outcome: 'ERROR',
      errorCode: 'ORDERABLE_INSUFFICIENT',
      message: `可下单金额不足：可下单金额 ${orderable} ${effective.currency}，提交拦截`,
      truncations: [],
      order: effective,
      exception: null,
    }
  }
  const limit = ctx.customer.orderLimitAmount
  if (moneyGt(limit, '0') && moneyGt(ctx.trialAmount, limit)) {
    return {
      outcome: 'ERROR',
      errorCode: 'ORDER_LIMIT_EXCEEDED',
      message: `本单试算 ${ctx.trialAmount} ${effective.currency} 超过限制下单金额 ${limit} ${effective.currency}，提交拦截`,
      truncations: [],
      order: effective,
      exception: null,
    }
  }
  // ④ 锁定 + 双状态同步
  const submitted: OutboundOrderRecord = {
    ...effective,
    lines: effective.lines.map((l) => ({ ...l, lockedQty: l.qty })),
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending',
    trialAmount: ctx.trialAmount,
  }
  return {
    outcome: 'SUBMITTED',
    errorCode: null,
    message: '提交成功：库存已锁定，订单同步仓库待处理',
    truncations: [],
    order: submitted,
    exception: null,
  }
}

/** 草稿取消矩阵（TC-WP06-009）：草稿/待提交可直取消；已提交无直接取消、只能截单 */
export function cancelOutboundOrder(order: OutboundOrderRecord): {
  ok: boolean
  message: string
  order: OutboundOrderRecord
} {
  if (order.omsStatus === 'draft' || order.omsStatus === 'pending_submit') {
    return {
      ok: true,
      message: '已取消（未同步 WMS，无锁定无费用）',
      order: { ...order, omsStatus: 'cancelled' },
    }
  }
  return {
    ok: false,
    message: '已提交订单无直接「取消」，唯一路径是截单（OMS 发起 → WMS 截单处理队列）',
    order,
  }
}

// ---------------------------------------------------------------------------
// OMS 异常队列与出清（仅 OPEN；改址重提 / 改渠道 / 取消）
// ---------------------------------------------------------------------------

/** OMS 异常队列：仅 OPEN 且 OMS 可见（WP-06 语义修正：已出清不滞留队列） */
export function omsExceptionQueue(
  exceptions: OutboundExceptionRecord[],
  customerCode?: string,
): OutboundExceptionRecord[] {
  return exceptions.filter(
    (e) =>
      e.status === 'OPEN' && e.omsVisible && (!customerCode || e.customerCode === customerCode),
  )
}

/** 异常单改址重提（TC-WP06-001 出清路径一）：改邮编 → 异常出清 → 回待提交 */
export function changeExceptionZip(
  order: OutboundOrderRecord,
  exception: OutboundExceptionRecord,
  newZip: string,
): { order: OutboundOrderRecord; exception: OutboundExceptionRecord } {
  return {
    order: { ...order, recipientZip: newZip, omsStatus: 'pending_submit' },
    exception: { ...exception, status: 'RESOLVED' },
  }
}

/** 异常单改渠道（TC-WP05-011）：改上传面单渠道时面单文件必填，缺文件报红拦截 */
export function changeExceptionChannel(
  order: OutboundOrderRecord,
  exception: OutboundExceptionRecord,
  input: { channelCode: string; channelType: ChannelTypeCode; labelFileRef: string | null },
): {
  ok: boolean
  message: string
  order: OutboundOrderRecord
  exception: OutboundExceptionRecord
} {
  if (input.channelType === 'UPLOAD_LABEL' && !input.labelFileRef) {
    return {
      ok: false,
      message: '改「上传物流面单」渠道时面单文件必填，未上传面单文件，提交拦截',
      order,
      exception,
    }
  }
  return {
    ok: true,
    message: '已改渠道，异常出清，订单回待提交',
    order: {
      ...order,
      channelCode: input.channelCode,
      channelType: input.channelType,
      labelFileRef: input.labelFileRef,
      omsStatus: 'pending_submit',
    },
    exception: { ...exception, status: 'RESOLVED' },
  }
}

/** 异常单取消出清（TC-WP06-001 路径二）：校验类异常从未锁定，无锁定可释放、无费用单 */
export function cancelExceptionOrder(
  order: OutboundOrderRecord,
  exception: OutboundExceptionRecord,
): { order: OutboundOrderRecord; exception: OutboundExceptionRecord } {
  return {
    order: { ...order, omsStatus: 'cancelled' },
    exception: { ...exception, status: 'CANCELLED' },
  }
}

// ---------------------------------------------------------------------------
// 波次（手工 / 规则）与拣货
// ---------------------------------------------------------------------------

/** 规则波次候选：待处理、无波次、非截单中、无异常挂起（截单硬排除一路） */
export function waveCandidates(
  orders: OutboundOrderRecord[],
  warehouseCode: string,
): OutboundOrderRecord[] {
  return orders.filter(
    (o) =>
      o.warehouseCode === warehouseCode &&
      o.wmsStatus === 'pending' &&
      !o.waveCode &&
      o.interceptionStatus === 'NONE' &&
      !o.abnormalHold,
  )
}

/** 手工入波硬拦（截单硬排除二路）：截单中订单不得手工勾选入波 */
export function manualWaveBlockReason(order: OutboundOrderRecord): string | null {
  if (order.interceptionStatus !== 'NONE')
    return `订单 ${order.code} 截单处理中，禁止入波（硬拦截）`
  if (order.abnormalHold) return `订单 ${order.code} 异常挂起，禁止入波`
  if (order.wmsStatus !== 'pending') return `订单 ${order.code} 不在待处理状态，不可入波`
  return null
}

export interface RuleWaveResult {
  ok: boolean
  message: string
  wave: WaveRecord | null
  orders: OutboundOrderRecord[]
}

/** 规则波次（TC-WP05-003）：候选不足上限且未允许不足量成波 → 失败并报真实单量 */
export function generateRuleWave(
  orders: OutboundOrderRecord[],
  rule: WaveRule,
  warehouseCode: string,
  waveCode: string,
  picker: string | null,
): RuleWaveResult {
  const candidates = waveCandidates(orders, warehouseCode)
  if (!candidates.length) {
    return { ok: false, message: '无符合规则的出库单（候选 0 单）', wave: null, orders }
  }
  if (candidates.length < rule.capacity && !rule.allowPartial) {
    return {
      ok: false,
      message: `候选单量 ${candidates.length} 小于每波上限 ${rule.capacity}，且未勾选「不足量单独成波」，不成波`,
      wave: null,
      orders,
    }
  }
  const picked = candidates.slice(0, rule.capacity)
  const pickedCodes = new Set(picked.map((o) => o.code))
  const wave: WaveRecord = {
    code: waveCode,
    warehouseCode,
    ruleName: rule.name,
    orderCodes: picked.map((o) => o.code),
    status: 'picking',
    picker,
  }
  return {
    ok: true,
    message: `规则波次 ${waveCode} 已生成（${picked.length} 单）`,
    wave,
    orders: orders.map((o) =>
      pickedCodes.has(o.code) ? { ...o, waveCode, wmsStatus: 'picking' as const } : o,
    ),
  }
}

/** 手工波次：勾选建波，规则名为 null 属正常；任一单被硬拦则整批拒绝 */
export function createManualWave(
  orders: OutboundOrderRecord[],
  selectedCodes: string[],
  waveCode: string,
  picker: string | null,
): RuleWaveResult {
  const selected = orders.filter((o) => selectedCodes.includes(o.code))
  for (const o of selected) {
    const block = manualWaveBlockReason(o)
    if (block) return { ok: false, message: block, wave: null, orders }
  }
  const warehouseCode = selected[0]?.warehouseCode ?? ''
  const wave: WaveRecord = {
    code: waveCode,
    warehouseCode,
    ruleName: null,
    orderCodes: selected.map((o) => o.code),
    status: 'picking',
    picker,
  }
  const codeSet = new Set(selectedCodes)
  return {
    ok: true,
    message: `手工波次 ${waveCode} 已生成（${selected.length} 单）`,
    wave,
    orders: orders.map((o) =>
      codeSet.has(o.code) && o.waveCode === null
        ? { ...o, waveCode, wmsStatus: 'picking' as const }
        : o,
    ),
  }
}

export interface PickLine {
  sku: string
  locationCode: string
  qty: number
  orderCodes: string[]
}

/** 拣货行（TC-WP05-004）：SUMMARY 同 SKU 同库位合并一行；PER_ORDER 逐单成行 */
export function buildPickLines(
  wave: WaveRecord,
  orders: OutboundOrderRecord[],
  mode: 'SUMMARY' | 'PER_ORDER',
  stock: StockRecord[] = MOCK_STOCK,
): PickLine[] {
  const inWave = orders.filter((o) => wave.orderCodes.includes(o.code))
  const lines: PickLine[] = []
  for (const o of inWave) {
    for (const l of o.lines) {
      const locationCode =
        stock.find(
          (s) =>
            s.customerCode === o.customerCode &&
            s.warehouseCode === o.warehouseCode &&
            s.sku === l.sku,
        )?.locationCode ?? ''
      if (mode === 'SUMMARY') {
        const existing = lines.find((x) => x.sku === l.sku && x.locationCode === locationCode)
        if (existing) {
          existing.qty += l.qty
          if (!existing.orderCodes.includes(o.code)) existing.orderCodes.push(o.code)
          continue
        }
      }
      lines.push({ sku: l.sku, locationCode, qty: l.qty, orderCodes: [o.code] })
    }
  }
  return lines
}

/** 拣货完成：非截单单转待复核；截单中订单不推进（留在拣货中，防作业越过截单处置） */
export function completePicking(
  wave: WaveRecord,
  orders: OutboundOrderRecord[],
): { wave: WaveRecord; orders: OutboundOrderRecord[] } {
  return {
    wave: { ...wave, status: 'picking_done' },
    orders: orders.map((o) =>
      wave.orderCodes.includes(o.code) && o.interceptionStatus === 'NONE'
        ? { ...o, wmsStatus: 'pending_review' as const }
        : o,
    ),
  }
}

/**
 * 波次内标记异常（TC-WP05-005）：单据移出波次（波次归零自动消散）；
 * 「移除异常」回待处理可重建波次；「确认异常」必填原因、OMS 可见、锁定保留（ABNORMAL_HOLD）。
 */
export function markWaveOrderAbnormal(
  wave: WaveRecord,
  orders: OutboundOrderRecord[],
  orderCode: string,
  mode: 'remove' | 'confirm',
  reason: string,
): {
  ok: boolean
  message: string
  wave: WaveRecord
  orders: OutboundOrderRecord[]
  exception: OutboundExceptionRecord | null
} {
  if (mode === 'confirm' && !reason.trim()) {
    return { ok: false, message: '确认异常须填写原因（OMS 可见）', wave, orders, exception: null }
  }
  const remaining = wave.orderCodes.filter((c) => c !== orderCode)
  const nextWave: WaveRecord = {
    ...wave,
    orderCodes: remaining,
    status: remaining.length ? wave.status : 'dissolved',
  }
  let exception: OutboundExceptionRecord | null = null
  const nextOrders = orders.map((o) => {
    if (o.code !== orderCode) return o
    if (mode === 'remove') {
      return { ...o, waveCode: null, wmsStatus: 'pending' as const }
    }
    exception = {
      id: `EXC-${o.code}`,
      outboundCode: o.code,
      customerCode: o.customerCode,
      type: '波次确认异常',
      reason: reason.trim(),
      status: 'OPEN',
      omsVisible: true,
      createdAtIso: new Date().toISOString(),
    }
    return { ...o, waveCode: null, omsStatus: 'exception' as const, abnormalHold: true }
  })
  return {
    ok: true,
    message:
      mode === 'remove'
        ? '已移除异常：订单回待处理，可重新建波次'
        : '已确认异常：订单入 OMS 异常队列（原因/类型可见），锁定保留',
    wave: nextWave,
    orders: nextOrders,
    exception,
  }
}

// ---------------------------------------------------------------------------
// 复核 / 称重 / 打包 / 出库（硬拦截口径集中在此）
// ---------------------------------------------------------------------------

export function orderTotalQty(order: OutboundOrderRecord): number {
  return order.lines.reduce((s, l) => s + l.qty, 0)
}

/** 复核硬拦（截单硬排除三路）：截单中订单禁止复核 */
export function reviewBlockReason(order: OutboundOrderRecord): string | null {
  if (order.interceptionStatus !== 'NONE')
    return `订单 ${order.code} 截单处理中，禁止复核（硬拦截）`
  return null
}

/**
 * 包裹复核扫码（TC-WP05-006/008）：扫码与人工录入同一入口（条码/SKU 均可），
 * 首扫即登记；与复核/验货写同一 reviewed 标记。
 */
export function reviewScan(
  order: OutboundOrderRecord,
  code: string,
): { ok: boolean; message: string; order: OutboundOrderRecord } {
  const block = reviewBlockReason(order)
  if (block) return { ok: false, message: block, order }
  const trimmed = code.trim()
  const line = order.lines.find((l) => {
    if (l.sku === trimmed) return true
    const p = MOCK_PRODUCTS.find((x) => x.sku === l.sku && x.customerCode === order.customerCode)
    return p?.barcode === trimmed
  })
  if (!line) return { ok: false, message: `商品不存在：${trimmed} 未在本单明细中`, order }
  const scannedForLine = Math.min(order.reviewedQty + 1, orderTotalQty(order))
  const next: OutboundOrderRecord = {
    ...order,
    reviewedQty: scannedForLine,
    reviewed: scannedForLine >= orderTotalQty(order),
  }
  return {
    ok: true,
    message: next.reviewed
      ? `复核完成（${next.reviewedQty}/${orderTotalQty(order)}），已复核标记已写入`
      : `已登记复核 ${next.reviewedQty}/${orderTotalQty(order)}（首扫即登记，扫码/人工录入同入口）`,
    order: next,
  }
}

/** 复核/验货（整单验）：与包裹复核写同一 reviewed 标记（TC-WP05-006 两路同口径） */
export function inspectOrder(order: OutboundOrderRecord): {
  ok: boolean
  message: string
  order: OutboundOrderRecord
} {
  const block = reviewBlockReason(order)
  if (block) return { ok: false, message: block, order }
  return {
    ok: true,
    message: '验货完成：已复核标记已写入（与包裹复核同一标记）',
    order: { ...order, reviewed: true, reviewedQty: orderTotalQty(order) },
  }
}

/** 称重（TC-WP05-009）：范围 0.001–9999.999；已拆包单禁称重；计费重 = max(称重值, 体积重) */
export function weighOrder(
  order: OutboundOrderRecord,
  weightKg: number,
): { ok: boolean; message: string; order: OutboundOrderRecord; billingWeightKg: number | null } {
  if (!(weightKg >= 0.001 && weightKg <= 9999.999)) {
    return {
      ok: false,
      message: '称重值须在 0.001–9999.999 kg 范围内',
      order,
      billingWeightKg: null,
    }
  }
  if (order.parcels.length > 1) {
    return { ok: false, message: '已拆包完成的订单不可再称重', order, billingWeightKg: null }
  }
  const billing = Math.max(weightKg, orderVolumetricWeightKg(order))
  return {
    ok: true,
    message: `称重完成：计费重 = max(称重 ${weightKg}kg, 体积重 ${orderVolumetricWeightKg(order).toFixed(3)}kg) = ${billing.toFixed(3)}kg（跨档时费用随档变化）`,
    order: { ...order, weighedWeightKg: weightKg },
    billingWeightKg: billing,
  }
}

/** 打包/拆包（TC-WP05-010）：仅待复核/待出库可拆；每箱必填重量与长宽高；序号续编同单 */
export function packOrder(
  order: OutboundOrderRecord,
  boxes: { weightKg: number; lengthCm: number; widthCm: number; heightCm: number }[],
): { ok: boolean; message: string; order: OutboundOrderRecord } {
  if (order.wmsStatus !== 'pending_review' && order.wmsStatus !== 'pending_outbound') {
    return { ok: false, message: '仅「待复核/待出库」状态可拆包', order }
  }
  for (const [i, b] of boxes.entries()) {
    if (!(b.weightKg > 0) || !(b.lengthCm > 0) || !(b.widthCm > 0) || !(b.heightCm > 0)) {
      return { ok: false, message: `第 ${i + 1} 箱重量与长宽高必填`, order }
    }
  }
  const start = order.parcels.length
  const parcels: OutboundParcelRecord[] = [
    ...order.parcels,
    ...boxes.map((b, i) => ({
      parcelNo: start + i + 1,
      weightKg: b.weightKg,
      lengthCm: b.lengthCm,
      widthCm: b.widthCm,
      heightCm: b.heightCm,
      zone: null,
      status: 'pending' as const,
    })),
  ]
  return {
    ok: true,
    message: `已拆为 ${parcels.length} 个包裹（序号续编同单，OMS 侧包裹维度可见、子包裹可单独移除）`,
    order: { ...order, parcels, wmsStatus: 'pending_outbound' },
  }
}

/** 子包裹单独移除（TC-WP05-010 复刻修正：领星子包裹不可单独取消） */
export function removeParcel(
  order: OutboundOrderRecord,
  parcelNo: number,
): { ok: boolean; message: string; order: OutboundOrderRecord } {
  if (!order.parcels.some((p) => p.parcelNo === parcelNo)) {
    return { ok: false, message: `包裹 ${parcelNo} 不存在`, order }
  }
  return {
    ok: true,
    message: `包裹 ${parcelNo} 已移除`,
    order: { ...order, parcels: order.parcels.filter((p) => p.parcelNo !== parcelNo) },
  }
}

/** 出库硬拦清单（截单硬排除四路 + 未复核硬拦截 TC-WP05-007 ★） */
export function shipBlockers(order: OutboundOrderRecord): { errorCode: string; message: string }[] {
  const blockers: { errorCode: string; message: string }[] = []
  if (order.interceptionStatus !== 'NONE') {
    blockers.push({
      errorCode: 'INTERCEPTION_IN_PROGRESS',
      message: `订单 ${order.code} 截单处理中，禁止出库（硬拦截）`,
    })
  }
  if (!order.reviewed) {
    blockers.push({
      errorCode: 'PARCEL_NOT_REVIEWED',
      message: '包裹未复核，禁止出库（未复核硬拦截）',
    })
  }
  return blockers
}

/**
 * 出库完成 / 快捷出库共用收口：硬拦 → 扣减（时点 = 出库完成）→ 双状态 SHIPPED →
 * 包裹 SHIPPED 且分区出库即定 → 费用单生成（金额 = 同源试算）。
 */
export function completeOutbound(order: OutboundOrderRecord): {
  ok: boolean
  message: string
  errorCode: string | null
  order: OutboundOrderRecord
} {
  // 深挖十九轮：已出库/已取消为终态，再完成明示拒绝——此前 mock 快捷
  // 出库重跑已出库单仍报成功并重生成费用单号（real 靠后端状态机拦）。
  if (order.omsStatus === 'shipped' || order.wmsStatus === 'shipped') {
    return {
      ok: false,
      message: `订单 ${order.code} 已出库，不可重复出库完成`,
      errorCode: 'ALREADY_SHIPPED',
      order,
    }
  }
  if (order.omsStatus === 'cancelled') {
    return {
      ok: false,
      message: `订单 ${order.code} 已取消，不可出库完成`,
      errorCode: 'ORDER_CANCELLED',
      order,
    }
  }
  const blockers = shipBlockers(order)
  if (blockers.length) {
    return { ok: false, message: blockers[0].message, errorCode: blockers[0].errorCode, order }
  }
  const freight = freightForChannel(order.channelCode)
  const scheme = freight ? MOCK_ZONE_SCHEMES.find((s) => s.id === freight.zoneSchemeId) : undefined
  const zone = scheme
    ? (matchZone(scheme, order.recipientCountry, order.recipientZip)?.row.zone ?? null)
    : null
  const shipped: OutboundOrderRecord = {
    ...order,
    omsStatus: 'shipped',
    wmsStatus: 'shipped',
    zone,
    parcels: (order.parcels.length
      ? order.parcels
      : [
          {
            parcelNo: 1,
            weightKg: order.weighedWeightKg,
            lengthCm: null,
            widthCm: null,
            heightCm: null,
            zone: null,
            status: 'pending' as const,
          },
        ]
    ).map((p) => ({ ...p, status: 'shipped' as const, zone })),
    feeAmount: order.trialAmount,
    feeDocCode: order.feeDocCode ?? `FD-${order.code}`,
  }
  return {
    ok: true,
    message: '出库完成：库存已扣减、费用单已生成、分区出库即定',
    errorCode: null,
    order: shipped,
  }
}

// ---------------------------------------------------------------------------
// 截单与回库上架（OMS 发起 → WMS 截单处理队列 → 确认闭环 / 拒绝回主线）
// ---------------------------------------------------------------------------

/** 阶段快照：按发起时 WMS 状态定格 */
export function interceptionStageOf(order: OutboundOrderRecord): InterceptionStage {
  if (order.wmsStatus === 'pending_review') return 'PICKED'
  if (order.wmsStatus === 'pending_outbound') return 'PACKED'
  if (order.waveCode) return 'IN_WAVE'
  return 'PRE_WAVE'
}

/** OMS 发起截单：未提交指引直取消；已出库/已取消/异常中明确拒绝；重复发起拒绝 */
export function requestInterception(
  order: OutboundOrderRecord,
  requestId: string,
): {
  ok: boolean
  message: string
  order: OutboundOrderRecord
  request: InterceptionRequestRecord | null
} {
  if (order.omsStatus === 'draft' || order.omsStatus === 'pending_submit') {
    return { ok: false, message: '未提交订单请直接取消，无需截单', order, request: null }
  }
  if (order.omsStatus === 'shipped')
    return { ok: false, message: '已出库订单不可截单', order, request: null }
  if (order.omsStatus === 'cancelled')
    return { ok: false, message: '已取消订单不可截单', order, request: null }
  if (order.omsStatus === 'exception') {
    return {
      ok: false,
      message: '异常处理中的订单不可发起截单，请先处置异常',
      order,
      request: null,
    }
  }
  if (order.interceptionStatus !== 'NONE') {
    return { ok: false, message: '已有打开的截单申请，拒绝重复发起', order, request: null }
  }
  const request: InterceptionRequestRecord = {
    id: requestId,
    outboundCode: order.code,
    customerCode: order.customerCode,
    warehouseCode: order.warehouseCode,
    stage: interceptionStageOf(order),
    status: 'REQUESTED',
    completionMode: null,
    rejectReason: null,
    returnToStockDocNo: null,
    createdAtIso: new Date().toISOString(),
  }
  return {
    ok: true,
    message: '截单已发起，进入 WMS 截单处理队列',
    order: { ...order, interceptionStatus: 'REQUESTED' },
    request,
  }
}

/** WMS 截单处理队列：REQUESTED 先进先出 */
export function wmsInterceptionQueue(
  requests: InterceptionRequestRecord[],
  warehouseCode?: string,
): InterceptionRequestRecord[] {
  return requests
    .filter(
      (r) => r.status === 'REQUESTED' && (!warehouseCode || r.warehouseCode === warehouseCode),
    )
    .sort((a, b) => a.createdAtIso.localeCompare(b.createdAtIso) || a.id.localeCompare(b.id))
}

/** 截单单状态中文呈现（CANCELLED 为异常处置收口终态，backend §142） */
export function interceptionStatusLabel(status: InterceptionRequestRecord['status']): string {
  return {
    REQUESTED: '待处理',
    COMPLETED: '已完成',
    REJECTED: '已拒绝',
    CANCELLED: '已取消（异常处置收口）',
  }[status]
}

/**
 * WMS 确认截单（同事务闭环，TC-WP06-006/007 ★）：
 * PRE_WAVE → 直接取消（无回库单、无费用单）；其余阶段 → 摘波次 → 自动生成回库上架单
 * （明细逐行、回库库位 = 原锁定库位）→ PACKED 包裹置 REMOVED 回架 → 释放锁定 → 订单取消。
 * 无「处理中永冻」可达状态（批次 B 头号缺陷关闭）。
 */
export function confirmInterception(
  order: OutboundOrderRecord,
  request: InterceptionRequestRecord,
  stock: StockRecord[] = MOCK_STOCK,
): {
  order: OutboundOrderRecord
  request: InterceptionRequestRecord
  returnToStock: ReturnToStockRecord | null
} {
  if (request.stage === 'PRE_WAVE') {
    return {
      order: {
        ...order,
        omsStatus: 'cancelled',
        wmsStatus: null,
        interceptionStatus: 'NONE',
        lines: order.lines.map((l) => ({ ...l, lockedQty: 0 })),
      },
      request: { ...request, status: 'COMPLETED', completionMode: 'DIRECT_CANCEL' },
      returnToStock: null,
    }
  }
  const docNo = `RS-${request.id}`
  const returnToStock: ReturnToStockRecord = {
    code: docNo,
    interceptionId: request.id,
    outboundCode: order.code,
    lines: order.lines
      .filter((l) => l.lockedQty > 0)
      .map((l) => ({
        sku: l.sku,
        qty: l.lockedQty,
        locationCode:
          stock.find(
            (s) =>
              s.customerCode === order.customerCode &&
              s.warehouseCode === order.warehouseCode &&
              s.sku === l.sku,
          )?.locationCode ?? '',
      })),
    status: 'COMPLETED',
  }
  return {
    order: {
      ...order,
      omsStatus: 'cancelled',
      wmsStatus: null,
      waveCode: null,
      interceptionStatus: 'NONE',
      lines: order.lines.map((l) => ({ ...l, lockedQty: 0 })),
      parcels: order.parcels.map((p) => ({ ...p, status: 'removed' as const })),
    },
    request: {
      ...request,
      status: 'COMPLETED',
      completionMode: 'RETURN_TO_STOCK',
      returnToStockDocNo: docNo,
    },
    returnToStock,
  }
}

/** WMS 拒绝截单：原因必填（OMS 可见）；订单状态位清零、分毫不动、继续原出库流程 */
export function rejectInterception(
  order: OutboundOrderRecord,
  request: InterceptionRequestRecord,
  reason: string,
): {
  ok: boolean
  message: string
  order: OutboundOrderRecord
  request: InterceptionRequestRecord
} {
  if (!reason.trim()) {
    return { ok: false, message: '拒绝截单须填写原因（OMS 经截单单可见）', order, request }
  }
  return {
    ok: true,
    message: '已拒绝截单：订单继续原出库流程',
    order: { ...order, interceptionStatus: 'NONE' },
    request: { ...request, status: 'REJECTED', rejectReason: reason.trim() },
  }
}

// ---------------------------------------------------------------------------
// WMS 处理队列（停用客户显式标记，TC-WP06-010）
// ---------------------------------------------------------------------------

export interface WmsQueueRow extends OutboundOrderRecord {
  /** 客户停用标记：停用不冻结在途作业，但必须全程可见（不得无声照常） */
  customerDisabled: boolean
  customerDisabledNotice: string | null
}

/** WMS 出库处理队列：在途单 + 停用标记（标记随客户状态实时变化） */
export function wmsProcessingQueue(
  orders: OutboundOrderRecord[],
  warehouseCode: string,
  customers: CustomerRecord[] = MOCK_CUSTOMERS,
): WmsQueueRow[] {
  return orders
    .filter(
      (o) =>
        o.warehouseCode === warehouseCode &&
        o.wmsStatus !== null &&
        o.wmsStatus !== 'shipped' &&
        o.omsStatus === 'warehouse_processing',
    )
    .map((o) => {
      const customer = customers.find((c) => c.code === o.customerCode)
      const disabled = customer?.status === '停用'
      return {
        ...o,
        customerDisabled: disabled,
        customerDisabledNotice: disabled
          ? `客户 ${o.customerCode} 已停用：在途单不冻结、继续作业（全程标记）`
          : null,
      }
    })
}

// ---------------------------------------------------------------------------
// OMS 首页仪表盘（#27：资产卡 / 库存卡 / 异常卡 / 余额预警）
// ---------------------------------------------------------------------------

export interface OmsDashboard {
  customerCode: string
  balance: string
  orderable: string
  currency: string
  /** OMS 口径在库 = 在库 + 在途，口径名必须标注（TC-WP10-007） */
  stockInWarehouse: number
  stockInTransit: number
  stockTotalOmsCaliber: number
  stockCaliberNote: string
  /** OMS 口径可用 SKU = 在册已审核产品数（含系统产品须标注，TC-WP10-004） */
  availableSkuOmsCaliber: number
  availableSkuNote: string
  openExceptionCount: number
  /** 余额预警：可下单金额 < 预警余额（OMS 实时比对触发，§9.2） */
  balanceWarning: boolean
  balanceWarningText: string | null
}

/**
 * 余额预警判定（规格 §9.2，TC-WP07-023 页面腿；mock/real 同语义收口）：
 * 可下单金额（余额 + 授信，逐币种）< 预警余额即触发；预警余额未配置
 * （null）= 不预警（合法终态，与后端 BalanceWarningService 同口径）。
 * 文案带阈值原文值，页面红标/弹窗共用。
 */
export interface BalanceWarningState {
  triggered: boolean
  /** 触发时的明示文案（含可下单金额与预警余额原文）；未触发为 null */
  text: string | null
}

export function balanceWarningState(
  orderable: string,
  warningBalance: string | null,
): BalanceWarningState {
  if (warningBalance === null) return { triggered: false, text: null }
  const triggered = moneyLt(orderable, warningBalance)
  return {
    triggered,
    text: triggered
      ? `余额预警：可下单金额 ${orderable} 已低于预警余额 ${warningBalance}，请及时充值`
      : null,
  }
}

/** 逐币种预警读面行（契约 OMS v1.0.24 BalanceWarningView 的前端形状） */
export interface BalanceWarningRow {
  currency: string
  balance: string
  creditLimit: string
  orderableAmount: string
  /** 预警余额阈值；未配置 null = 该币种不预警 */
  warningBalance: string | null
}

/**
 * 逐币种余额预警聚合判定（D-50-01 收尾腿，规格 §9.2 / P0004 授信按币种）：
 * 任一币种可下单金额 < 其预警余额即触发，文案逐币种带币种与阈值原文；
 * 未配置阈值的币种不参与判定。单币种判定与 balanceWarningState 同口径。
 */
export function balanceWarningStateForRows(rows: BalanceWarningRow[]): BalanceWarningState {
  const hits = rows
    .filter((row) => balanceWarningState(row.orderableAmount, row.warningBalance).triggered)
    .map(
      (row) =>
        `${row.currency} 可下单金额 ${row.orderableAmount} 已低于预警余额 ${row.warningBalance}`,
    )
  return {
    triggered: hits.length > 0,
    text: hits.length > 0 ? `余额预警：${hits.join('；')}，请及时充值` : null,
  }
}

export function omsDashboard(
  customerCode: string,
  exceptions: OutboundExceptionRecord[],
  customers: CustomerRecord[] = MOCK_CUSTOMERS,
): OmsDashboard {
  const customer = customers.find((c) => c.code === customerCode)
  const rows = customerStockRows(customerCode)
  const inWarehouse = rows.reduce((s, r) => s + r.totalQty, 0)
  const inTransit = rows.reduce((s, r) => s + r.inTransitQty, 0)
  const orderable = customer ? orderableAmount(customer) : '0'
  const warningBalance = customer?.warningBalance ?? '0'
  const warningState = balanceWarningState(orderable, warningBalance)
  const warning = warningState.triggered
  const approved = MOCK_PRODUCTS.filter(
    (p) => p.customerCode === customerCode && p.status === '已审核',
  )
  return {
    customerCode,
    balance: customer?.balances['USD'] ?? '0',
    orderable,
    currency: 'USD',
    stockInWarehouse: inWarehouse,
    stockInTransit: inTransit,
    stockTotalOmsCaliber: inWarehouse + inTransit,
    stockCaliberNote: 'OMS 口径：在库 + 在途（OMP/WMS 为在库口径，数字不同属口径差异）',
    availableSkuOmsCaliber: approved.length,
    availableSkuNote: `OMS 口径：在册已审核产品数（含系统产品 ${approved.filter((p) => p.systemGenerated).length} 个）`,
    openExceptionCount: omsExceptionQueue(exceptions, customerCode).length,
    balanceWarning: warning,
    balanceWarningText: warningState.text,
  }
}

// ---------------------------------------------------------------------------
// 建单试算（与实扣同源：pricing.trialFreight + trialOperationFees，TC-WP08-027）
// ---------------------------------------------------------------------------

export interface DraftTrial {
  trial: TrialResult | null
  operationTotal: string
  operationLines: { label: string; amount: string; note?: string }[]
  /** 试算总计（运费 + 出库操作费）；无包材行（F2 定案） */
  total: string
}

/** OMS 建单页试算区：按渠道 + 收件信息 + 明细实时试算（无物流费渠道仅算操作费） */
export function trialForDraft(input: {
  channelCode: string
  country: string
  zip: string
  state?: string
  lines: { sku: string; qty: number }[]
  customerCode: string
  date: string
}): DraftTrial {
  const freight = freightForChannel(input.channelCode)
  const channel = MOCK_CHANNELS.find((c) => c.code === input.channelCode)
  let trial: TrialResult | null = null
  let totalQty = 0
  let totalWeightKg = 0
  let firstDims: { length: number; width: number; height: number } | null = null
  for (const line of input.lines) {
    const p = MOCK_PRODUCTS.find((x) => x.sku === line.sku && x.customerCode === input.customerCode)
    if (!p) continue
    totalQty += line.qty
    totalWeightKg += p.weightKg * line.qty
    if (!firstDims) firstDims = { length: p.lengthCm, width: p.widthCm, height: p.heightCm }
  }
  if (freight && channel) {
    const scheme = MOCK_ZONE_SCHEMES.find((s) => s.id === freight.zoneSchemeId)
    if (scheme) {
      const inFreightUnit = freight.unit === 'lb'
      trial = trialFreight({
        freight,
        scheme,
        country: input.country,
        zip: input.zip,
        actualWeight: inFreightUnit ? totalWeightKg / 0.45359237 : totalWeightKg,
        length: inFreightUnit ? (firstDims?.length ?? 0) / 2.54 : (firstDims?.length ?? 0),
        width: inFreightUnit ? (firstDims?.width ?? 0) / 2.54 : (firstDims?.width ?? 0),
        height: inFreightUnit ? (firstDims?.height ?? 0) / 2.54 : (firstDims?.height ?? 0),
        date: input.date,
        surcharges: MOCK_SURCHARGES.filter((s) => freight.surchargeIds.includes(s.id)),
        fuelRule: MOCK_FUEL_RULES.find((r) => r.id === freight.fuelRuleId) ?? null,
        state: input.state,
      })
    }
  }
  // 操作费按费用项 weightUnit 分单位调用（盘点 A11：票总重/单SKU重量须与
  // 费用项同单位，lb 项不再误吃 kg 数值；与 OMP TrialView 分单位先例同口径）
  let maxSkuWeightKg = 0
  const skuKinds = new Set<string>()
  for (const line of input.lines) {
    const p = MOCK_PRODUCTS.find((x) => x.sku === line.sku && x.customerCode === input.customerCode)
    if (!p || line.qty <= 0) continue
    skuKinds.add(line.sku)
    maxSkuWeightKg = Math.max(maxSkuWeightKg, p.weightKg)
  }
  const opLines: DraftTrial['operationLines'] = []
  const opTotals: string[] = []
  for (const unit of ['kg', 'lb'] as const) {
    const scoped = MOCK_FEE_ITEMS.filter((i) => i.weightUnit === unit)
    if (!scoped.length) continue
    const part = trialOperationFees(scoped, {
      category: '出库操作费',
      channelCode: input.channelCode,
      qty: totalQty,
      ticketWeight: unit === 'kg' ? totalWeightKg : totalWeightKg / LB_TO_KG,
      maxSkuWeight: unit === 'kg' ? maxSkuWeightKg : maxSkuWeightKg / LB_TO_KG,
      skuKindCount: skuKinds.size,
      length: firstDims?.length,
      width: firstDims?.width,
      height: firstDims?.height,
    })
    opLines.push(...part.lines)
    opTotals.push(part.total)
  }
  const ops = { lines: opLines, total: sumMoney(opTotals) }
  const freightTotal = trial ? trial.total : '0'
  return {
    trial,
    operationTotal: ops.total,
    operationLines: ops.lines,
    total: sumMoney([freightTotal, ops.total]),
  }
}

// ---------------------------------------------------------------------------
// 演示种子（领星实测 MUSETEST 对象）
// ---------------------------------------------------------------------------

const BASE_RECIPIENT = {
  recipientName: 'John Smith',
  recipientCountry: 'US',
  recipientState: 'CA',
  recipientCity: 'Los Angeles',
  recipientAddress: '1234 Main Street',
  recipientZip: '90210',
  addressType: 'RESIDENTIAL' as AddressType,
  currency: 'USD',
  labelFileRef: null,
}

export const MOCK_OUTBOUND_ORDERS: OutboundOrderRecord[] = [
  {
    id: 1,
    code: 'OBS2612060001',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-no-service',
    channelType: 'NO_SERVICE',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 2, lockedQty: 0 }],
    omsStatus: 'draft',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T01:00:00Z',
  },
  {
    id: 2,
    code: 'OBS2612060002',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 0 }],
    omsStatus: 'pending_submit',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T01:10:00Z',
  },
  {
    id: 3,
    code: 'OBS2612060003',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 2, lockedQty: 2 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '11.800000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: 'UPS',
    routingZone: 2,
    routingTrace: '候选仓[MUSEZIYING:zone5,DEVWH01:zone2] 按 UPS zone 更小选中 DEVWH01',
    createdAtIso: '2026-12-06T01:20:00Z',
  },
  {
    id: 4,
    code: 'OBS2612060004',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [
      { sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 },
      { sku: 'MUSETESTSKU02-BIG', qty: 1, lockedQty: 1 },
    ],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'picking',
    interceptionStatus: 'NONE',
    waveCode: 'W2612060001',
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '34.000000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T01:30:00Z',
  },
  {
    id: 5,
    code: 'OBS2612060005',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 2, lockedQty: 2 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending_review',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [
      {
        parcelNo: 1,
        weightKg: null,
        lengthCm: null,
        widthCm: null,
        heightCm: null,
        zone: null,
        status: 'pending',
      },
    ],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '11.800000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T01:40:00Z',
  },
  {
    id: 6,
    code: 'OBS2612060006',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending_outbound',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [
      {
        parcelNo: 1,
        weightKg: 0.5,
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        zone: null,
        status: 'pending',
      },
    ],
    reviewed: true,
    reviewedQty: 1,
    weighedWeightKg: 0.5,
    zone: null,
    trialAmount: '6.500000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T01:50:00Z',
  },
  {
    id: 7,
    code: 'OBS2612060007',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-no-service',
    channelType: 'NO_SERVICE',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '6.500000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T02:00:00Z',
  },
  {
    id: 8,
    code: 'OBS2612060008',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-jdt-gofo',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    recipientState: 'IL',
    recipientCity: 'Chicago',
    recipientZip: '60601',
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 0 }],
    omsStatus: 'exception',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '0.000000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T02:10:00Z',
  },
  {
    id: 9,
    code: 'OBS2612060009',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 }],
    omsStatus: 'shipped',
    wmsStatus: 'shipped',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [
      {
        parcelNo: 1,
        weightKg: 0.5,
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        zone: 'Z2',
        status: 'shipped',
      },
    ],
    reviewed: true,
    reviewedQty: 1,
    weighedWeightKg: 0.5,
    zone: 'Z2',
    trialAmount: '6.500000',
    feeAmount: '6.500000',
    feeDocCode: 'FD-OBS2612060009',
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T00:30:00Z',
  },
  {
    id: 10,
    code: 'OBS2612060010',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'picking',
    interceptionStatus: 'REQUESTED',
    waveCode: 'W2612060001',
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '6.500000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T02:20:00Z',
  },
  {
    id: 11,
    code: 'OBS2612060011',
    customerCode: '5PAE009',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-no-service',
    channelType: 'NO_SERVICE',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 1 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending_review',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [
      {
        parcelNo: 1,
        weightKg: null,
        lengthCm: null,
        widthCm: null,
        heightCm: null,
        zone: null,
        status: 'pending',
      },
    ],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '6.500000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T02:30:00Z',
  },
  {
    id: 12,
    code: 'OBS2612060012',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    ...BASE_RECIPIENT,
    lines: [{ sku: 'MUSETESTSKU01', qty: 3, lockedQty: 3 }],
    omsStatus: 'warehouse_processing',
    wmsStatus: 'pending',
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: '13.000000',
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T02:40:00Z',
  },
]

export const MOCK_OUTBOUND_EXCEPTIONS: OutboundExceptionRecord[] = [
  {
    id: 'EXC-OBS2612060008',
    outboundCode: 'OBS2612060008',
    customerCode: '5PAE001',
    type: '分区称重校验',
    reason: '分区称重校验：收件邮编超出物流渠道的分区范围',
    status: 'OPEN',
    omsVisible: true,
    createdAtIso: '2026-12-06T02:10:00Z',
  },
]

export const MOCK_INTERCEPTIONS: InterceptionRequestRecord[] = [
  {
    id: 'INT-261206-001',
    outboundCode: 'OBS2612060010',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    stage: 'IN_WAVE',
    status: 'REQUESTED',
    completionMode: null,
    rejectReason: null,
    returnToStockDocNo: null,
    createdAtIso: '2026-12-06T02:25:00Z',
  },
]

export const MOCK_WAVES: WaveRecord[] = [
  {
    code: 'W2612060001',
    warehouseCode: 'MUSEZIYING',
    ruleName: null,
    orderCodes: ['OBS2612060004', 'OBS2612060010'],
    status: 'picking',
    picker: '仓库操作员A',
  },
]

export const MOCK_RETURN_TO_STOCK: ReturnToStockRecord[] = []
