/**
 * 预警规则与预警消息领域口径（P0009 入规格 §10.3，backend/README §47/§49；
 * 契约 OMP v1.0.16 新增面、v1.0.17 波次落点修订：WAVE_ORDER 消息客户可空）：
 *
 * - 条件全集 25 项（深挖三十七轮增工单 SLA 超时）与后端 WarningCondition 枚举逐字一致（代码 / 中文标签 /
 *   阈值型标记）：入库 3（一件上架超时为阈值型、破损/差异为事件型）、
 *   出库超时 15（一件代发 8 + 波次单拣货 1 + 备货中转 6，均为阈值型）、
 *   异常 6（事件型、无阈值）。页面分组按此三组呈现。
 * - 本地规则（mock 模式）与后端 WarningRuleService / WarningMessageService
 *   逐条同源：校验顺序、错误码与明示文案均照原文（见 validate 注释），
 *   页面以 `[code] message` 呈现，与 real 模式 ApiError 透传同形。
 * - webhook 地址为密钥规格（D0011）：视图只带掩码 + 长度；mock 本地保管的
 *   明文仅存页面内存侧表、供保留/清空/测试推送语义模拟，永不进入呈现。
 */
import type {
  WarningConditionSpecDto,
  WarningMessageDto,
  WarningMessageFilter,
  WarningPushStatus,
  WarningRemindType,
  WarningRuleSavePayload,
  WarningRuleViewDto,
  WarningTestPushResultDto,
} from './api'

// ---------------------------------------------------------------------------
// 条件全集（后端 WarningCondition 枚举原文序）与分组
// ---------------------------------------------------------------------------

export type WarningConditionGroup = 'INBOUND' | 'OUTBOUND_TIMEOUT' | 'EXCEPTION' | 'TICKET'

export interface WarningConditionMeta {
  code: string
  /** 后端枚举 label 原文 */
  label: string
  /** true = 阈值型（必须配 >0 小时阈值）；false = 事件型（阈值必须为空） */
  thresholdRequired: boolean
  group: WarningConditionGroup
}

export const WARNING_CONDITION_GROUPS: { key: WarningConditionGroup; title: string }[] = [
  { key: 'INBOUND', title: '入库' },
  { key: 'OUTBOUND_TIMEOUT', title: '出库超时' },
  { key: 'EXCEPTION', title: '异常' },
  { key: 'TICKET', title: '工单' },
]

export const WARNING_CONDITIONS: WarningConditionMeta[] = [
  // 入库组（3）
  {
    code: 'INBOUND_PUTAWAY_TIMEOUT',
    label: '入库上架超时',
    thresholdRequired: true,
    group: 'INBOUND',
  },
  { code: 'INBOUND_DAMAGE', label: '入库破损异常', thresholdRequired: false, group: 'INBOUND' },
  {
    code: 'INBOUND_DISCREPANCY',
    label: '入库差异异常',
    thresholdRequired: false,
    group: 'INBOUND',
  },
  // 出库超时组（15，均为阈值型）
  {
    code: 'DROPSHIP_WAVE_TIMEOUT',
    label: '一件代发-生成波次超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_PICKING_TIMEOUT',
    label: '一件代发-拣货超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_OUTBOUND_TIMEOUT',
    label: '一件代发-出库超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_INTERCEPT_TIMEOUT',
    label: '一件代发-截单处理超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_COLLECTION_TIMEOUT',
    label: '一件代发-揽收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_SIGNING_TIMEOUT',
    label: '一件代发-签收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_RETENTION_TIMEOUT',
    label: '一件代发-滞留超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'DROPSHIP_RETURN_SIGNING_TIMEOUT',
    label: '一件代发-退件签收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'WAVE_PICKING_TIMEOUT',
    label: '波次单拣货超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_OUTBOUND_TIMEOUT',
    label: '备货中转-出库超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_INTERCEPT_TIMEOUT',
    label: '备货中转-截单处理超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_COLLECTION_TIMEOUT',
    label: '备货中转-揽收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_SIGNING_TIMEOUT',
    label: '备货中转-签收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_RETENTION_TIMEOUT',
    label: '备货中转-滞留超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  {
    code: 'TRANSFER_RETURN_SIGNING_TIMEOUT',
    label: '备货中转-退件签收超时',
    thresholdRequired: true,
    group: 'OUTBOUND_TIMEOUT',
  },
  // 异常组（6，均为事件型）
  {
    code: 'ORDER_EXCEPTION_DROPSHIP',
    label: '订单异常（一件代发）',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  {
    code: 'ORDER_EXCEPTION_TRANSFER',
    label: '订单异常（备货中转）',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  {
    code: 'SHIPMENT_FAILURE_DROPSHIP',
    label: '发货失败（一件代发）',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  {
    code: 'SHIPMENT_FAILURE_TRANSFER',
    label: '发货失败（备货中转）',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  {
    code: 'ORDER_CANCEL_FAILURE',
    label: '订单取消失败',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  {
    code: 'CHANNEL_AUDIT_TIMEOUT',
    label: '物流渠道审核超时',
    thresholdRequired: false,
    group: 'EXCEPTION',
  },
  // 工单组（1，深挖三十七轮 backend §157：OPEN/IN_PROGRESS 停留超
  // N 小时触发，等客户 WAITING_CUSTOMER 不计、终态不扫；阈值型）
  {
    code: 'WORK_TICKET_SLA_TIMEOUT',
    label: '工单SLA超时',
    thresholdRequired: true,
    group: 'TICKET',
  },
]

const CONDITION_BY_CODE = new Map(WARNING_CONDITIONS.map((c) => [c.code, c] as const))

export function warningConditionByCode(code: string): WarningConditionMeta | undefined {
  return CONDITION_BY_CODE.get(code)
}

/** 条件中文名：目录内取 label；目录外（TEST 等）原样回代码 */
export function warningConditionLabel(code: string): string {
  if (code === 'TEST') return '测试消息'
  return CONDITION_BY_CODE.get(code)?.label ?? code
}

/** 单个条件的列表摘要：阈值型带「>N 小时」 */
export function formatWarningCondition(spec: WarningConditionSpecDto): string {
  const label = warningConditionLabel(spec.code)
  return spec.thresholdHours != null ? `${label}（>${spec.thresholdHours} 小时）` : label
}

/** 规则列表的条件摘要（顿号连接，溢出由页面样式截断） */
export function formatWarningConditions(conditions: WarningConditionSpecDto[]): string {
  return conditions.map(formatWarningCondition).join('、')
}

// ---------------------------------------------------------------------------
// 标签
// ---------------------------------------------------------------------------

export const WARNING_REMIND_TYPE_LABELS: Record<WarningRemindType, string> = {
  SYSTEM_NOTICE: '系统提示',
  WECOM_WEBHOOK: '外部群聊推送（企业微信）',
}

export const WARNING_MESSAGE_STATUS_LABELS: Record<string, string> = {
  PENDING: '待处理',
  HANDLED: '已处理',
}

export const WARNING_PUSH_STATUS_LABELS: Record<string, string> = {
  NOT_REQUIRED: '无需推送',
  PENDING: '待推送',
  // 深挖五十八轮（backend §178 推送认领租约）：已认领发送中，与待推送可区分
  SENDING: '发送中',
  SENT: '已推送',
  FAILED: '推送失败',
}

/** 推送状态筛选选项（五态全集，序同后端 PushStatus 枚举；标签与 LABELS 逐字一致） */
export const WARNING_PUSH_STATUS_OPTIONS: { value: WarningPushStatus; label: string }[] = (
  ['NOT_REQUIRED', 'PENDING', 'SENDING', 'SENT', 'FAILED'] as WarningPushStatus[]
).map((value) => ({ value, label: WARNING_PUSH_STATUS_LABELS[value] }))

/**
 * 推送状态标签色口径：失败危险红、已推送成功绿、发送中主色（在途明示，
 * 不与待推送信息灰混同）、待推送/无需推送信息灰。
 */
export function warningPushStatusTagType(
  pushStatus: WarningPushStatus,
): 'danger' | 'success' | 'primary' | 'info' {
  if (pushStatus === 'FAILED') return 'danger'
  if (pushStatus === 'SENT') return 'success'
  if (pushStatus === 'SENDING') return 'primary'
  return 'info'
}

export const WARNING_DOC_TYPE_LABELS: Record<string, string> = {
  INBOUND_ORDER: '入库单',
  OUTBOUND_ORDER: '出库单',
  EXCEPTION_PARCEL: '异常件',
  TRANSSHIPMENT_ORDER: '备货中转单',
  // 波次单（契约 OMP v1.0.17 波次落点包）：波次跨多客户、无单一客户落点，
  // 该类型消息 customerId 为空属正常口径（总控裁定 2026-12-08），页面客户
  // 列以占位呈现、不得作数据缺失/异常态处理；仓库落点（波次所属仓）仍绑定。
  WAVE_ORDER: '波次单',
  TEST: '测试消息',
}

// ---------------------------------------------------------------------------
// 本地规则结果（与 DispositionLocalResult 同形）
// ---------------------------------------------------------------------------

export interface WarningLocalResult<T> {
  ok: boolean
  /** 失败时的错误码（与后端 ErrorCode 枚举名一致，页面以 [code] 前缀呈现） */
  code: string | null
  /** 失败时为后端同源明示文案；成功时为完成文案 */
  message: string
  value?: T
}

function fail<T>(code: string, message: string): WarningLocalResult<T> {
  return { ok: false, code, message }
}

// ---------------------------------------------------------------------------
// 规则保存校验（WarningRuleService.validate 同源：顺序与文案逐字一致）
// ---------------------------------------------------------------------------

/**
 * 与后端 validate 同源：入参 remindTarget 为「生效地址」（更新合并后的值由
 * updateWarningRuleLocal 先行合并再调用本函数，与服务层口径一致）。
 * 返回归一后的地址（SYSTEM_NOTICE 恒 null、WEBHOOK 为 trim 后值）。
 */
export function validateWarningRuleLocal(input: {
  name: string | null
  remindType: WarningRemindType | null
  remindTarget: string | null
  conditions: { code: string | null; thresholdHours: number | null }[] | null
}): WarningLocalResult<{ target: string | null }> {
  if (input.name == null || !input.name.trim()) {
    return fail('VALIDATION_FAILED', '规则名称不能为空')
  }
  if (input.remindType == null) {
    return fail('VALIDATION_FAILED', '提醒方式不能为空')
  }
  if (input.conditions == null || input.conditions.length === 0) {
    return fail('VALIDATION_FAILED', '推送条件不能为空')
  }
  const seen = new Set<string>()
  for (const spec of input.conditions) {
    if (spec == null || spec.code == null) {
      return fail('VALIDATION_FAILED', '推送条件代码不能为空')
    }
    if (seen.has(spec.code)) {
      return fail('VALIDATION_FAILED', `推送条件重复: ${spec.code}`)
    }
    seen.add(spec.code)
    const meta = CONDITION_BY_CODE.get(spec.code)
    if (!meta) {
      // 页面只从全集勾选、不会产生目录外代码；此为本地防御分支
      return fail('VALIDATION_FAILED', `推送条件代码不合法: ${spec.code}`)
    }
    if (meta.thresholdRequired) {
      if (spec.thresholdHours == null || spec.thresholdHours <= 0) {
        return fail('VALIDATION_FAILED', `条件「${meta.label}」须填写大于 0 的超时小时阈值`)
      }
    } else if (spec.thresholdHours != null) {
      return fail('VALIDATION_FAILED', `事件型条件「${meta.label}」不得填写超时阈值`)
    }
  }
  let target = input.remindTarget == null ? null : input.remindTarget.trim()
  if (input.remindType === 'SYSTEM_NOTICE') {
    target = null
  } else {
    if (target == null || target === '') {
      return fail('VALIDATION_FAILED', '外部群聊推送须填写 webhook 地址')
    }
    if (!target.startsWith('https://')) {
      return fail('VALIDATION_FAILED', 'webhook 地址格式不合法（须为 https 地址）')
    }
  }
  return { ok: true, code: null, message: '', value: { target } }
}

function toRuleView(
  base: WarningRuleViewDto | null,
  id: number,
  name: string,
  remindType: WarningRemindType,
  target: string | null,
  conditions: WarningConditionSpecDto[],
  enabled: boolean,
  nowIso: string,
): WarningRuleViewDto {
  const present = target != null && target !== ''
  return {
    id,
    name,
    remindType,
    remindTargetPresent: present,
    remindTargetMasked: present ? '********' : null,
    remindTargetLength: present ? target.length : null,
    conditions: conditions.map((c) => ({ code: c.code, thresholdHours: c.thresholdHours })),
    enabled,
    lastPushAt: base?.lastPushAt ?? null,
    createdAt: base?.createdAt ?? nowIso,
    updatedAt: nowIso,
  }
}

/** 本地新建规则（WarningRuleService.create 同源）；value 附带本地保管的明文地址 */
export function createWarningRuleLocal(
  rules: WarningRuleViewDto[],
  payload: WarningRuleSavePayload,
  ctx: { nextId: number; nowIso: string },
): WarningLocalResult<{ rule: WarningRuleViewDto; targetPlain: string | null }> {
  const validated = validateWarningRuleLocal({
    name: payload.name,
    remindType: payload.remindType,
    remindTarget: payload.remindTarget ?? null,
    conditions: payload.conditions,
  })
  if (!validated.ok || !validated.value) {
    return fail(validated.code ?? 'VALIDATION_FAILED', validated.message)
  }
  const target = validated.value.target
  const rule = toRuleView(
    null,
    ctx.nextId,
    payload.name.trim(),
    payload.remindType,
    target,
    payload.conditions,
    payload.enabled ?? true,
    ctx.nowIso,
  )
  void rules
  return { ok: true, code: null, message: '预警规则已新建', value: { rule, targetPlain: target } }
}

/**
 * 本地更新规则（WarningRuleService.update 同源）：remindTarget 未提供
 * （null/undefined）= 保留原值（切 SYSTEM_NOTICE 时清空）、空串 = 清空、
 * 非空 = 换新；合并后再走同一 validate。
 */
export function updateWarningRuleLocal(
  rules: WarningRuleViewDto[],
  id: number,
  payload: WarningRuleSavePayload,
  currentTargetPlain: string | null,
  ctx: { nowIso: string },
): WarningLocalResult<{ rule: WarningRuleViewDto; targetPlain: string | null }> {
  const existing = rules.find((r) => r.id === id)
  if (!existing) {
    return fail('NOT_FOUND', `预警规则不存在: ${id}`)
  }
  let target = payload.remindTarget ?? null
  if (target == null) {
    target = payload.remindType === 'SYSTEM_NOTICE' ? null : currentTargetPlain
  }
  const validated = validateWarningRuleLocal({
    name: payload.name,
    remindType: payload.remindType,
    remindTarget: target,
    conditions: payload.conditions,
  })
  if (!validated.ok || !validated.value) {
    return fail(validated.code ?? 'VALIDATION_FAILED', validated.message)
  }
  const nextTarget = validated.value.target
  const rule = toRuleView(
    existing,
    id,
    payload.name.trim(),
    payload.remindType,
    nextTarget,
    payload.conditions,
    payload.enabled ?? existing.enabled,
    ctx.nowIso,
  )
  return {
    ok: true,
    code: null,
    message: '预警规则已保存',
    value: { rule, targetPlain: nextTarget },
  }
}

/** 本地启停（WarningRuleService.setEnabled 同源） */
export function setWarningRuleEnabledLocal(
  rules: WarningRuleViewDto[],
  id: number,
  enabled: boolean,
  ctx: { nowIso: string },
): WarningLocalResult<WarningRuleViewDto> {
  const existing = rules.find((r) => r.id === id)
  if (!existing) {
    return fail('NOT_FOUND', `预警规则不存在: ${id}`)
  }
  return {
    ok: true,
    code: null,
    message: enabled ? '预警规则已启用' : '预警规则已停用',
    value: { ...existing, enabled, updatedAt: ctx.nowIso },
  }
}

/** 本地删除（WarningRuleService.delete 同源：消息为历史记录保留，不随删） */
export function deleteWarningRuleLocal(
  rules: WarningRuleViewDto[],
  id: number,
): WarningLocalResult<true> {
  if (!rules.some((r) => r.id === id)) {
    return fail('NOT_FOUND', `预警规则不存在: ${id}`)
  }
  return { ok: true, code: null, message: '预警规则已删除', value: true }
}

/**
 * 本地测试推送（WarningRuleService.testPush 同源）：
 * - SYSTEM_NOTICE：生成一条 TEST 测试消息入队（value.message 为新消息）；
 * - WECOM_WEBHOOK：地址未填回「webhook 地址未填，测试不可用」；已填时
 *   本地不真实发送、按连通成功模拟（real 模式以网关 errcode 原文为准）。
 */
export function testPushWarningRuleLocal(
  rule: WarningRuleViewDto,
  targetPlain: string | null,
  ctx: { nextMessageId: number; nowIso: string },
): WarningLocalResult<{ outcome: WarningTestPushResultDto; message: WarningMessageDto | null }> {
  if (rule.remindType === 'SYSTEM_NOTICE') {
    const message: WarningMessageDto = {
      id: ctx.nextMessageId,
      ruleId: rule.id,
      warningType: 'TEST',
      docNo: 'TEST',
      docType: 'TEST',
      warehouseId: null,
      customerId: null,
      summary: `规则「${rule.name}」系统提示测试消息`,
      warnedAt: ctx.nowIso,
      status: 'PENDING',
      handlerId: null,
      handlerName: null,
      handledAt: null,
      waveAt: null,
      pickedAt: null,
      outboundAt: null,
      onlineAt: null,
      deliveredAt: null,
      receivedAt: null,
      countedAt: null,
      pushStatus: 'NOT_REQUIRED',
      pushError: null,
      pushedAt: null,
    }
    return {
      ok: true,
      code: null,
      message: '测试消息已入预警队列',
      value: {
        outcome: {
          remindType: rule.remindType,
          success: true,
          errcode: null,
          message: '测试消息已入预警队列',
          warningMessageId: message.id,
        },
        message,
      },
    }
  }
  if (targetPlain == null || !targetPlain.trim()) {
    return fail('VALIDATION_FAILED', 'webhook 地址未填，测试不可用')
  }
  return {
    ok: true,
    code: null,
    message: '测试推送成功',
    value: {
      outcome: {
        remindType: rule.remindType,
        success: true,
        errcode: 0,
        message: '测试推送成功',
        warningMessageId: null,
      },
      message: null,
    },
  }
}

// ---------------------------------------------------------------------------
// 消息队列：筛选 / 处理闭环（WarningMessageService 同源）
// ---------------------------------------------------------------------------

/**
 * 本地筛选（仓储 search 同源）：离散参数精确匹配、空即不筛；时间窗
 * [warnedFrom, warnedTo)；按预警时间倒序、同刻按 id 倒序。
 */
export function filterWarningMessagesLocal(
  messages: WarningMessageDto[],
  filter: WarningMessageFilter = {},
): WarningMessageDto[] {
  const from = filter.warnedFrom ? Date.parse(filter.warnedFrom) : null
  const to = filter.warnedTo ? Date.parse(filter.warnedTo) : null
  return messages
    .filter((m) => {
      if (filter.warningType && m.warningType !== filter.warningType) return false
      if (filter.status && m.status !== filter.status) return false
      if (filter.pushStatus && m.pushStatus !== filter.pushStatus) return false
      if (filter.handlerId != null && m.handlerId !== filter.handlerId) return false
      if (filter.warehouseId != null && m.warehouseId !== filter.warehouseId) return false
      if (filter.customerId != null && m.customerId !== filter.customerId) return false
      if (filter.ruleId != null && m.ruleId !== filter.ruleId) return false
      if (filter.docNo && m.docNo !== filter.docNo) return false
      const warned = Date.parse(m.warnedAt)
      if (from != null && warned < from) return false
      if (to != null && warned >= to) return false
      return true
    })
    .sort((a, b) => Date.parse(b.warnedAt) - Date.parse(a.warnedAt) || b.id - a.id)
}

/** 本地标记已处理（markHandled 同源：已处理再标记幂等、不改写首次处理痕） */
export function handleWarningMessageLocal(
  messages: WarningMessageDto[],
  id: number,
  handler: { id: number | null; name: string },
  ctx: { nowIso: string },
): WarningLocalResult<WarningMessageDto> {
  const existing = messages.find((m) => m.id === id)
  if (!existing) {
    return fail('NOT_FOUND', `预警消息不存在: ${id}`)
  }
  if (existing.status === 'HANDLED') {
    return { ok: true, code: null, message: '预警消息已处理', value: existing }
  }
  return {
    ok: true,
    code: null,
    message: '预警消息已标记为已处理',
    value: {
      ...existing,
      status: 'HANDLED',
      handlerId: handler.id,
      handlerName: handler.name,
      handledAt: ctx.nowIso,
    },
  }
}

/** 本地回退待处理（markPending 同源：清空处理痕；已待处理幂等） */
export function unhandleWarningMessageLocal(
  messages: WarningMessageDto[],
  id: number,
): WarningLocalResult<WarningMessageDto> {
  const existing = messages.find((m) => m.id === id)
  if (!existing) {
    return fail('NOT_FOUND', `预警消息不存在: ${id}`)
  }
  if (existing.status === 'PENDING') {
    return { ok: true, code: null, message: '预警消息已在待处理队列', value: existing }
  }
  return {
    ok: true,
    code: null,
    message: '预警消息已回退为待处理',
    value: { ...existing, status: 'PENDING', handlerId: null, handlerName: null, handledAt: null },
  }
}

// ---------------------------------------------------------------------------
// 页面记录（DTO → 记录：目录回填，未命中如实回落数值 ID，不臆造）
// ---------------------------------------------------------------------------

export interface WarningQueueRecord extends WarningMessageDto {
  /** 规则名（目录回填；规则已删除/未命中时为 null，页面回落「规则 #id」） */
  ruleName: string | null
  warehouseCode: string | null
  customerCode: string | null
}

export function warningMessageToRecord(
  dto: WarningMessageDto,
  ctx: {
    ruleNameById?: ReadonlyMap<number, string>
    warehouseCodeById?: ReadonlyMap<number, string>
    customerCodeById?: ReadonlyMap<number, string>
  },
): WarningQueueRecord {
  return {
    ...dto,
    ruleName: ctx.ruleNameById?.get(dto.ruleId) ?? null,
    warehouseCode:
      dto.warehouseId == null
        ? null
        : (ctx.warehouseCodeById?.get(dto.warehouseId) ?? String(dto.warehouseId)),
    customerCode:
      dto.customerId == null
        ? null
        : (ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId)),
  }
}

// ---------------------------------------------------------------------------
// Mock 种子（mock 模式页面本地状态的初始值；目录与演示主数据同名对齐）
// ---------------------------------------------------------------------------

/** mock 本地保管的演示 webhook 明文（仅供本地语义模拟，永不呈现） */
export const MOCK_WARNING_WEBHOOK_TARGET =
  'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=mock-key-0001'

export const MOCK_WARNING_RULES: WarningRuleViewDto[] = [
  {
    id: 1,
    name: '入库超时与差异预警',
    remindType: 'SYSTEM_NOTICE',
    remindTargetPresent: false,
    remindTargetMasked: null,
    remindTargetLength: null,
    conditions: [
      { code: 'INBOUND_PUTAWAY_TIMEOUT', thresholdHours: 24 },
      { code: 'INBOUND_DISCREPANCY', thresholdHours: null },
    ],
    enabled: true,
    lastPushAt: null,
    createdAt: '2026-12-06T08:00:00Z',
    updatedAt: '2026-12-06T08:00:00Z',
  },
  {
    id: 2,
    name: '出库超时群推送',
    remindType: 'WECOM_WEBHOOK',
    remindTargetPresent: true,
    remindTargetMasked: '********',
    remindTargetLength: MOCK_WARNING_WEBHOOK_TARGET.length,
    conditions: [
      { code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 4 },
      { code: 'DROPSHIP_OUTBOUND_TIMEOUT', thresholdHours: 8 },
      { code: 'ORDER_EXCEPTION_DROPSHIP', thresholdHours: null },
    ],
    enabled: true,
    lastPushAt: '2026-12-08T02:30:00Z',
    createdAt: '2026-12-06T08:05:00Z',
    updatedAt: '2026-12-08T02:30:00Z',
  },
  {
    id: 3,
    name: '中转滞留预警',
    remindType: 'SYSTEM_NOTICE',
    remindTargetPresent: false,
    remindTargetMasked: null,
    remindTargetLength: null,
    conditions: [{ code: 'TRANSFER_RETENTION_TIMEOUT', thresholdHours: 48 }],
    enabled: false,
    lastPushAt: null,
    createdAt: '2026-12-06T08:10:00Z',
    updatedAt: '2026-12-07T01:00:00Z',
  },
  {
    id: 4,
    name: '波次拣货超时预警',
    remindType: 'SYSTEM_NOTICE',
    remindTargetPresent: false,
    remindTargetMasked: null,
    remindTargetLength: null,
    conditions: [{ code: 'WAVE_PICKING_TIMEOUT', thresholdHours: 2 }],
    enabled: true,
    lastPushAt: null,
    createdAt: '2026-12-06T08:15:00Z',
    updatedAt: '2026-12-06T08:15:00Z',
  },
]

export const MOCK_WARNING_QUEUE_MESSAGES: WarningMessageDto[] = [
  {
    // 波次单拣货超时（契约 OMP v1.0.17）：绑波次单据 + 波次所属仓，
    // 客户为空属正常口径（波次跨客户），页面客户列占位呈现
    id: 106,
    ruleId: 4,
    warningType: 'WAVE_PICKING_TIMEOUT',
    docNo: 'WAV20261208002',
    docType: 'WAVE_ORDER',
    warehouseId: 21,
    customerId: null,
    summary: '波次单生成后超过 2 小时未完成拣货（波次跨客户，无单一客户落点）',
    warnedAt: '2026-12-08T04:20:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: '2026-12-08T02:15:00Z',
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'NOT_REQUIRED',
    pushError: null,
    pushedAt: null,
  },
  {
    id: 101,
    ruleId: 2,
    warningType: 'DROPSHIP_PICKING_TIMEOUT',
    docNo: 'OUT20261208001',
    docType: 'OUTBOUND_ORDER',
    warehouseId: 21,
    customerId: 11,
    summary: '一件代发出库单生成波次后超过 4 小时未拣货',
    warnedAt: '2026-12-08T03:05:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: '2026-12-07T22:40:00Z',
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'SENT',
    pushError: null,
    pushedAt: '2026-12-08T03:05:06Z',
  },
  {
    id: 102,
    ruleId: 1,
    warningType: 'INBOUND_DISCREPANCY',
    docNo: 'IN20261208007',
    docType: 'INBOUND_ORDER',
    warehouseId: 21,
    customerId: 11,
    summary: '入库单收货完成存在数量差异（少收 2 件）',
    warnedAt: '2026-12-08T02:12:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: null,
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: '2026-12-08T01:50:00Z',
    countedAt: '2026-12-08T02:10:00Z',
    pushStatus: 'NOT_REQUIRED',
    pushError: null,
    pushedAt: null,
  },
  {
    id: 103,
    ruleId: 2,
    warningType: 'ORDER_EXCEPTION_DROPSHIP',
    docNo: 'OUT20261207019',
    docType: 'OUTBOUND_ORDER',
    warehouseId: 21,
    customerId: 12,
    summary: '一件代发出库单提交校验异常，已落异常队列',
    warnedAt: '2026-12-07T15:44:00Z',
    status: 'HANDLED',
    handlerId: 31,
    handlerName: '平台管理员',
    handledAt: '2026-12-07T16:02:00Z',
    waveAt: null,
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'FAILED',
    pushError: 'errcode=93000 errmsg=invalid webhook key',
    pushedAt: null,
  },
  {
    id: 104,
    ruleId: 1,
    warningType: 'TEST',
    docNo: 'TEST',
    docType: 'TEST',
    warehouseId: null,
    customerId: null,
    summary: '规则「入库超时与差异预警」系统提示测试消息',
    warnedAt: '2026-12-07T09:30:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: null,
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'NOT_REQUIRED',
    pushError: null,
    pushedAt: null,
  },
  {
    id: 105,
    ruleId: 3,
    warningType: 'TRANSFER_RETENTION_TIMEOUT',
    docNo: 'TR20261206003',
    docType: 'TRANSSHIPMENT_ORDER',
    warehouseId: 22,
    customerId: 12,
    summary: '备货中转单滞留超过 48 小时未处理',
    warnedAt: '2026-12-06T20:15:00Z',
    status: 'HANDLED',
    handlerId: 32,
    handlerName: '运营专员',
    handledAt: '2026-12-06T21:03:00Z',
    waveAt: null,
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: '2026-12-06T10:00:00Z',
    receivedAt: '2026-12-05T08:20:00Z',
    countedAt: null,
    pushStatus: 'NOT_REQUIRED',
    pushError: null,
    pushedAt: null,
  },
  {
    // 深挖五十八轮：SENDING 发送中种子（推送认领租约在途，mock 筛选/标签可见）
    id: 107,
    ruleId: 2,
    warningType: 'DROPSHIP_PICKING_TIMEOUT',
    docNo: 'OUT20261208002',
    docType: 'OUTBOUND_ORDER',
    warehouseId: 21,
    customerId: 11,
    summary: '一件代发出库单生成波次后超过 4 小时未拣货（群推送发送中）',
    warnedAt: '2026-12-08T04:05:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: '2026-12-08T00:00:00Z',
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'SENDING',
    pushError: null,
    pushedAt: null,
  },
]

/** mock 模式目录（与 MOCK_WARNING_QUEUE_MESSAGES 的落点 ID 集对齐） */
export const MOCK_WARNING_WAREHOUSES: { id: number; code: string; name: string }[] = [
  { id: 21, code: 'MUSEZIYING', name: 'MUSETEST自营仓' },
  { id: 22, code: 'MUSEEU01', name: 'MUSETEST欧洲仓' },
]

export const MOCK_WARNING_CUSTOMERS: { id: number; code: string; name: string }[] = [
  { id: 11, code: '5PAE001', name: 'MUSETEST客户' },
  { id: 12, code: '5PAE002', name: 'MUSETEST-EUR客户' },
]

export const MOCK_WARNING_HANDLERS: { id: number; name: string }[] = [
  { id: 31, name: '平台管理员' },
  { id: 32, name: '运营专员' },
]
