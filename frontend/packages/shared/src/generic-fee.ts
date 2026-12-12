import { microToString, moneyToMicro } from './money'
import { responsibilityPermissionCovers, type ResponsibilityActor } from './responsibility'

/**
 * 通用费用记录共享口径（D0003，2026-12-12 P0012 批准另派实现）：头程等
 * 未结构化费用「记一个费用」的独立记账面——创建只记账不扣款，随账单
 * 汇集出账时转已出账并逐条过账（流水 GENERIC_FEE_CHARGE），账单废弃
 * 回滚未出账并等额冲回（GENERIC_FEE_REVERSAL），作废仅限未出账且为
 * 终态不物理删除。与费用单手动调整行不互相替代（P0012 定案）。
 * 字段/枚举/权限挂点对齐契约 OMP v1.0.24 与 backend/README §73：
 * 创建 = OMP-10.1.7 创建补入费用、列表/详情 = OMP-10.1.1 搜索、
 * 作废 = OMP-10.1.7 或 OMP-10.1.5 手动调整费用。mock 本地引擎与后端
 * 服务同语义（校验文案同口径），状态跨页共享（业务费用页记账、
 * 应收账单页汇集/废弃回滚同一本账）。
 */

export type GenericFeeRecordStatus = 'UNBILLED' | 'BILLED' | 'VOIDED'
export type GenericFeeRelatedDocType =
  'INBOUND_ORDER' | 'OUTBOUND_ORDER' | 'RETURN_ORDER' | 'FEE_DOCUMENT' | 'BILL'

export interface GenericFeeRecord {
  id: number
  /** GF 前缀单号 */
  docNo: string
  customerCode: string
  /** 6 位规范金额字符串（可负冲减；行级 4 位舍入定格 D0008） */
  amount: string
  currency: string
  remark: string | null
  relatedDocType: GenericFeeRelatedDocType | null
  relatedDocNo: string | null
  /** 费用所属日期（账期汇集口径） */
  businessDate: string
  status: GenericFeeRecordStatus
  /** 所属账单号（汇集时回填、废弃回滚清空） */
  billDocNo: string | null
  createdBy: string | null
  createdAtIso: string
  voidedBy: string | null
  voidedAtIso: string | null
  voidReason: string | null
}

export const GENERIC_FEE_STATUS_LABELS: Record<GenericFeeRecordStatus, string> = {
  UNBILLED: '未出账',
  BILLED: '已出账',
  VOIDED: '已作废',
}

export const GENERIC_FEE_RELATED_DOC_TYPE_LABELS: Record<GenericFeeRelatedDocType, string> = {
  INBOUND_ORDER: '入库单',
  OUTBOUND_ORDER: '出库单',
  RETURN_ORDER: '退件单',
  FEE_DOCUMENT: '费用单',
  BILL: '账单',
}

// ---------------------------------------------------------------------------
// 权限判定（契约挂点；与后端 covers 同口径：直命中或祖先勾选覆盖）
// ---------------------------------------------------------------------------

/** 查看（列表/详情）：OMP-10.1.1 搜索 */
export function canViewGenericFeeActor(actor: ResponsibilityActor): boolean {
  return responsibilityPermissionCovers(actor, 'OMP-10.1.1')
}

/** 创建补入费用：OMP-10.1.7 */
export function canCreateGenericFeeActor(actor: ResponsibilityActor): boolean {
  return responsibilityPermissionCovers(actor, 'OMP-10.1.7')
}

/** 作废：OMP-10.1.7 创建补入费用或 OMP-10.1.5 手动调整费用 */
export function canVoidGenericFeeActor(actor: ResponsibilityActor): boolean {
  return (
    responsibilityPermissionCovers(actor, 'OMP-10.1.7') ||
    responsibilityPermissionCovers(actor, 'OMP-10.1.5')
  )
}

// ---------------------------------------------------------------------------
// mock 本地状态与引擎（与后端 GenericFeeRecord 服务同语义）
// ---------------------------------------------------------------------------

export interface GenericFeeState {
  records: GenericFeeRecord[]
  nextId: number
  nextSeq: number
}

function seedState(): GenericFeeState {
  return {
    records: [
      {
        id: 1,
        docNo: 'GF202612100001',
        customerCode: '5PAE001',
        amount: '128.500000',
        currency: 'USD',
        remark: '头程海运费（洛杉矶仓）',
        relatedDocType: null,
        relatedDocNo: null,
        businessDate: '2026-12-10',
        status: 'UNBILLED',
        billDocNo: null,
        createdBy: 'admin',
        createdAtIso: '2026-12-10T02:00:00.000Z',
        voidedBy: null,
        voidedAtIso: null,
        voidReason: null,
      },
      {
        id: 2,
        docNo: 'GF202612100002',
        customerCode: '5PAE001',
        amount: '-15.000000',
        currency: 'USD',
        remark: '头程费用冲减（多收退回）',
        relatedDocType: 'FEE_DOCUMENT',
        relatedDocNo: 'FD-OBS0012611210RS',
        businessDate: '2026-12-10',
        status: 'UNBILLED',
        billDocNo: null,
        createdBy: 'admin',
        createdAtIso: '2026-12-10T02:05:00.000Z',
        voidedBy: null,
        voidedAtIso: null,
        voidReason: null,
      },
      {
        id: 3,
        docNo: 'GF202612090003',
        customerCode: '5PAE002',
        amount: '86.000000',
        currency: 'EUR',
        remark: '头程空运费（德国仓）',
        relatedDocType: null,
        relatedDocNo: null,
        businessDate: '2026-12-09',
        status: 'VOIDED',
        billDocNo: null,
        createdBy: 'admin',
        createdAtIso: '2026-12-09T02:00:00.000Z',
        voidedBy: 'admin',
        voidedAtIso: '2026-12-09T03:00:00.000Z',
        voidReason: '录入错误，重新记账',
      },
    ],
    nextId: 4,
    nextSeq: 4,
  }
}

let mockState: GenericFeeState | null = null

/** mock 跨页共享状态（业务费用页与应收账单页同一本账） */
export function getMockGenericFeeState(): GenericFeeState {
  if (!mockState) mockState = seedState()
  return mockState
}

/** 测试隔离：重置 mock 状态回种子 */
export function resetMockGenericFeeState(): GenericFeeState {
  mockState = seedState()
  return mockState
}

/** 行级 4 位舍入（D0008）：微单位向 100 微单位（0.0001）half-up 取整 */
export function roundGenericFeeAmount(amount: string): string {
  const micro = moneyToMicro(amount)
  const negative = micro < 0n
  const abs = negative ? -micro : micro
  const unit = 100n
  let scaled = abs / unit
  if ((abs % unit) * 2n >= unit) scaled += 1n
  return microToString((negative ? -scaled : scaled) * unit)
}

export interface CreateGenericFeeInput {
  customerCode: string
  /** 金额字符串（可负冲减；零/舍入后为零拒绝） */
  amount: string
  currency: string
  remark?: string | null
  relatedDocType?: GenericFeeRelatedDocType | null
  relatedDocNo?: string | null
  /** 省略 = 记账当日（调用方传入当日串保持引擎确定性） */
  businessDate?: string | null
  today: string
  nowIso: string
}

/**
 * 创建通用费用记录（只记账不扣款）：金额非零（4 位舍入后）、币种三位
 * 字母归一化大写、关联单据类型与单号同有同无（存在性/客户归属由
 * 后端校验，mock 无单据全集不臆造拦截）。
 */
export function createGenericFeeRecordLocal(
  state: GenericFeeState,
  input: CreateGenericFeeInput,
  actor: ResponsibilityActor,
): GenericFeeRecord {
  if (!canCreateGenericFeeActor(actor)) {
    throw new Error('无创建补入费用权限（OMP-10.1.7）')
  }
  if (!input.customerCode) throw new Error('请选择客户')
  const currency = (input.currency ?? '').trim().toUpperCase()
  if (!/^[A-Z]{3}$/.test(currency)) throw new Error('币种须为三位字母代码（如 USD/EUR/CNY）')
  const amount = roundGenericFeeAmount(input.amount)
  if (moneyToMicro(amount) === 0n) throw new Error('金额不能为零（舍入后为零同样拒绝）')
  const relatedDocType = input.relatedDocType ?? null
  const relatedDocNo = input.relatedDocNo?.trim() ? input.relatedDocNo.trim() : null
  if ((relatedDocType === null) !== (relatedDocNo === null)) {
    throw new Error('关联单据类型与单号须同时填写或同时留空')
  }
  const seq = state.nextSeq
  state.nextSeq += 1
  const record: GenericFeeRecord = {
    id: state.nextId,
    docNo: `GF${input.today.replace(/-/g, '')}${String(seq).padStart(4, '0')}`,
    customerCode: input.customerCode,
    amount,
    currency,
    remark: input.remark?.trim() ? input.remark.trim() : null,
    relatedDocType,
    relatedDocNo,
    businessDate: input.businessDate || input.today,
    status: 'UNBILLED',
    billDocNo: null,
    createdBy: actor.account,
    createdAtIso: input.nowIso,
    voidedBy: null,
    voidedAtIso: null,
    voidReason: null,
  }
  state.nextId += 1
  state.records = [record, ...state.records]
  return record
}

/** 作废：仅未出账、终态不可恢复不物理删除；已出账须先废弃账单回滚 */
export function voidGenericFeeRecordLocal(
  state: GenericFeeState,
  id: number,
  reason: string | null,
  actor: ResponsibilityActor,
  nowIso: string,
): GenericFeeRecord {
  if (!canVoidGenericFeeActor(actor)) {
    throw new Error('无作废通用费用记录权限（OMP-10.1.7 或 OMP-10.1.5）')
  }
  const record = state.records.find((r) => r.id === id)
  if (!record) throw new Error('通用费用记录不存在')
  if (record.status === 'VOIDED') throw new Error('该记录已作废（终态不可恢复）')
  if (record.status === 'BILLED') throw new Error('已出账记录不可作废，请先废弃所属账单回滚')
  const voided: GenericFeeRecord = {
    ...record,
    status: 'VOIDED',
    voidedBy: actor.account,
    voidedAtIso: nowIso,
    voidReason: reason?.trim() ? reason.trim() : null,
  }
  state.records = state.records.map((r) => (r.id === id ? voided : r))
  return voided
}

export interface GenericFeeListFilter {
  customerCode: string
  status?: GenericFeeRecordStatus | ''
  currency?: string
}

/** 列表：客户必填口径，状态/币种可选筛选（含已作废可查） */
export function listGenericFeeRecordsLocal(
  state: GenericFeeState,
  filter: GenericFeeListFilter,
): GenericFeeRecord[] {
  return state.records.filter(
    (r) =>
      r.customerCode === filter.customerCode &&
      (!filter.status || r.status === filter.status) &&
      (!filter.currency || r.currency === filter.currency),
  )
}

/** 可出账候选：客户名下未出账记录（账单汇集勾选面） */
export function billableGenericFeeRecordsLocal(
  state: GenericFeeState,
  customerCode: string,
): GenericFeeRecord[] {
  return state.records.filter((r) => r.customerCode === customerCode && r.status === 'UNBILLED')
}

/** 汇集出账：所选记录转已出账并回填账单号（过账流水由后端落 GENERIC_FEE_CHARGE） */
export function markGenericFeeRecordsBilledLocal(
  state: GenericFeeState,
  ids: number[],
  billDocNo: string,
): GenericFeeRecord[] {
  const updated: GenericFeeRecord[] = []
  state.records = state.records.map((r) => {
    if (!ids.includes(r.id)) return r
    const next: GenericFeeRecord = { ...r, status: 'BILLED', billDocNo }
    updated.push(next)
    return next
  })
  return updated
}

/** 账单废弃回滚：账单内记录回未出账并清空账单号（冲回流水 GENERIC_FEE_REVERSAL） */
export function rollbackGenericFeeRecordsLocal(
  state: GenericFeeState,
  billDocNo: string,
): GenericFeeRecord[] {
  const updated: GenericFeeRecord[] = []
  state.records = state.records.map((r) => {
    if (r.billDocNo !== billDocNo || r.status !== 'BILLED') return r
    const next: GenericFeeRecord = { ...r, status: 'UNBILLED', billDocNo: null }
    updated.push(next)
    return next
  })
  return updated
}
