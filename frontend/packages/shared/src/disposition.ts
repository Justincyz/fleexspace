/**
 * 处置簇领域口径（D0010 定案，backend/README §42；契约 WMS v1.0.15 / v1.0.17）：
 *
 * - 核查处置状态集数据化：状态 = code（大写蛇形、租户内唯一、建后不可变）/
 *   name / actionType（落点动作，固定集合、建后不可变）/ targetPart（适用
 *   部分，建后不可变）/ scope（适用面，建后不可变）/ billingAction（计费
 *   动作标识，可空）/ destinationRequired（去向必填）/ builtIn / enabled /
 *   sortOrder。适用面（v1.0.17，backend/README §56）：RETURN_LINE 退货面 /
 *   EXCEPTION_PARCEL 异常件面，同一配置集按面分子集、互不串扰；建态适配
 *   校验与后端同源（RESTORE 仅异常件面、PUTAWAY_POSITIVE 仅退货面、
 *   异常件面 targetPart 固定 DEFECTIVE）。首访按面懒种子（退货面三态 +
 *   异常件面四态）与后端 DispositionStateService.ensureSeeded 逐字一致。
 * - 本地规则（mock 模式）与后端服务逐条同源：守卫顺序、错误码与明示文案
 *   均照 DispositionStateService / ReturnService.processDefectivePart /
 *   DefectiveDisposalService / InventoryService.disposeDefective 原文，
 *   页面以 `[code] message` 呈现，与 real 模式 ApiError 透传同形。
 */
import type {
  DefectiveDisposalDto,
  DefectiveDisposalStatus,
  DispositionActionType,
  DispositionScope,
  DispositionStateDto,
  DispositionTargetPart,
  OmsDispositionStateDto,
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
  RESTORE: '移除异常恢复',
}

export const DISPOSITION_TARGET_PART_LABELS: Record<DispositionTargetPart, string> = {
  GOOD: '正品部分',
  DEFECTIVE: '次品部分',
}

export const DISPOSITION_SCOPE_LABELS: Record<DispositionScope, string> = {
  RETURN_LINE: '退货处置面',
  EXCEPTION_PARCEL: '异常件处置面',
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
    scope: 'RETURN_LINE',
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
    scope: 'RETURN_LINE',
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
    scope: 'RETURN_LINE',
    billingAction: 'DISPOSED_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 3,
  },
  // 异常件面四内置态（后端懒种子 sortOrder 11–14；计费标识全为空——与
  // 数据化前零计费等价；EXC_RETURNED 去向非必填、填了留痕，§56 判断项）
  {
    id: 11,
    code: 'EXC_TO_DEFECTIVE',
    name: '转次品',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 11,
  },
  {
    id: 12,
    code: 'EXC_RETURNED',
    name: '退回',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 12,
  },
  {
    id: 13,
    code: 'EXC_DISPOSE',
    name: '销毁',
    actionType: 'DISPOSE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 13,
  },
  {
    id: 14,
    code: 'EXC_RESTORED',
    name: '移除异常恢复',
    actionType: 'RESTORE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 14,
  },
]

/**
 * OMS 只读面本地配置集（mock 模式供数；OMS 异常件页状态名解析接线包
 * 2026-12-10，契约 OMS v1.0.17，后端 §61）：与 real 模式
 * `GET /api/oms/disposition-states?scope=EXCEPTION_PARCEL` 回读同形——
 * 异常件面内置四态投影为客户可见子集六字段（运营侧字段不出面），另含
 * 一条**演示自定义态** EXC_HOLD 暂存待确认（模拟租户在 WMS 配置面自建的
 * 自定义态，供页面测试钉自定义态名称解析；MOCK_DISPOSITION_STATES 本体
 * 仍与后端懒种子逐字一致、不含此条）。停用态同 real 口径照常入集（名称
 * 解析不断链），本集各态均为启用态仅为演示简化。
 */
export const MOCK_OMS_DISPOSITION_STATES: OmsDispositionStateDto[] = [
  ...MOCK_DISPOSITION_STATES.filter((s) => s.scope === 'EXCEPTION_PARCEL').map((s) => ({
    code: s.code,
    name: s.name,
    scope: s.scope,
    actionType: s.actionType,
    enabled: s.enabled,
    sortOrder: s.sortOrder,
  })),
  {
    code: 'EXC_HOLD',
    name: '暂存待确认',
    scope: 'EXCEPTION_PARCEL',
    actionType: 'PUTAWAY_DEFECTIVE',
    enabled: true,
    sortOrder: 15,
  },
]

/**
 * OMS 退货面本地配置集（mock 模式供数；OMS 退货出库页接线包 2026-12-10，
 * 契约 OMS v1.0.17，后端 §61）：与 real 模式
 * `GET /api/oms/disposition-states?scope=RETURN_LINE` 回读同形——退货面
 * 内置三态投影为客户可见子集六字段，另含一条**演示自定义态**
 * RTN_VENDOR_RECHECK 寄回供方复检（模拟租户在 WMS 配置面自建的自定义态，
 * 供页面测试钉退货面自定义态名称解析；与 §37 异常件面 EXC_HOLD 同先例，
 * MOCK_DISPOSITION_STATES 本体仍与后端懒种子逐字一致、不含此条）。
 */
export const MOCK_OMS_RETURN_DISPOSITION_STATES: OmsDispositionStateDto[] = [
  ...MOCK_DISPOSITION_STATES.filter((s) => s.scope === 'RETURN_LINE').map((s) => ({
    code: s.code,
    name: s.name,
    scope: s.scope,
    actionType: s.actionType,
    enabled: s.enabled,
    sortOrder: s.sortOrder,
  })),
  {
    code: 'RTN_VENDOR_RECHECK',
    name: '寄回供方复检',
    scope: 'RETURN_LINE',
    actionType: 'RETURN_TO_MERCHANT',
    enabled: true,
    sortOrder: 4,
  },
]

/**
 * 处置状态名称解析（OMS 只读页关闭去向呈现）：在配置集内按 code 查 name，
 * 内置态与自定义态同一路径；**不按 enabled 过滤**（停用态照常回读、历史
 * 单据去向名称解析不断链，与后端 §61 口径一致）；代码不在集内回 null，
 * 页面回落代码原文呈现（不空白、不臆造名称）。
 */
export function dispositionStateNameOf(
  states: readonly OmsDispositionStateDto[],
  code: string,
): string | null {
  return states.find((s) => s.code === code)?.name ?? null
}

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
    scope?: DispositionScope | null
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
  // 面/动作适配校验（DispositionStateService.create 同源、同序）：建态即拦截
  // 不适配组合，执行面不再出现无义状态
  const effectiveScope: DispositionScope = input.scope ?? 'RETURN_LINE'
  if (input.actionType === 'RESTORE' && effectiveScope !== 'EXCEPTION_PARCEL') {
    return fail('VALIDATION_FAILED', '移除异常恢复（RESTORE）仅适用于异常件处置面，退货面不可选用')
  }
  if (input.actionType === 'PUTAWAY_POSITIVE' && effectiveScope !== 'RETURN_LINE') {
    return fail(
      'VALIDATION_FAILED',
      '正品上架（PUTAWAY_POSITIVE）仅适用于退货处置面，异常件面不可选用',
    )
  }
  if (effectiveScope === 'EXCEPTION_PARCEL' && input.targetPart !== 'DEFECTIVE') {
    return fail(
      'VALIDATION_FAILED',
      '异常件面无正/次品清点分流，适用部分固定为次品部分（DEFECTIVE）',
    )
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
    scope: effectiveScope,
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
  // 适用面守卫（ReturnService 同源、先于适用部分）：异常件面状态不串扰退货面
  if (state.scope !== 'RETURN_LINE') {
    return fail('VALIDATION_FAILED', `处置状态不适用于次品部分（非退货面状态）: ${state.code}`)
  }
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
    case 'RESTORE':
      // 建态矩阵已拦截 RESTORE 落退货面；此处为穷举兜底（与建态原文同口径）
      return fail(
        'VALIDATION_FAILED',
        '移除异常恢复（RESTORE）仅适用于异常件处置面，退货面不可选用',
      )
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
