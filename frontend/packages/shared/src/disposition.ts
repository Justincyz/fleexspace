/**
 * 处置簇领域口径（D0010 定案，backend/README §42；契约 WMS v1.0.15 / v1.0.16）：
 *
 * - 核查处置状态集数据化：状态 = code（大写蛇形、租户内唯一、建后不可变）/
 *   name / actionType（落点动作，固定集合、建后不可变）/ targetPart（适用
 *   部分，建后不可变）/ billingAction（计费动作标识，可空）/
 *   destinationRequired（去向必填）/ builtIn / enabled / sortOrder。
 *   首访懒种子三内置态与后端 DispositionStateService.ensureSeeded 逐字一致。
 * - 本地规则（mock 模式）与后端服务逐条同源：守卫顺序、错误码与明示文案
 *   均照 DispositionStateService / ReturnService.processDefectivePart /
 *   DefectiveDisposalService / InventoryService.disposeDefective 原文，
 *   页面以 `[code] message` 呈现，与 real 模式 ApiError 透传同形。
 */
import type {
  DefectiveDisposalDto,
  DefectiveDisposalStatus,
  DispositionActionType,
  DispositionStateDto,
  DispositionTargetPart,
} from './api'

/**
 * 弃置本地规则消费的库存行最小形状（结构化类型）：real 模式的
 * LocationStockRecord 与 mock 模式的 AdjustableInventoryRow 均满足，
 * 页面无需为本地规则再做形状转换。
 */
export interface DisposalStockRow {
  id: number
  customerId: number
  warehouseId: number
  productId: number
  locationId: number
  /** 质量：POSITIVE 正品 / DEFECTIVE 次品（后端枚举名原文） */
  quality: string
  qtyTotal: number
  qtyAvailable: number
}

// ---------------------------------------------------------------------------
// 标签
// ---------------------------------------------------------------------------

export const DISPOSITION_ACTION_TYPE_LABELS: Record<DispositionActionType, string> = {
  PUTAWAY_POSITIVE: '入库（正品区）',
  PUTAWAY_DEFECTIVE: '入库（次品区）',
  RETURN_TO_MERCHANT: '返修商家（出仓）',
  DISPOSE: '弃置（出仓）',
}

export const DISPOSITION_TARGET_PART_LABELS: Record<DispositionTargetPart, string> = {
  GOOD: '正品部分',
  DEFECTIVE: '次品部分',
}

export const DEFECTIVE_DISPOSAL_STATUS_LABELS: Record<DefectiveDisposalStatus, string> = {
  PENDING_APPROVAL: '待审批',
  EXECUTED: '已执行',
  REJECTED: '已驳回',
}

// ---------------------------------------------------------------------------
// Mock 种子（与后端懒种子 / 演示口径一致；mock 模式页面本地状态的初始值）
// ---------------------------------------------------------------------------

export const MOCK_DISPOSITION_STATES: DispositionStateDto[] = [
  {
    id: 1,
    code: 'BRAND_NEW',
    name: '全新入库',
    actionType: 'PUTAWAY_POSITIVE',
    targetPart: 'GOOD',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 1,
  },
  {
    id: 2,
    code: 'REPAIR_RETURN',
    name: '返修商家',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    billingAction: 'REPAIR_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 2,
  },
  {
    id: 3,
    code: 'DISPOSE',
    name: '弃置',
    actionType: 'DISPOSE',
    targetPart: 'DEFECTIVE',
    billingAction: 'DISPOSED_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 3,
  },
]

export const MOCK_DEFECTIVE_DISPOSALS: DefectiveDisposalDto[] = [
  {
    id: 9001,
    docNo: 'DSP00000901',
    inventoryId: 2,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: 102,
    qty: 1,
    destination: '有资质回收商（本地演示）',
    remark: '外包装破损、无返修价值',
    operator: '仓库操作员A',
    approver: null,
    status: 'PENDING_APPROVAL',
    requestedAt: '2026-12-07T03:20:00Z',
    executedAt: null,
    feeDocNo: null,
  },
  {
    id: 9002,
    docNo: 'DSP00000902',
    inventoryId: 502,
    customerId: 11,
    warehouseId: 21,
    productId: 32,
    locationId: 102,
    qty: 1,
    destination: '销毁场（本地演示）',
    remark: null,
    operator: '仓库操作员A',
    approver: '仓库主管B',
    status: 'EXECUTED',
    requestedAt: '2026-12-06T08:10:00Z',
    executedAt: '2026-12-06T09:00:00Z',
    feeDocNo: 'TR#2026120600001',
  },
]

// ---------------------------------------------------------------------------
// 弃置单页面记录（DTO + 目录回填代码；目录未命中回落数值 ID，不臆造）
// ---------------------------------------------------------------------------

export interface DefectiveDisposalRecord extends DefectiveDisposalDto {
  customerCode: string
  sku: string
  locationCode: string
}

// ---------------------------------------------------------------------------
// 本地规则结果（与 InventoryAdjustLocalResult 同形）
// ---------------------------------------------------------------------------

export interface DispositionLocalResult<T> {
  ok: boolean
  /** 失败时的错误码（与后端 ErrorCode 枚举名一致，页面以 [code] 前缀呈现） */
  code: string | null
  /** 失败时为后端同源明示文案；成功时为完成文案 */
  message: string
  value?: T
}

function fail<T>(code: string, message: string): DispositionLocalResult<T> {
  return { ok: false, code, message }
}

// ---------------------------------------------------------------------------
// 处置状态：新增 / 修改 / 解析（DispositionStateService 同源）
// ---------------------------------------------------------------------------

const DISPOSITION_CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,31}$/

export function createDispositionStateLocal(
  states: DispositionStateDto[],
  input: {
    code: string
    name: string
    actionType: DispositionActionType | null
    targetPart: DispositionTargetPart | null
    billingAction?: string | null
    destinationRequired: boolean
    sortOrder: number
  },
  ctx: { nextId: number },
): DispositionLocalResult<DispositionStateDto> {
  const code = input.code ?? ''
  if (!DISPOSITION_CODE_PATTERN.test(code)) {
    return fail(
      'VALIDATION_FAILED',
      `处置状态代码须为大写蛇形（字母开头、字母/数字/下划线）: ${code}`,
    )
  }
  if (!input.name || !input.name.trim()) {
    return fail('VALIDATION_FAILED', '处置状态名称不可为空')
  }
  if (!input.actionType || !input.targetPart) {
    return fail('VALIDATION_FAILED', '处置状态必须指定落点动作与适用部分')
  }
  if (states.some((s) => s.code === code)) {
    return fail('VALIDATION_FAILED', `处置状态代码已存在: ${code}`)
  }
  const billing = input.billingAction?.trim()
  const state: DispositionStateDto = {
    id: ctx.nextId,
    code,
    name: input.name.trim(),
    actionType: input.actionType,
    targetPart: input.targetPart,
    billingAction: billing ? billing : null,
    destinationRequired: input.destinationRequired,
    builtIn: false,
    enabled: true,
    sortOrder: input.sortOrder,
  }
  return { ok: true, code: null, message: '处置状态已新增', value: state }
}

export function updateDispositionStateLocal(
  states: DispositionStateDto[],
  id: number,
  patch: {
    name?: string | null
    billingAction?: string | null
    destinationRequired?: boolean | null
    sortOrder?: number | null
    enabled?: boolean | null
  },
): DispositionLocalResult<DispositionStateDto> {
  const state = states.find((s) => s.id === id)
  if (!state) {
    return fail('NOT_FOUND', `处置状态不存在: ${id}`)
  }
  const next: DispositionStateDto = { ...state }
  if (patch.name != null && patch.name.trim()) next.name = patch.name.trim()
  if (patch.billingAction != null) {
    const billing = patch.billingAction.trim()
    next.billingAction = billing ? billing : null
  }
  if (patch.destinationRequired != null) next.destinationRequired = patch.destinationRequired
  if (patch.sortOrder != null) next.sortOrder = patch.sortOrder
  if (patch.enabled != null) next.enabled = patch.enabled
  return { ok: true, code: null, message: '处置状态已保存', value: next }
}

/** 处置执行统一解析（resolve 同源）：不存在 / 已停用均原文拦截 */
export function resolveDispositionStateLocal(
  states: DispositionStateDto[],
  code: string,
): DispositionLocalResult<DispositionStateDto> {
  const state = states.find((s) => s.code === code)
  if (!state) {
    return fail('VALIDATION_FAILED', `处置状态不存在: ${code}`)
  }
  if (!state.enabled) {
    return fail('VALIDATION_FAILED', `处置状态已停用: ${code}`)
  }
  return { ok: true, code: null, message: '', value: state }
}

// ---------------------------------------------------------------------------
// 退件次品处置（ReturnService.processDefectivePart 同源；行级前置状态
// ——已清点 / 次品未处置——由页面在本地记录上先行判断，本函数只管状态口径）
// ---------------------------------------------------------------------------

export interface ProcessDefectiveLocalOutcome {
  /** 返修出仓生成的 RPR 返修单号；其余动作为 null */
  dispositionDocNo: string | null
  dispositionDestination: string | null
}

export function processDefectiveLocal(
  states: DispositionStateDto[],
  input: {
    dispositionCode: string
    locationId?: number | null
    destination?: string | null
  },
  ctx: { repairDocNo: string },
): DispositionLocalResult<ProcessDefectiveLocalOutcome> {
  if (!input.dispositionCode || !input.dispositionCode.trim()) {
    return fail('VALIDATION_FAILED', '请选择次品处置状态')
  }
  const resolved = resolveDispositionStateLocal(states, input.dispositionCode.trim())
  if (!resolved.ok || !resolved.value)
    return fail(resolved.code ?? 'VALIDATION_FAILED', resolved.message)
  const state = resolved.value
  if (state.targetPart !== 'DEFECTIVE') {
    return fail('VALIDATION_FAILED', `处置状态不适用于次品部分: ${state.code}`)
  }
  const destination = input.destination?.trim() ? input.destination.trim() : null
  if (state.destinationRequired && !destination) {
    return fail('VALIDATION_FAILED', `处置状态「${state.name}」必须指定去向（处置必有落点）`)
  }
  switch (state.actionType) {
    case 'PUTAWAY_DEFECTIVE':
      if (input.locationId == null) {
        return fail('VALIDATION_FAILED', '次品上架必须指定次品区库位')
      }
      return {
        ok: true,
        code: null,
        message: '次品部分已处置（次品上架）',
        value: { dispositionDocNo: null, dispositionDestination: null },
      }
    case 'RETURN_TO_MERCHANT':
      return {
        ok: true,
        code: null,
        message: '次品部分已处置（返修出仓）',
        value: { dispositionDocNo: ctx.repairDocNo, dispositionDestination: destination },
      }
    case 'DISPOSE':
      return fail(
        'VALIDATION_FAILED',
        '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
      )
    case 'PUTAWAY_POSITIVE':
      return fail('VALIDATION_FAILED', `处置状态不适用于次品部分: ${state.code}`)
  }
}

/** 销毁申请二次确认闸（ReturnService.requestDestruction 首闸同源） */
export function requestDestructionGateLocal(confirmed: boolean): string | null {
  return confirmed
    ? null
    : '销毁为不可逆操作，须二次确认后提交审批（领星一键无确认销毁为缺陷，不复刻）'
}

// ---------------------------------------------------------------------------
// 次品弃置单：申请 / 审批执行 / 驳回（DefectiveDisposalService 同源）
// ---------------------------------------------------------------------------

export function requestDefectiveDisposalLocal(
  rows: DisposalStockRow[],
  disposals: DefectiveDisposalDto[],
  input: {
    inventoryId: number
    qty: number
    destination: string
    remark?: string | null
    confirmed: boolean
  },
  ctx: { nextId: number; docNo: string; operator: string; nowIso: string },
): DispositionLocalResult<DefectiveDisposalDto> {
  if (!input.confirmed) {
    return fail(
      'DESTRUCTION_APPROVAL_REQUIRED',
      '弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
    )
  }
  if (!(input.qty > 0)) {
    return fail('VALIDATION_FAILED', `弃置数量必须为正: ${input.qty}`)
  }
  if (!input.destination || !input.destination.trim()) {
    return fail('VALIDATION_FAILED', '弃置必须指定去向（弃置必有落点）')
  }
  const row = rows.find((r) => r.id === input.inventoryId)
  if (!row) {
    return fail('NOT_FOUND', `库存行不存在: ${input.inventoryId}`)
  }
  if (row.quality !== 'DEFECTIVE') {
    return fail('VALIDATION_FAILED', `仅次品库存可弃置（inventory=${row.id}）`)
  }
  if (row.qtyAvailable < input.qty) {
    return fail('INSUFFICIENT_STOCK', `次品可用库存不足：可用 ${row.qtyAvailable}，需 ${input.qty}`)
  }
  const existing = disposals.find(
    (d) => d.inventoryId === input.inventoryId && d.status === 'PENDING_APPROVAL',
  )
  if (existing) {
    return {
      ok: true,
      code: null,
      message: '该库存行已有待审批弃置申请，已回既有单',
      value: existing,
    }
  }
  const disposal: DefectiveDisposalDto = {
    id: ctx.nextId,
    docNo: ctx.docNo,
    inventoryId: row.id,
    customerId: row.customerId,
    warehouseId: row.warehouseId,
    productId: row.productId,
    locationId: row.locationId,
    qty: input.qty,
    destination: input.destination.trim(),
    remark: input.remark?.trim() ? input.remark.trim() : null,
    operator: ctx.operator,
    approver: null,
    status: 'PENDING_APPROVAL',
    requestedAt: ctx.nowIso,
    executedAt: null,
    feeDocNo: null,
  }
  return { ok: true, code: null, message: '弃置申请已提交，进入待审批', value: disposal }
}

export function approveDefectiveDisposalLocal<T extends DisposalStockRow>(
  disposals: DefectiveDisposalDto[],
  rows: T[],
  id: number,
  ctx: { approver: string; feeDocNo: string; nowIso: string },
): DispositionLocalResult<{ disposal: DefectiveDisposalDto; row: T }> {
  const disposal = disposals.find((d) => d.id === id)
  if (!disposal) {
    return fail('NOT_FOUND', `弃置单不存在: ${id}`)
  }
  if (disposal.status !== 'PENDING_APPROVAL') {
    return fail('ILLEGAL_STATE_TRANSITION', '弃置单已处理，不可重复审批')
  }
  const row = rows.find((r) => r.id === disposal.inventoryId)
  if (!row) {
    return fail('NOT_FOUND', `库存行不存在: ${disposal.inventoryId}`)
  }
  if (row.quality !== 'DEFECTIVE') {
    return fail('VALIDATION_FAILED', `仅次品库存可销毁/处置（inventory=${row.id}）`)
  }
  if (row.qtyAvailable < disposal.qty) {
    return fail(
      'INSUFFICIENT_STOCK',
      `次品可用库存不足：可用 ${row.qtyAvailable}，需 ${disposal.qty}`,
    )
  }
  const nextRow: T = {
    ...row,
    qtyTotal: row.qtyTotal - disposal.qty,
    qtyAvailable: row.qtyAvailable - disposal.qty,
  }
  const nextDisposal: DefectiveDisposalDto = {
    ...disposal,
    status: 'EXECUTED',
    approver: ctx.approver,
    executedAt: ctx.nowIso,
    feeDocNo: ctx.feeDocNo,
  }
  return {
    ok: true,
    code: null,
    message: '弃置已执行（出仓 + 费用单已生成）',
    value: { disposal: nextDisposal, row: nextRow },
  }
}

export function rejectDefectiveDisposalLocal(
  disposals: DefectiveDisposalDto[],
  id: number,
  ctx: { approver: string },
): DispositionLocalResult<DefectiveDisposalDto> {
  const disposal = disposals.find((d) => d.id === id)
  if (!disposal) {
    return fail('NOT_FOUND', `弃置单不存在: ${id}`)
  }
  if (disposal.status !== 'PENDING_APPROVAL') {
    return fail('ILLEGAL_STATE_TRANSITION', '弃置单已处理，不可重复审批')
  }
  return {
    ok: true,
    code: null,
    message: '弃置申请已驳回（库存不动）',
    value: { ...disposal, status: 'REJECTED', approver: ctx.approver },
  }
}
