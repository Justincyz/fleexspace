import { MOCK_FEE_ITEMS } from './pricing'
import { MOCK_INBOUND_ORDERS } from './inbound'
import { MOCK_OUTBOUND_ORDERS } from './outbound'
import { addMoney, moneyToMicro, sumMoney } from './money'
import { statusLabel } from './status'
import type { GenericFeeRecord } from './generic-fee'
import {
  ATTACHMENT_CAPACITY_DEFAULT_LIMIT_BYTES,
  validateAnnouncementAttachmentFile,
  type AnnouncementAttachmentDownload,
  type AnnouncementAttachmentUploadFile,
  type AnnouncementAttachmentUploadProgress,
} from './announcements'

/**
 * 费用与监管共享口径（第 5 波）：费用单双面、账单全链、资金流水、充值审核、
 * 任务中心、预警消息、全局订单监管、OMS 我的账户。
 * 字段名与枚举对齐 contracts v1.0.1（omp/oms.openapi.yaml）与后端实体
 * （FeeDocument/Bill/BalanceFlow/AsyncTask/RechargeOrder/WarningEvent），
 * 口径以后端已落实现为准（WP-07 §10 / WP-09 §13）：页面只呈现与调用本模块。
 * 状态枚举用后端大写码（UNBILLED/…），与 status.ts 小写状态字典一一对应。
 */

// ---------------------------------------------------------------------------
// 数据契约（字段名对齐后端实体与契约）
// ---------------------------------------------------------------------------

export type FeeDocumentStatus = 'UNBILLED' | 'BILLED' | 'POSTED'
export type FeeDocumentSourceType = 'INBOUND' | 'RETURN' | 'OUTBOUND' | 'RENT'
export type FeeDocumentCostStatus = 'NOT_CALCULATED' | 'CALCULATED'
export type FeeLineSide = 'RECEIVABLE' | 'COST'

export interface FeeDocumentLineRecord {
  side: FeeLineSide
  feeItemId: string | null
  feeItemName: string
  qty: number
  /** 6 位规范金额字符串 */
  unitPrice: string
  amount: string
  calcTrace: string | null
  adjustment: boolean
}

export interface FeeDocumentRecord {
  id: number
  docNo: string
  sourceType: FeeDocumentSourceType
  sourceDocNo: string
  customerCode: string
  warehouseCode: string
  /** 业务日期（仓库时区） */
  businessDate: string
  currency: string
  status: FeeDocumentStatus
  planCode: string | null
  /** 结算金额：未计费为 null（明示未计费，不过账） */
  settlementAmount: string | null
  adjusted: boolean
  costStatus: FeeDocumentCostStatus
  costTotalAmount: string | null
  costNote: string | null
  billDocNo: string | null
  lines: FeeDocumentLineRecord[]
  createdAtIso: string
}

export type BillStatus = 'UNRECONCILED' | 'RECONCILING' | 'RECONCILED' | 'WRITTEN_OFF' | 'DISCARDED'
export type BillWriteOffState = 'NONE' | 'PARTIAL' | 'FULL'

export interface BillRecord {
  id: number
  docNo: string
  customerCode: string
  currency: string
  periodStart: string
  periodEnd: string
  totalAmount: string
  status: BillStatus
  writtenOffAmount: string
  feeDocNos: string[]
  /** 汇集的通用费用记录单号（D0003；可与费用单混合，也可只含通用费用） */
  genericFeeDocNos: string[]
  createdAtIso: string
}

export type BalanceFlowType =
  | 'FEE_CHARGE'
  | 'ADJUSTMENT_CHARGE'
  | 'ADJUSTMENT_REVERSAL'
  | 'RECALC_DELTA'
  | 'RECHARGE_CREDIT'
  | 'GENERIC_FEE_CHARGE'
  | 'GENERIC_FEE_REVERSAL'

export interface BalanceFlowRecord {
  id: number
  customerCode: string
  currency: string
  type: BalanceFlowType
  /** 带符号金额：扣费为负、入账为正 */
  amount: string
  balanceAfter: string
  refType: string
  refDocNo: string
  note: string
  createdAtIso: string
}

export type AsyncTaskType = 'BILL_EXPORT' | 'RECALCULATION'
export type AsyncTaskStatus = 'SUCCESS' | 'FAILED'

export interface AsyncTaskRecord {
  id: number
  type: AsyncTaskType
  status: AsyncTaskStatus
  dataSource: string
  docCount: number
  successCount: number
  failureCount: number
  failureReason: string | null
  fileName: string | null
  /** 任务详情回读的文件字节（base64）；列表行不载，缺省 undefined */
  fileContent?: string | null
  createdAtIso: string
}

export type RechargeStatus = 'PENDING' | 'APPROVED' | 'REJECTED'

export interface RechargeRecord {
  id: number
  docNo: string
  customerCode: string
  currency: string
  amount: string
  serialNo: string | null
  voucherRef: string | null
  status: RechargeStatus
  auditedBy: string | null
  auditNote: string | null
  createdAtIso: string
}

export interface WarningMessageRecord {
  id: number
  warningType: string
  customerCode: string | null
  message: string
  handled: boolean
  createdAtIso: string
}

export interface CustomerBalanceRecord {
  customerCode: string
  currency: string
  balance: string
  /** 授信额度（按币种，D0006/P0004 口径） */
  creditLimit: string
  warningBalance: string
}

// ---------------------------------------------------------------------------
// 呈现字典
// ---------------------------------------------------------------------------

export const FEE_DOCUMENT_STATUS_LABELS: Record<FeeDocumentStatus, string> = {
  UNBILLED: '未计费',
  BILLED: '已计费',
  POSTED: '已出账',
}
export const BILL_STATUS_LABELS: Record<BillStatus, string> = {
  UNRECONCILED: '未对账',
  RECONCILING: '对账中',
  RECONCILED: '已对账',
  WRITTEN_OFF: '已核销',
  DISCARDED: '已废弃',
}
export const BALANCE_FLOW_TYPE_LABELS: Record<BalanceFlowType, string> = {
  FEE_CHARGE: '费用扣费',
  ADJUSTMENT_CHARGE: '费用补收',
  ADJUSTMENT_REVERSAL: '调整冲回',
  RECALC_DELTA: '重算轧差',
  RECHARGE_CREDIT: '充值入账',
  GENERIC_FEE_CHARGE: '通用费用扣费',
  GENERIC_FEE_REVERSAL: '通用费用冲回',
}
export const TASK_TYPE_LABELS: Record<AsyncTaskType, string> = {
  BILL_EXPORT: '账单导出',
  RECALCULATION: '费用单重新计费',
}
export const RECHARGE_STATUS_LABELS: Record<RechargeStatus, string> = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
}

// ---------------------------------------------------------------------------
// 充值凭证附件（backend §125/§126，契约 OMS v1.0.37 / OMP v1.0.51）：
// 充值单子资源，同公告附件口径——multipart 单文件流式 ≤10MB + 文件头
// 校验 + ClamAV fail-closed，单单最多 5 份，仅待审单可上传；下载经
// 后端鉴权代理仅 READY，隔离件 QUARANTINED 呈现状态不可下载。
// ---------------------------------------------------------------------------

export type RechargeVoucherStatus = 'READY' | 'QUARANTINED' | 'REMOVED'
export type RechargeVoucherScanStatus = 'PASSED' | 'INFECTED' | 'NOT_SCANNED'

/** 凭证附件页面形（后端 VoucherDto 逐字对齐，storage_key 永不回前端） */
export interface RechargeVoucherAttachment {
  id: number
  rechargeOrderId: number
  fileName: string
  extension: string
  contentType: string | null
  sizeBytes: number
  status: RechargeVoucherStatus
  scanStatus: RechargeVoucherScanStatus
  /** 仅 READY 为 true；页面不得仅凭状态自行伪造下载入口 */
  downloadable: boolean
}

export const RECHARGE_VOUCHER_MAX_COUNT = 5

export const RECHARGE_VOUCHER_STATUS_LABELS: Record<RechargeVoucherStatus, string> = {
  READY: '可下载',
  QUARANTINED: '已隔离',
  // backend §152 保留期清理：终态单凭证超期删文件体、行留痕，不可下载
  REMOVED: '已清理（保留期）',
}

export const RECHARGE_VOUCHER_SCAN_LABELS: Record<RechargeVoucherScanStatus, string> = {
  PASSED: '扫描通过',
  INFECTED: '扫描命中',
  NOT_SCANNED: '未扫描',
}

/**
 * 凭证清单追加去重（同 D-89-01 口径）：上传在途合并后两路回同一
 * attachment，按 id 去重只呈现一行；不同 id 正常追加。
 */
export function appendRechargeVoucher(
  list: RechargeVoucherAttachment[],
  attachment: RechargeVoucherAttachment,
): RechargeVoucherAttachment[] {
  return list.some((item) => item.id === attachment.id) ? list : [...list, attachment]
}

/**
 * mock 本地凭证引擎（同后端 RechargeVoucherService 语义）：文件体只存
 * 页面持有的 Blob Map；上传校验顺序——待审 → 文件名/内容（复用公告
 * 附件同一校验组件口径）→ 数量上限在内容校验前同后端（先数量后存储）；
 * 扫描服务 mock 未配置，如实落 NOT_SCANNED 不伪造 PASSED，因此 mock
 * 不产生 QUARANTINED（隔离呈现由 real DTO 覆盖）。
 */
export interface LocalRechargeVoucherStore {
  byRecharge: Map<number, RechargeVoucherAttachment[]>
  bodies: Map<string, Blob>
  nextId: number
}

const MOCK_VOUCHER_PNG_BYTES = new Uint8Array([
  0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
])

function voucherBodyKey(rechargeId: number, attachmentId: number): string {
  return `${rechargeId}:${attachmentId}`
}

/** 为 mock 页面创建凭证仓库；种子待审/已通过单各带一份 READY 演示凭证。 */
export function createLocalRechargeVoucherStore(
  rows: RechargeRecord[] = MOCK_RECHARGES,
): LocalRechargeVoucherStore {
  const byRecharge = new Map<number, RechargeVoucherAttachment[]>()
  const bodies = new Map<string, Blob>()
  let nextId = 9001
  for (const row of rows) {
    if (!row.voucherRef) continue
    const fileName = row.voucherRef.split('/').pop() ?? row.voucherRef
    const attachment: RechargeVoucherAttachment = {
      id: nextId,
      rechargeOrderId: row.id,
      fileName,
      extension: 'png',
      contentType: 'image/png',
      sizeBytes: MOCK_VOUCHER_PNG_BYTES.length,
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    }
    nextId += 1
    byRecharge.set(row.id, [attachment])
    bodies.set(
      voucherBodyKey(row.id, attachment.id),
      new Blob([MOCK_VOUCHER_PNG_BYTES.slice().buffer], { type: 'image/png' }),
    )
  }
  return { byRecharge, bodies, nextId }
}

/**
 * mock 跨页共享凭证仓库单例（深挖二十八轮，销 §118 登记）：同一端内
 * 跨页同仓——OMP 审核页与公告页容量水位同仓、OMS 充值页离页回页保留，
 * 不再各页一份种子仓。注意三端是三个独立 SPA，模块单例跨不了端：
 * OMS 上传在 OMP 仍不可见（mock 限制，real 口径不受影响，登记 §119）。
 * reset 供测试隔离与演示重置（回种子态）。
 */
let sharedVoucherStore: LocalRechargeVoucherStore | null = null

export function sharedLocalRechargeVoucherStore(): LocalRechargeVoucherStore {
  sharedVoucherStore ??= createLocalRechargeVoucherStore()
  return sharedVoucherStore
}

export function resetSharedLocalRechargeVoucherStore(): void {
  sharedVoucherStore = null
}

/** mock 凭证已用字节（READY+QUARANTINED，backend §148 与公告附件共池计量） */
export function rechargeVoucherBytesLocal(store: LocalRechargeVoucherStore): number {
  let used = 0
  for (const list of store.byRecharge.values()) {
    for (const att of list) {
      if (att.status === 'READY' || att.status === 'QUARANTINED') used += att.sizeBytes
    }
  }
  return used
}

export function listRechargeVouchersLocal(
  store: LocalRechargeVoucherStore,
  rechargeId: number,
): RechargeVoucherAttachment[] {
  return (store.byRecharge.get(rechargeId) ?? []).map((att) => ({ ...att }))
}

/** 凭证保留期清理结果（与后端 VoucherRetentionCleanupView 逐字对齐） */
export interface VoucherRetentionCleanupResult {
  enabled: boolean
  dryRun: boolean
  retentionDays: number
  candidates: number
  removed: number
  removedBytes: number
  deleteFailures: number
}

/** 保留天数校验（backend §153：显式给出 1~36500，财务年限不取隐藏默认） */
export function assertVoucherRetentionDays(retentionDays: number): void {
  if (!Number.isInteger(retentionDays) || retentionDays < 1 || retentionDays > 36500) {
    throw new Error('凭证保留天数须为 1~36500 的整数（显式给出，不取隐藏默认）')
  }
}

/**
 * mock 凭证保留期手动清理（同后端 VoucherRetentionService 口径）：
 * 终态单（APPROVED/REJECTED）READY/QUARANTINED 凭证超期为候选，
 * 待审永不清；dryRun 只报不删；真清标 REMOVED 留痕 + 删文件体。
 * mock 凭证无上传时刻，以充值单 createdAtIso 为时界（明示近似）。
 */
export function cleanupVoucherRetentionLocal(
  store: LocalRechargeVoucherStore,
  recharges: RechargeRecord[],
  retentionDays: number,
  dryRun: boolean,
  nowMs: number = Date.now(),
): VoucherRetentionCleanupResult {
  assertVoucherRetentionDays(retentionDays)
  const cutoff = nowMs - retentionDays * 86_400_000
  const terminalOld = new Set(
    recharges
      .filter((r) => r.status !== 'PENDING' && Date.parse(r.createdAtIso) < cutoff)
      .map((r) => r.id),
  )
  let candidates = 0
  let removed = 0
  let removedBytes = 0
  for (const [rechargeId, list] of store.byRecharge) {
    if (!terminalOld.has(rechargeId)) continue
    for (const att of list) {
      if (att.status !== 'READY' && att.status !== 'QUARANTINED') continue
      candidates += 1
      if (!dryRun) {
        att.status = 'REMOVED'
        att.downloadable = false
        store.bodies.delete(voucherBodyKey(rechargeId, att.id))
        removed += 1
        removedBytes += att.sizeBytes
      }
    }
  }
  return {
    enabled: true,
    dryRun,
    retentionDays,
    candidates,
    removed: dryRun ? 0 : removed,
    removedBytes: dryRun ? 0 : removedBytes,
    deleteFailures: 0,
  }
}

/** mock 上传：仅待审、最多 5 份、文件头校验；失败抛后端同文案明示。 */
export async function uploadRechargeVoucherLocal(
  store: LocalRechargeVoucherStore,
  recharge: RechargeRecord,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
  options: { capacityLimitBytes?: number; announcementBytes?: number } = {},
): Promise<RechargeVoucherAttachment> {
  if (recharge.status !== 'PENDING') {
    throw new Error(`只有待审充值单可上传凭证，当前: ${recharge.status}`)
  }
  const existing = store.byRecharge.get(recharge.id) ?? []
  if (existing.length >= RECHARGE_VOUCHER_MAX_COUNT) {
    throw new Error(`凭证附件最多 ${RECHARGE_VOUCHER_MAX_COUNT} 个`)
  }
  onProgress?.({ loaded: 0, total: file.size, percent: 0 })
  const validated = await validateAnnouncementAttachmentFile(file)
  if (!validated.ok || !validated.value) {
    // 空文件/超限文案与后端凭证面同口径（其余校验文案同公告附件组件）
    const message = validated.message
      .replace('附件文件为空', '凭证附件文件为空')
      .replace('附件大小超过上限', '凭证附件大小超过上限')
    throw new Error(message)
  }
  // 容量共池守卫（backend §148）：公告+凭证合并计量，超限拒收同后端原文。
  // 凭证仓跨页单例（深挖二十八轮）；announcementBytes 由调用方按种子口径传入。
  const capacityLimit = options.capacityLimitBytes ?? ATTACHMENT_CAPACITY_DEFAULT_LIMIT_BYTES
  const capacityUsed =
    Math.max(0, options.announcementBytes ?? 0) + rechargeVoucherBytesLocal(store)
  if (capacityUsed + validated.value.sizeBytes > capacityLimit) {
    throw new Error(
      `附件卷租户容量已达上限，拒绝新上传: usedBytes=${capacityUsed}, incomingBytes=${validated.value.sizeBytes}, limitBytes=${capacityLimit}`,
    )
  }
  const attachment: RechargeVoucherAttachment = {
    id: store.nextId,
    rechargeOrderId: recharge.id,
    fileName: validated.value.fileName,
    extension: validated.value.extension,
    contentType: validated.value.contentType,
    sizeBytes: validated.value.sizeBytes,
    status: 'READY',
    scanStatus: 'NOT_SCANNED',
    downloadable: true,
  }
  store.nextId += 1
  store.byRecharge.set(recharge.id, [...existing, attachment])
  store.bodies.set(
    voucherBodyKey(recharge.id, attachment.id),
    new Blob([validated.value.bytes.slice().buffer], {
      type: attachment.contentType ?? undefined,
    }),
  )
  onProgress?.({ loaded: attachment.sizeBytes, total: attachment.sizeBytes, percent: 100 })
  return { ...attachment }
}

/** mock 下载：仅 READY 且文件体存在，否则统一「凭证附件不存在」同后端 404。 */
export function downloadRechargeVoucherLocal(
  store: LocalRechargeVoucherStore,
  rechargeId: number,
  attachmentId: number,
): AnnouncementAttachmentDownload {
  const attachment = (store.byRecharge.get(rechargeId) ?? []).find((att) => att.id === attachmentId)
  const body = store.bodies.get(voucherBodyKey(rechargeId, attachmentId))
  if (!attachment || !attachment.downloadable || attachment.status !== 'READY' || !body) {
    throw new Error(`凭证附件不存在: ${attachmentId}`)
  }
  return {
    fileName: attachment.fileName,
    contentType: attachment.contentType ?? 'application/octet-stream',
    sizeBytes: body.size,
    blob: body,
  }
}
/** 手动调整的恒定明示文案（后端 FeeDocumentAdjustmentService 同口径） */
export const ADJUSTMENT_WARNING = '调整后不可重新计费：调整金额将在出账（账单生成）时合并过账。'

// ---------------------------------------------------------------------------
// Mock 种子（MUSETEST 对象，与批次实测锚点对齐）
// ---------------------------------------------------------------------------

export const MOCK_FEE_DOCUMENTS: FeeDocumentRecord[] = [
  {
    id: 1,
    docNo: 'FD-OBS0012611210RS',
    sourceType: 'OUTBOUND',
    sourceDocNo: 'OBS0012611210RS',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-21',
    currency: 'USD',
    status: 'BILLED',
    planCode: 'QS26112100',
    settlementAmount: '6.500000',
    adjusted: false,
    costStatus: 'CALCULATED',
    costTotalAmount: '2.400000',
    costNote: null,
    billDocNo: null,
    lines: [
      {
        side: 'RECEIVABLE',
        feeItemId: 'fi-out-handling',
        feeItemName: '出库操作费',
        qty: 1,
        unitPrice: '1.000000',
        amount: '1.000000',
        calcTrace: '按件 1 × 1.0000',
        adjustment: false,
      },
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '物流费（No_Shipping_Service）',
        qty: 1,
        unitPrice: '5.000000',
        amount: '5.000000',
        calcTrace: '分区 Z1（ZIP 90210）× 1kg 段总价 5.0000',
        adjustment: false,
      },
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '燃油附加费（方案级 10%）',
        qty: 1,
        unitPrice: '0.500000',
        amount: '0.500000',
        calcTrace: '基础运费 5.0000 × 10%',
        adjustment: false,
      },
      {
        side: 'COST',
        feeItemId: 'fi-out-handling',
        feeItemName: '出库操作费（成本）',
        qty: 1,
        unitPrice: '0.400000',
        amount: '0.400000',
        calcTrace: '应付方案同事实重演',
        adjustment: false,
      },
      {
        side: 'COST',
        feeItemId: null,
        feeItemName: '物流费（成本）',
        qty: 1,
        unitPrice: '2.000000',
        amount: '2.000000',
        calcTrace: '成本侧物流费重放',
        adjustment: false,
      },
    ],
    createdAtIso: '2026-11-21T18:02:11.000Z',
  },
  {
    id: 2,
    docNo: 'FD-OBS-HEAVY-34',
    sourceType: 'OUTBOUND',
    sourceDocNo: 'OBS-HEAVY-001',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-23',
    currency: 'USD',
    status: 'BILLED',
    planCode: 'QS26112100',
    settlementAmount: '34.000000',
    adjusted: false,
    costStatus: 'CALCULATED',
    costTotalAmount: '9.200000',
    costNote: null,
    billDocNo: null,
    lines: [
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '物流费（总价段封顶 + 续重）',
        qty: 1,
        unitPrice: '30.000000',
        amount: '30.000000',
        calcTrace: '30kg 段封顶 20.0000 + 续重 5kg × 2.0000',
        adjustment: false,
      },
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '燃油附加费（方案级 10%）',
        qty: 1,
        unitPrice: '3.000000',
        amount: '3.000000',
        calcTrace: '基础运费 30.0000 × 10%',
        adjustment: false,
      },
      {
        side: 'RECEIVABLE',
        feeItemId: 'fi-out-handling',
        feeItemName: '出库操作费',
        qty: 1,
        unitPrice: '1.000000',
        amount: '1.000000',
        calcTrace: '按件 1 × 1.0000',
        adjustment: false,
      },
      {
        side: 'COST',
        feeItemId: null,
        feeItemName: '物流费（成本）',
        qty: 1,
        unitPrice: '9.200000',
        amount: '9.200000',
        calcTrace: '成本侧物流费重放',
        adjustment: false,
      },
    ],
    createdAtIso: '2026-11-23T17:44:02.000Z',
  },
  {
    id: 3,
    docNo: 'FD-IB-JDT-2640',
    sourceType: 'INBOUND',
    sourceDocNo: 'IB-JDT-001',
    customerCode: '5PAE003',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-24',
    currency: 'USD',
    status: 'BILLED',
    planCode: 'QS26112400',
    settlementAmount: '26.400000',
    adjusted: false,
    costStatus: 'NOT_CALCULATED',
    costTotalAmount: null,
    costNote: '未计成本：无生效应付方案，利润口径不可用',
    billDocNo: null,
    lines: [
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '超SKU上架费',
        qty: 16,
        unitPrice: '0.150000',
        amount: '2.400000',
        calcTrace: '超 SKU 件数 16 × 0.1500',
        adjustment: false,
      },
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '散货卸货费',
        qty: 12,
        unitPrice: '2.000000',
        amount: '24.000000',
        calcTrace: '合格箱数 12 × 2.0000（单箱 ≤ 50lb）',
        adjustment: false,
      },
    ],
    createdAtIso: '2026-11-24T16:20:31.000Z',
  },
  {
    id: 4,
    docNo: 'FD-RENT-J11-001',
    sourceType: 'RENT',
    sourceDocNo: 'TR#20261125001007',
    customerCode: '5PAE002',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-25',
    currency: 'USD',
    status: 'BILLED',
    planCode: 'QS26112501',
    settlementAmount: '0.010000',
    adjusted: false,
    costStatus: 'NOT_CALCULATED',
    costTotalAmount: null,
    costNote: '未计成本：无生效应付方案，利润口径不可用',
    billDocNo: null,
    lines: [
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '仓租（按库龄档日结）',
        qty: 1,
        unitPrice: '0.010000',
        amount: '0.010000',
        calcTrace: '仓租日期 2026-11-25 / 库存类型 产品 / 计费体积 0.0100 m³ / 批次日 2026-11-24',
        adjustment: false,
      },
    ],
    createdAtIso: '2026-11-26T03:00:00.000Z',
  },
  {
    id: 5,
    docNo: 'FD-OUT-NOPLAN-001',
    sourceType: 'OUTBOUND',
    sourceDocNo: 'OBS-N1-001',
    customerCode: '5PAE006',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-26',
    currency: 'USD',
    status: 'UNBILLED',
    planCode: null,
    settlementAmount: null,
    adjusted: false,
    costStatus: 'NOT_CALCULATED',
    costTotalAmount: null,
    costNote: '未计成本：无生效应付方案，利润口径不可用',
    billDocNo: null,
    lines: [],
    createdAtIso: '2026-11-26T15:09:54.000Z',
  },
  {
    id: 6,
    docNo: 'FD-OBS-POSTED-2685',
    sourceType: 'OUTBOUND',
    sourceDocNo: 'OBS-BATCH-M1',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    businessDate: '2026-11-25',
    currency: 'USD',
    status: 'POSTED',
    planCode: 'QS26112100',
    settlementAmount: '26.850000',
    adjusted: true,
    costStatus: 'CALCULATED',
    costTotalAmount: '8.100000',
    costNote: null,
    billDocNo: 'BL#26112500',
    lines: [
      {
        side: 'RECEIVABLE',
        feeItemId: null,
        feeItemName: '汇集费用（6 单代表行）',
        qty: 1,
        unitPrice: '26.850000',
        amount: '26.850000',
        calcTrace: '账单 BL#26112500 汇集总额（种子仅保留代表行）',
        adjustment: false,
      },
      {
        side: 'COST',
        feeItemId: null,
        feeItemName: '汇集成本（代表行）',
        qty: 1,
        unitPrice: '8.100000',
        amount: '8.100000',
        calcTrace: '成本侧同单重演',
        adjustment: false,
      },
    ],
    createdAtIso: '2026-11-25T13:31:00.000Z',
  },
]

export const MOCK_BILLS: BillRecord[] = [
  {
    id: 1,
    docNo: 'BL#26112500',
    customerCode: '5PAE001',
    currency: 'USD',
    periodStart: '2026-11-25',
    periodEnd: '2026-11-25',
    totalAmount: '26.850000',
    status: 'WRITTEN_OFF',
    writtenOffAmount: '26.850000',
    feeDocNos: ['FD-OBS-POSTED-2685'],
    genericFeeDocNos: [],
    createdAtIso: '2026-11-25T14:02:00.000Z',
  },
  {
    id: 2,
    docNo: 'BL-JDT-UNRECONCILED',
    customerCode: '5PAE003',
    currency: 'USD',
    periodStart: '2026-11-24',
    periodEnd: '2026-11-24',
    totalAmount: '26.850000',
    status: 'UNRECONCILED',
    writtenOffAmount: '0.000000',
    feeDocNos: [],
    genericFeeDocNos: [],
    createdAtIso: '2026-11-26T09:12:00.000Z',
  },
  {
    id: 3,
    docNo: 'BL-JDT-RECONCILING',
    customerCode: '5PAE003',
    currency: 'USD',
    periodStart: '2026-11-26',
    periodEnd: '2026-11-28',
    totalAmount: '47.613800',
    status: 'RECONCILING',
    writtenOffAmount: '0.000000',
    feeDocNos: [],
    genericFeeDocNos: [],
    createdAtIso: '2026-11-29T10:41:00.000Z',
  },
]

/**
 * mock 费用单/账单同账单例（深挖三十轮，仿 §119 凭证仓范式）：费用页
 * 调整、账单页生成/审核/核销/废弃、成本对账、OMS 账单/账户卡同读
 * 一本账，不再各页克隆种子互不可见。注意三端是三个独立 SPA，模块
 * 单例跨不了端：OMP 生成账单在 OMS 仍不可见（mock 限制，real 口径
 * 不受影响）。新账单 id/单号序号由 nextBillId/nextBillSeq 递增分配
 * （见 generateBill），reset 供测试隔离与演示重置（回种子态）。
 */
export interface MockBillingState {
  feeDocuments: FeeDocumentRecord[]
  bills: BillRecord[]
  nextBillId: number
  nextBillSeq: number
}

export function createMockBillingState(): MockBillingState {
  return {
    feeDocuments: structuredClone(MOCK_FEE_DOCUMENTS),
    bills: structuredClone(MOCK_BILLS),
    nextBillId: Math.max(0, ...MOCK_BILLS.map((b) => b.id)) + 1,
    nextBillSeq: 1,
  }
}

let sharedBillingState: MockBillingState | null = null

export function sharedMockBillingState(): MockBillingState {
  sharedBillingState ??= createMockBillingState()
  return sharedBillingState
}

export function resetSharedMockBillingState(): void {
  sharedBillingState = null
}

/** 下一张自动账单号预览（不分配）：BL-<日期段>-<序号三位>，序号单例递增 */
export function peekMockBillDocNo(state: MockBillingState, dateCompact = '20261206'): string {
  return `BL-${dateCompact}-${String(state.nextBillSeq).padStart(3, '0')}`
}

export const MOCK_BALANCE_FLOWS: BalanceFlowRecord[] = [
  // 5PAE001 链：期初 31.600000 → 链尾 12.600000（与客户档案余额同源）
  {
    id: 1,
    customerCode: '5PAE001',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-6.500000',
    balanceAfter: '25.100000',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-OBS0012611210RS',
    note: '出库费用单计费过账',
    createdAtIso: '2026-11-21T18:02:11.000Z',
  },
  {
    id: 2,
    customerCode: '5PAE001',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-34.000000',
    balanceAfter: '-8.900000',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-OBS-HEAVY-34',
    note: '出库费用单计费过账（实扣超试算，余额扣负落异常单）',
    createdAtIso: '2026-11-23T17:44:02.000Z',
  },
  {
    id: 3,
    customerCode: '5PAE001',
    currency: 'USD',
    type: 'RECHARGE_CREDIT',
    amount: '21.500000',
    balanceAfter: '12.600000',
    refType: 'RECHARGE',
    refDocNo: 'RC-261124-001',
    note: '充值审核通过入账',
    createdAtIso: '2026-11-24T09:15:00.000Z',
  },
  // 5PAE003 链：期初 318.431500 → 鲸达通 VIP FedEx 四票 → 链尾 270.817500（批次 V 锚点）。
  // 期初按 D0008 行级舍入口径取 318.4315：领星原账期初 318.4313 与四票展示合计之间
  // 存在 0.0002 的展示/入账不一致（D0008 定为不复刻），本链以三值恒等口径自洽呈现。
  {
    id: 4,
    customerCode: '5PAE003',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-13.612900',
    balanceAfter: '304.818600',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-JDT-FEDEX-G1',
    note: 'FedEx Ground 1LB（运费 7.6719 + 住宅 2.4931 + 燃油 2.9479 + 处理费 0.5）',
    createdAtIso: '2026-11-28T12:03:11.000Z',
  },
  {
    id: 5,
    customerCode: '5PAE003',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-13.762900',
    balanceAfter: '291.055700',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-JDT-FEDEX-G4',
    note: 'FedEx Ground 4LB（处理费落 2.2–5lb 档 0.65）',
    createdAtIso: '2026-11-28T12:05:47.000Z',
  },
  {
    id: 6,
    customerCode: '5PAE003',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-10.044100',
    balanceAfter: '281.011600',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-JDT-FEDEX-E1',
    note: 'FedEx Economy 1LB',
    createdAtIso: '2026-11-28T12:08:19.000Z',
  },
  {
    id: 7,
    customerCode: '5PAE003',
    currency: 'USD',
    type: 'FEE_CHARGE',
    amount: '-10.194100',
    balanceAfter: '270.817500',
    refType: 'FEE_DOCUMENT',
    refDocNo: 'FD-JDT-FEDEX-E4',
    note: 'FedEx Economy 4LB',
    createdAtIso: '2026-11-28T12:11:52.000Z',
  },
]

export const MOCK_TASKS: AsyncTaskRecord[] = [
  {
    id: 1,
    type: 'BILL_EXPORT',
    status: 'SUCCESS',
    dataSource: '账单导出 BL#26112500',
    docCount: 1,
    successCount: 1,
    failureCount: 0,
    failureReason: null,
    fileName: 'Bill_5PAE001_2026-11-25~2026-11-25_20261125140200.xlsx',
    createdAtIso: '2026-11-25T14:02:00.000Z',
  },
  {
    id: 2,
    type: 'RECALCULATION',
    status: 'FAILED',
    dataSource: '费用单重新计费 FD-OUT-NOPLAN-001',
    docCount: 1,
    successCount: 0,
    failureCount: 1,
    failureReason: '未找到对应的方案',
    fileName: null,
    createdAtIso: '2026-11-26T15:30:00.000Z',
  },
  {
    id: 3,
    type: 'RECALCULATION',
    status: 'SUCCESS',
    dataSource: '费用单重新计费 FD-OBS0012611210RS',
    docCount: 1,
    successCount: 1,
    failureCount: 0,
    failureReason: null,
    fileName: null,
    createdAtIso: '2026-11-26T16:01:00.000Z',
  },
]

export const MOCK_RECHARGES: RechargeRecord[] = [
  {
    id: 1,
    docNo: 'RC-261128-001',
    customerCode: '5PAE003',
    currency: 'USD',
    amount: '500.000000',
    serialNo: 'BANK-TRX-8841（OCR 识别，待核）',
    voucherRef: 'voucher/rc-261128-001.png',
    status: 'PENDING',
    auditedBy: null,
    auditNote: null,
    createdAtIso: '2026-11-28T08:40:00.000Z',
  },
  {
    id: 2,
    docNo: 'RC-261124-001',
    customerCode: '5PAE001',
    currency: 'USD',
    amount: '21.500000',
    serialNo: 'BANK-TRX-2210',
    voucherRef: 'voucher/rc-261124-001.png',
    status: 'APPROVED',
    auditedBy: 'ruibokeji',
    auditNote: null,
    createdAtIso: '2026-11-24T09:10:00.000Z',
  },
  {
    id: 3,
    docNo: 'RC-261127-002',
    customerCode: '5PAE006',
    currency: 'USD',
    amount: '80.000000',
    serialNo: null,
    voucherRef: null,
    status: 'REJECTED',
    auditedBy: 'ruibokeji',
    auditNote: '凭证不清晰，无法核对流水号',
    createdAtIso: '2026-11-27T11:26:00.000Z',
  },
]

export const MOCK_WARNING_MESSAGES: WarningMessageRecord[] = [
  {
    id: 1,
    warningType: 'BALANCE',
    customerCode: '5PAE002',
    message: '[USD] 客户 5PAE002 可下单金额 -0.1200 低于预警余额 10.0000',
    handled: false,
    createdAtIso: '2026-11-26T03:05:00.000Z',
  },
  {
    id: 2,
    warningType: 'PLAN_EXPIRED',
    customerCode: '5PAE004',
    message: '报价方案 QS26112600 已到期并自动流转为已过期，停止计费',
    handled: false,
    createdAtIso: '2026-11-27T00:05:00.000Z',
  },
  {
    id: 3,
    warningType: 'BALANCE',
    customerCode: '5PAE001',
    message: '[USD] 客户 5PAE001 余额扣至 -8.9000（实扣超试算），已生成异常单',
    handled: true,
    createdAtIso: '2026-11-23T17:44:03.000Z',
  },
]

export const MOCK_CUSTOMER_BALANCES: CustomerBalanceRecord[] = [
  {
    customerCode: '5PAE001',
    currency: 'USD',
    balance: '12.600000',
    creditLimit: '0.000000',
    warningBalance: '0.000000',
  },
  {
    customerCode: '5PAE002',
    currency: 'USD',
    balance: '-0.120000',
    creditLimit: '0.000000',
    warningBalance: '10.000000',
  },
  {
    customerCode: '5PAE003',
    currency: 'USD',
    balance: '270.817500',
    creditLimit: '0.000000',
    warningBalance: '0.000000',
  },
  {
    customerCode: '5PAE005',
    currency: 'USD',
    balance: '-23.000000',
    creditLimit: '50.000000',
    warningBalance: '0.000000',
  },
  {
    customerCode: '5PAE006',
    currency: 'USD',
    balance: '-63.526000',
    creditLimit: '100.000000',
    warningBalance: '0.000000',
  },
]

// ---------------------------------------------------------------------------
// 费用单口径
// ---------------------------------------------------------------------------

/** 应收合计：只计 RECEIVABLE 行（含调整行）；费用单总额恒等于此值（D0008 三值恒等之一） */
export function feeDocumentReceivableTotal(doc: FeeDocumentRecord): string {
  return sumMoney(doc.lines.filter((l) => l.side === 'RECEIVABLE').map((l) => l.amount))
}

/** 成本合计：只计 COST 行；未计成本单无成本行，返回 0 仅作内部求和，呈现须走 profitOf 的 null 口径 */
export function feeDocumentCostTotal(doc: FeeDocumentRecord): string {
  return sumMoney(doc.lines.filter((l) => l.side === 'COST').map((l) => l.amount))
}

/**
 * 利润口径（批次 M3 修正）：未计成本（NOT_CALCULATED）时利润不可用，恒返回 null——
 * 禁止像领星那样以收入充利润（显示 100% 利润率）。
 */
export function profitOf(doc: FeeDocumentRecord): string | null {
  if (doc.costStatus !== 'CALCULATED') return null
  return sumMoney([feeDocumentReceivableTotal(doc), `-${feeDocumentCostTotal(doc)}`])
}

/** 利润率：未计成本或应收为 0 时不可用，返回 null */
export function profitRateOf(doc: FeeDocumentRecord): string | null {
  const profit = profitOf(doc)
  if (profit === null) return null
  const total = moneyToMicro(feeDocumentReceivableTotal(doc))
  if (total === 0n) return null
  const rate = (Number(moneyToMicro(profit)) / Number(total)) * 100
  return `${rate.toFixed(2)}%`
}

/** 手动调整仅限已计费（出账前）单据（后端 FeeDocumentAdjustmentService 同口径） */
export function canAdjustFeeDocument(doc: FeeDocumentRecord): boolean {
  return doc.status === 'BILLED'
}

/**
 * 重新计费门槛：已计费、未调整、非仓租单才可重算；
 * 已出账/已调整一律拦截（调整单的重算拦截与 ADJUSTMENT_WARNING 成对）。
 */
export function canRecalculateFeeDocument(doc: FeeDocumentRecord): boolean {
  if (doc.adjusted) return false
  if (doc.sourceType === 'RENT') return false
  return doc.status === 'BILLED' || doc.status === 'UNBILLED'
}

export interface AdjustmentInput {
  /** 勾选的增值服务计费项 id；与人工行二选一 */
  feeItemId?: string
  qty?: number
  /** 人工增减行名称（feeItemId 为空时必填） */
  name?: string
  /** 人工增减行金额（可负） */
  amount?: string
}

/**
 * 手动调整：增值服务项只能在此勾选计费（永不自动计费，TC-WP07-022）——
 * feeItemId 须指向启用中的「增值服务」类计费项，金额按其单档单价 × 件数；
 * 或录人工增减行。调整行立即计入显示总额，余额不动（出账时才合并过账，批次 I 口径）。
 */
export function applyFeeDocumentAdjustment(
  doc: FeeDocumentRecord,
  input: AdjustmentInput,
): FeeDocumentRecord {
  if (!canAdjustFeeDocument(doc)) throw new Error('仅已计费费用单可手动调整')
  let line: FeeDocumentLineRecord
  if (input.feeItemId) {
    const item = MOCK_FEE_ITEMS.find((f) => f.id === input.feeItemId)
    if (!item || item.category !== '增值服务' || !item.enabled) {
      throw new Error('手动调整勾选计费仅限启用中的增值服务计费项')
    }
    const qty = input.qty ?? 1
    const unit = item.tiers[0]?.price ?? 0
    line = {
      side: 'RECEIVABLE',
      feeItemId: item.id,
      feeItemName: item.name,
      qty,
      unitPrice: sumMoney([String(unit)]),
      amount: sumMoney([String(unit * qty)]),
      calcTrace: `手动调整勾选计费 ${qty} × ${unit}`,
      adjustment: true,
    }
  } else {
    if (!input.name || !input.amount) throw new Error('人工调整行须填写名称与金额')
    line = {
      side: 'RECEIVABLE',
      feeItemId: null,
      feeItemName: input.name,
      qty: 1,
      unitPrice: input.amount,
      amount: input.amount,
      calcTrace: '人工调整行',
      adjustment: true,
    }
  }
  const lines = [...doc.lines, line]
  // 深挖三十轮：settlementAmount 同步为应收行合计（含调整行）——此前
  // 停在调整前结算额，generateBill 按 settlementAmount 出账时调整
  // 金额不入账单总额。余额仍不动，出账时才合并过账（批次 I 口径）。
  return {
    ...doc,
    adjusted: true,
    lines,
    settlementAmount: feeDocumentReceivableTotal({ ...doc, lines }),
  }
}

let taskSeq = 100
/**
 * 重新计费（经任务中心异步执行，页面拿到的是任务记录）：
 * 无方案单据落 FAILED 任务、原因原文「未找到对应的方案」透传（TC-WP07-016）；
 * 已调整/已出账在 canRecalculateFeeDocument 层拦截，不进本函数。
 */
export function recalculateFeeDocument(doc: FeeDocumentRecord, nowIso: string): AsyncTaskRecord {
  taskSeq += 1
  if (doc.planCode === null) {
    return {
      id: taskSeq,
      type: 'RECALCULATION',
      status: 'FAILED',
      dataSource: `费用单重新计费 ${doc.docNo}`,
      docCount: 1,
      successCount: 0,
      failureCount: 1,
      failureReason: '未找到对应的方案',
      fileName: null,
      createdAtIso: nowIso,
    }
  }
  return {
    id: taskSeq,
    type: 'RECALCULATION',
    status: 'SUCCESS',
    dataSource: `费用单重新计费 ${doc.docNo}`,
    docCount: 1,
    successCount: 1,
    failureCount: 0,
    failureReason: null,
    fileName: null,
    createdAtIso: nowIso,
  }
}

// ---------------------------------------------------------------------------
// 账单口径
// ---------------------------------------------------------------------------

/** 可出账：同客户同币种、仅已计费（BILLED）未出账单据（仓租单同口径，TC-WP09-014） */
export function billableDocuments(
  docs: FeeDocumentRecord[],
  customerCode: string,
  currency: string,
): FeeDocumentRecord[] {
  return docs.filter(
    (d) => d.customerCode === customerCode && d.currency === currency && d.status === 'BILLED',
  )
}

export interface GenerateBillInput {
  /** 手工指定账单号；缺省由单例 nextBillSeq 自动分配（第二张不重号） */
  docNo?: string
  customerCode: string
  documents: FeeDocumentRecord[]
  /** 通用费用记录（D0003）：可与费用单混合汇集，也可只含通用费用 */
  genericFeeRecords?: GenericFeeRecord[]
  createdAtIso: string
  /** 同账单例（缺省 sharedMockBillingState）：id/单号分配与唯一校验在此 */
  state?: MockBillingState
}

/**
 * 生成账单（批次 C/M1 口径 + D0003 汇集）：汇集须同客户同币种、费用单
 * 仅已计费、通用费用记录仅未出账，两者至少一项非空；账期 = 全部汇集行
 * 业务日期 min~max；总额 = 结算金额 + 通用费用金额合计；费用单与通用
 * 费用记录在账单「生成」时点即转已出账并回填账单号（通用费用逐条过账
 * 流水 GENERIC_FEE_CHARGE 由后端落，mock 只转状态同语义）。
 */
export function generateBill(input: GenerateBillInput): {
  bill: BillRecord
  documents: FeeDocumentRecord[]
  genericFeeRecords: GenericFeeRecord[]
} {
  const docs = input.documents
  const records = input.genericFeeRecords ?? []
  if (docs.length === 0 && records.length === 0) {
    throw new Error('请先勾选可出账费用单或通用费用记录')
  }
  const currency = docs[0]?.currency ?? records[0]?.currency
  if (
    docs.some((d) => d.customerCode !== input.customerCode || d.currency !== currency) ||
    records.some((r) => r.customerCode !== input.customerCode || r.currency !== currency)
  ) {
    throw new Error('账单汇集须同一客户同一币种、仅已计费费用单与未出账通用费用记录')
  }
  if (docs.some((d) => d.status !== 'BILLED') || records.some((r) => r.status !== 'UNBILLED')) {
    throw new Error('账单汇集须同一客户同一币种、仅已计费费用单与未出账通用费用记录')
  }
  const dates = [...docs.map((d) => d.businessDate), ...records.map((r) => r.businessDate)].sort()
  // 深挖三十轮：id/单号由同账单例递增分配，单号唯一校验——此前 id 按
  // 种子 max+汇集行数拼、单号靠页面固定默认值，第二张账单重号/撞 id。
  const state = input.state ?? sharedMockBillingState()
  let docNo = input.docNo
  if (docNo !== undefined) {
    if (state.bills.some((b) => b.docNo === docNo)) {
      throw new Error(`账单号已存在: ${docNo}`)
    }
  } else {
    const dateCompact = input.createdAtIso.slice(0, 10).replace(/-/g, '')
    docNo = peekMockBillDocNo(state, dateCompact)
    while (state.bills.some((b) => b.docNo === docNo)) {
      state.nextBillSeq += 1
      docNo = peekMockBillDocNo(state, dateCompact)
    }
  }
  const bill: BillRecord = {
    id: state.nextBillId,
    docNo,
    customerCode: input.customerCode,
    currency: currency ?? 'USD',
    periodStart: dates[0] ?? '',
    periodEnd: dates[dates.length - 1] ?? '',
    totalAmount: sumMoney([
      ...docs.map((d) => d.settlementAmount ?? feeDocumentReceivableTotal(d)),
      ...records.map((r) => r.amount),
    ]),
    status: 'UNRECONCILED',
    writtenOffAmount: '0.000000',
    feeDocNos: docs.map((d) => d.docNo),
    genericFeeDocNos: records.map((r) => r.docNo),
    createdAtIso: input.createdAtIso,
  }
  state.nextBillId += 1
  state.nextBillSeq += 1
  const documents = docs.map((d) => ({
    ...d,
    status: 'POSTED' as FeeDocumentStatus,
    billDocNo: bill.docNo,
  }))
  const genericFeeRecords = records.map((r) => ({
    ...r,
    status: 'BILLED' as const,
    billDocNo: bill.docNo,
  }))
  return { bill, documents, genericFeeRecords }
}

/** OMP 审核：未对账 → 对账中；审核后 OMS 才可见（OMS 列表过滤未对账与已废弃） */
export function auditBill(bill: BillRecord): BillRecord {
  if (bill.status !== 'UNRECONCILED') throw new Error('仅未对账账单可审核')
  return { ...bill, status: 'RECONCILING' }
}

/** OMS 确认：对账中 → 已对账，不可逆（确认后不可再确认/废弃） */
export function confirmBill(bill: BillRecord): BillRecord {
  if (bill.status !== 'RECONCILING') throw new Error('账单确认不可逆：仅对账中账单可确认')
  return { ...bill, status: 'RECONCILED' }
}

/** 核销进度派生（OMS 视图同步展示同一派生值，§5.7 修正口径） */
export function billWriteOffState(bill: BillRecord): BillWriteOffState {
  const written = moneyToMicro(bill.writtenOffAmount)
  if (written === 0n) return 'NONE'
  if (written >= moneyToMicro(bill.totalAmount)) return 'FULL'
  return 'PARTIAL'
}

/** 核销：仅已对账可核销（可部分），超额拦截，核满转已核销 */
export function writeOffBill(bill: BillRecord, amount: string): BillRecord {
  if (bill.status !== 'RECONCILED') throw new Error('仅已对账账单可核销')
  // 深挖二十八轮：负数核销此前无声反核销（已核销额被调减），同后端 >0 口径
  if (moneyToMicro(amount) <= 0n) throw new Error('核销金额须大于 0')
  const next = addMoney(bill.writtenOffAmount, amount)
  if (next > moneyToMicro(bill.totalAmount)) throw new Error('核销金额超过账单总额')
  const updated: BillRecord = {
    ...bill,
    writtenOffAmount: sumMoney([bill.writtenOffAmount, amount]),
  }
  if (billWriteOffState(updated) === 'FULL') updated.status = 'WRITTEN_OFF'
  return updated
}

/**
 * 废弃：仅未对账/对账中可废弃；费用单回滚已计费、通用费用记录回滚
 * 未出账并清空账单号（调整/通用费用过账的冲回由后端流水层落
 * ADJUSTMENT_REVERSAL / GENERIC_FEE_REVERSAL）。
 */
export function discardBill(
  bill: BillRecord,
  documents: FeeDocumentRecord[],
  genericFeeRecords: GenericFeeRecord[] = [],
): { bill: BillRecord; documents: FeeDocumentRecord[]; genericFeeRecords: GenericFeeRecord[] } {
  if (bill.status !== 'UNRECONCILED' && bill.status !== 'RECONCILING') {
    throw new Error('已对账/已核销账单不可废弃')
  }
  return {
    bill: { ...bill, status: 'DISCARDED' },
    documents: documents.map((d) => ({
      ...d,
      status: 'BILLED' as FeeDocumentStatus,
      billDocNo: null,
    })),
    genericFeeRecords: genericFeeRecords.map((r) => ({
      ...r,
      status: 'UNBILLED' as const,
      billDocNo: null,
    })),
  }
}

/** OMS 可见账单：审核后（对账中起）可见，未对账与已废弃不可见 */
export function omsVisibleBills(bills: BillRecord[]): BillRecord[] {
  return bills.filter((b) => b.status !== 'UNRECONCILED' && b.status !== 'DISCARDED')
}

function stampOf(iso: string): string {
  return iso.replace(/[^0-9]/g, '').slice(0, 14)
}

/** 账单导出走任务中心：文件名 Bill_<客户代码>_<账期起~止>_<时间戳>.xlsx（§9.1 口径） */
export function exportBill(bill: BillRecord | null, nowIso: string): AsyncTaskRecord {
  taskSeq += 1
  if (!bill) {
    return {
      id: taskSeq,
      type: 'BILL_EXPORT',
      status: 'FAILED',
      dataSource: '账单导出',
      docCount: 0,
      successCount: 0,
      failureCount: 1,
      failureReason: '账单不存在',
      fileName: null,
      createdAtIso: nowIso,
    }
  }
  return {
    id: taskSeq,
    type: 'BILL_EXPORT',
    status: 'SUCCESS',
    dataSource: `账单导出 ${bill.docNo}`,
    docCount: 1,
    successCount: 1,
    failureCount: 0,
    failureReason: null,
    fileName: `Bill_${bill.customerCode}_${bill.periodStart}~${bill.periodEnd}_${stampOf(nowIso)}.xlsx`,
    createdAtIso: nowIso,
  }
}

// ---------------------------------------------------------------------------
// 资金流水与账户
// ---------------------------------------------------------------------------

/**
 * 流水链逐笔复算：以期初余额为起点，逐笔 amount 累加须与每行 balanceAfter 恒等；
 * 返回首个断裂行 id（无断裂为 null）。OMS 与 OMP 同读一表、无第二口径（TC-WP09-013）。
 */
export function verifyFlowChain(
  flows: BalanceFlowRecord[],
  openingBalance: string,
): { ok: boolean; brokenFlowId: number | null } {
  // 精确链：逐笔以微单位 bigint 累加比对，避免浮点误差
  let acc = moneyToMicro(openingBalance)
  for (const flow of flows) {
    acc += moneyToMicro(flow.amount)
    if (acc !== moneyToMicro(flow.balanceAfter)) return { ok: false, brokenFlowId: flow.id }
  }
  return { ok: true, brokenFlowId: null }
}

export interface BalanceFlowPage {
  items: BalanceFlowRecord[]
  total: number
  page: number
  size: number
}

/**
 * 资金流水分页（backend §120，契约 OMP v1.0.50 / OMS v1.0.35）：mock 本地
 * 分页与后端同语义——按客户+币种筛选、同源同序（落账序，TC-WP09-013），
 * page 负数归 0、size 钳制 1~200，total 为筛选后全量。
 */
export function pageBalanceFlowsLocal(
  flows: BalanceFlowRecord[],
  customerCode: string,
  currency: string,
  page: number,
  size: number,
): BalanceFlowPage {
  const filtered = flows.filter((f) => f.customerCode === customerCode && f.currency === currency)
  const p = Math.max(0, page)
  const sz = Math.min(200, Math.max(1, size))
  return { items: filtered.slice(p * sz, p * sz + sz), total: filtered.length, page: p, size: sz }
}

export interface AccountCards {
  balance: string
  creditLimit: string
  /** 可下单金额 = 余额 + 授信（按币种，§4.1） */
  orderableAmount: string
  warningBalance: string
  /** 待核销账单额：已对账账单的未核销部分（总额 − 已核销） */
  pendingWriteOffAmount: string
  isWarning: boolean
}

/** 我的账户五格卡口径：余额 / 授信额度 / 可下单金额 / 预警余额 / 待核销账单额 */
export function accountCards(balance: CustomerBalanceRecord, bills: BillRecord[]): AccountCards {
  const orderable = sumMoney([balance.balance, balance.creditLimit])
  const pending = bills
    .filter(
      (b) =>
        b.customerCode === balance.customerCode &&
        b.currency === balance.currency &&
        b.status === 'RECONCILED',
    )
    .map((b) => sumMoney([b.totalAmount, `-${b.writtenOffAmount}`]))
  return {
    balance: balance.balance,
    creditLimit: balance.creditLimit,
    orderableAmount: orderable,
    warningBalance: balance.warningBalance,
    pendingWriteOffAmount: sumMoney(pending.length > 0 ? pending : ['0']),
    isWarning: moneyToMicro(orderable) < moneyToMicro(balance.warningBalance),
  }
}

// ---------------------------------------------------------------------------
// 充值
// ---------------------------------------------------------------------------

let rechargeSeq = 100

/** OMS 提交充值（线下登记）：币种必选、金额须为正（后端 RechargeService 同口径） */
export function submitRecharge(input: {
  customerCode: string
  currency: string | null
  amount: string
  serialNo?: string | null
  /** 凭证引用（深挖四轮：文件体上传后端无端点，先接引用字符串同契约 voucherRef） */
  voucherRef?: string | null
}): RechargeRecord {
  if (!input.currency) throw new Error('币种必选')
  if (moneyToMicro(input.amount) <= 0n) throw new Error('充值金额须大于 0')
  rechargeSeq += 1
  return {
    id: rechargeSeq,
    docNo: `RC-NEW-${rechargeSeq}`,
    customerCode: input.customerCode,
    currency: input.currency,
    amount: input.amount,
    serialNo: input.serialNo ?? null,
    voucherRef: input.voucherRef ?? null,
    status: 'PENDING',
    auditedBy: null,
    auditNote: null,
    createdAtIso: '2026-12-06T10:00:00.000Z',
  }
}

/** 审核前更正：仅待审核可改金额/流水号（OCR 误读修正面） */
export function correctRecharge(
  recharge: RechargeRecord,
  patch: { amount?: string; serialNo?: string | null },
): RechargeRecord {
  if (recharge.status !== 'PENDING') throw new Error('仅待审核充值可更正')
  // 深挖二十八轮：更正路此前不验金额，可更正为负额后审核生成负数流水扣余额
  if (patch.amount !== undefined && moneyToMicro(patch.amount) <= 0n) {
    throw new Error('充值金额须大于 0')
  }
  return {
    ...recharge,
    amount: patch.amount ?? recharge.amount,
    serialNo: patch.serialNo !== undefined ? patch.serialNo : recharge.serialNo,
  }
}

/** 审核通过入账：生成 RECHARGE_CREDIT 流水，balanceAfter 衔接客户当前链尾 */
export function approveRecharge(
  recharge: RechargeRecord,
  currentBalanceAfter: string,
  auditor: string,
): { recharge: RechargeRecord; flow: BalanceFlowRecord } {
  if (recharge.status !== 'PENDING') throw new Error('仅待审核充值可审核')
  const flow: BalanceFlowRecord = {
    id: 1000 + recharge.id,
    customerCode: recharge.customerCode,
    currency: recharge.currency,
    type: 'RECHARGE_CREDIT',
    amount: recharge.amount,
    balanceAfter: sumMoney([currentBalanceAfter, recharge.amount]),
    refType: 'RECHARGE',
    refDocNo: recharge.docNo,
    note: '充值审核通过入账',
    createdAtIso: '2026-12-06T10:00:00.000Z',
  }
  return { recharge: { ...recharge, status: 'APPROVED', auditedBy: auditor }, flow }
}

/** 驳回：终态、不入账、无流水（余额分毫不动） */
export function rejectRecharge(recharge: RechargeRecord, note: string): RechargeRecord {
  if (recharge.status !== 'PENDING') throw new Error('仅待审核充值可审核')
  return { ...recharge, status: 'REJECTED', auditNote: note }
}

// ---------------------------------------------------------------------------
// 任务中心 / 预警 / 全局监管
// ---------------------------------------------------------------------------

/** 任务中心两页签：按状态分列（成功/失败），失败恒带 failureReason */
export function tasksByStatus(
  tasks: AsyncTaskRecord[],
  status: AsyncTaskStatus,
): AsyncTaskRecord[] {
  return tasks.filter((t) => t.status === status)
}

export function unhandledWarningCount(warnings: WarningMessageRecord[]): number {
  return warnings.filter((w) => !w.handled).length
}

export function markWarningHandled(
  warnings: WarningMessageRecord[],
  id: number,
): WarningMessageRecord[] {
  return warnings.map((w) => (w.id === id ? { ...w, handled: true } : w))
}

export interface GlobalOrderRow {
  kind: 'INBOUND' | 'OUTBOUND'
  /** 服务端单 id（real 全局订单面回读；mock 聚合无） */
  id?: number
  code: string
  customerCode: string
  warehouseCode: string
  statusLabel: string
  /** 出库 WMS 侧状态标签（双状态机；其余类为空） */
  secondaryStatusLabel?: string | null
  trackingNo?: string | null
  createdAtIso: string
  /** 多仓选仓留痕（D0018，出库行）；未启用选仓为 null */
  routingCarrier?: string | null
  routingZone?: number | null
  routingTrace?: string | null
}

/** 全局订单监管（#35）：跨客户只读聚合入库单/出库单，状态标签走状态字典 */
export function globalOrderRows(): GlobalOrderRow[] {
  const inbound: GlobalOrderRow[] = MOCK_INBOUND_ORDERS.map((o) => ({
    kind: 'INBOUND',
    code: o.code,
    customerCode: o.customerCode,
    warehouseCode: o.warehouseCode,
    statusLabel: statusLabel('inboundOrder', o.status),
    createdAtIso: o.createdAtIso,
  }))
  const outbound: GlobalOrderRow[] = MOCK_OUTBOUND_ORDERS.map((o) => ({
    kind: 'OUTBOUND',
    code: o.code,
    customerCode: o.customerCode,
    warehouseCode: o.warehouseCode,
    statusLabel: statusLabel('outboundOms', o.omsStatus),
    createdAtIso: o.createdAtIso,
    routingCarrier: o.routingCarrier,
    routingZone: o.routingZone,
    routingTrace: o.routingTrace,
  }))
  return [...inbound, ...outbound].sort((a, b) => (a.createdAtIso < b.createdAtIso ? 1 : -1))
}

// ---------------------------------------------------------------------------
// 计费全局设置（计费设置面接线包 2026-12-08，契约 OMP v1.0.10，后端
// backend/README §39⑥）：租户级一行——前置计费开关 + 指定客户名单；
// 名单空 = 开关开启时对全客户生效（服务层既有口径，TC-WP07-025）。
// 未保存过时后端回默认（关、名单空）。预扣/轧差执行属 WP-09，不在本面。
// 页面记录以客户代码承载名单（real 模式经客户目录与数值 ID 互转）。
// ---------------------------------------------------------------------------

export interface BillingSettingsRecord {
  preChargeEnabled: boolean
  /** 指定客户名单（客户代码）；空 = 全客户 */
  preChargeCustomerCodes: string[]
}

/**
 * 计费设置 mock 样例：前置计费开启、名单仅 5PAE002——与入库样例
 * IB2612060004（5PAE002、preCharge 快照 true）及其余单据 false 同源保形。
 */
export const MOCK_BILLING_SETTINGS: BillingSettingsRecord = {
  preChargeEnabled: true,
  preChargeCustomerCodes: ['5PAE002'],
}

/** 某客户是否命中前置计费（与 BillingSettings.preChargeAppliesTo 同口径） */
export function preChargeAppliesToLocal(
  settings: BillingSettingsRecord,
  customerCode: string,
): boolean {
  return (
    settings.preChargeEnabled &&
    (settings.preChargeCustomerCodes.length === 0 ||
      settings.preChargeCustomerCodes.includes(customerCode))
  )
}

// ---------------------------------------------------------------------------
// 仓租日结手动触发（计费设置面接线包 2026-12-08，契约 OMP v1.0.10，后端
// §39④）：POST /api/omp/ops/rent-settlement/run 与定时任务同一 service
// 方法 generateDailyRent；rentDate 省略 = 前一日（T+1 同口径），重复调用
// 不重复出单（幂等）。mock 本地规则以「待结批次」样例表保形：某仓租日
// 的待结数在首跑生成、同日重跑 0。
// ---------------------------------------------------------------------------

/** 待结仓租样例：仓租日 → 待生成仓租费用单数（演示时点前一日有 2 单待结） */
export const MOCK_RENT_SETTLEMENT_PENDING: Record<string, number> = {
  '2026-12-05': 2,
}

export interface RentSettlementRunLocalResult {
  rentDate: string
  createdCount: number
}

/**
 * 仓租日结本地规则：rentDate 由调用方定（显式日期或仓库时区前一日）；
 * 已结日期（settledDates）重跑回 0；未登记日期回 0（无可计批次）。
 */
export function rentSettlementRunLocal(
  pending: Record<string, number>,
  settledDates: ReadonlySet<string>,
  rentDate: string,
): RentSettlementRunLocalResult {
  if (settledDates.has(rentDate)) return { rentDate, createdCount: 0 }
  return { rentDate, createdCount: pending[rentDate] ?? 0 }
}
