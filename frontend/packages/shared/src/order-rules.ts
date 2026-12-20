/**
 * 平台订单规则共享口径（backend §116，契约 OMS v1.0.34 / OMP v1.0.49，
 * 规格 §11.1.5，TC-WP10-012）：规则属客户级配置（OMP 不代配），OMS
 * 两占位节点（oms.platform-orders.rules / oms.system.order-rules）落
 * 同一真页。列表序即优先级、首命中即止；条件组全集（空=不限）、
 * 动作三件套（发货仓库 + 物流渠道三类面单 + 自动审核）、延时 0–24h。
 * mock 本地引擎与后端服务同语义（校验文案/行数上限同口径）。
 */

export type RuleApplyScope = 'CONDITIONS' | 'ALL'
export type RuleLabelType = 'PLATFORM_LABEL' | 'WAREHOUSE_LABEL' | 'UPLOADED_LABEL'

export const RULE_LABEL_TYPE_LABELS: Record<RuleLabelType, string> = {
  PLATFORM_LABEL: '平台面单',
  WAREHOUSE_LABEL: '仓库面单',
  UPLOADED_LABEL: '自上传面单',
}

export const RULE_APPLY_SCOPE_LABELS: Record<RuleApplyScope, string> = {
  CONDITIONS: '按条件命中',
  ALL: '全部订单',
}

/** 条件组全集（规格 §11.1.5.2；空集合/空值=该维度不限） */
export interface RuleConditions {
  platformCodes: string[]
  siteCodes: string[]
  storeCodes: string[]
  recipientCountries: string[]
  recipientStates: string[]
  recipientCities: string[]
  recipientZips: string[]
  skus: string[]
  weightGtKg: number | null
  weightLtKg: number | null
  trackingNoPrefixes: string[]
  trackingNoContains: string[]
  orderTags: string[]
  platformCarrierCodes: string[]
  tiktokWarehouseCodes: string[]
  temuWarehouseNames: string[]
  sheinWarehouseNames: string[]
}

export function emptyRuleConditions(): RuleConditions {
  return {
    platformCodes: [],
    siteCodes: [],
    storeCodes: [],
    recipientCountries: [],
    recipientStates: [],
    recipientCities: [],
    recipientZips: [],
    skus: [],
    weightGtKg: null,
    weightLtKg: null,
    trackingNoPrefixes: [],
    trackingNoContains: [],
    orderTags: [],
    platformCarrierCodes: [],
    tiktokWarehouseCodes: [],
    temuWarehouseNames: [],
    sheinWarehouseNames: [],
  }
}

/** 多行文本 ↔ 条件数组（逐行 trim、空行丢弃） */
export function linesToList(text: string): string[] {
  return text
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
}

export function listToLines(list: string[] | undefined): string {
  return (list ?? []).join('\n')
}

export interface OrderRule {
  id: number
  customerId: number
  name: string
  enabled: boolean
  /** 列表序即优先级（越小越靠上） */
  priority: number
  delayHours: number
  applyScope: RuleApplyScope
  conditions: RuleConditions
  deliveryMode: 'DROP_SHIPPING'
  warehouseId: number
  channelCode: string
  labelType: RuleLabelType
  autoAudit: boolean
}

export interface OrderRuleInput {
  name: string
  enabled: boolean
  delayHours: number
  applyScope: RuleApplyScope
  conditions: RuleConditions
  warehouseId: number
  channelCode: string
  labelType: RuleLabelType
  autoAudit: boolean
}

/** 行数上限（backend §116 服务层校验同口径） */
const CONDITION_LINE_LIMITS: Array<[keyof RuleConditions, number, string]> = [
  ['recipientStates', 200, '省州'],
  ['recipientCities', 200, '城市'],
  ['recipientZips', 2000, '邮编'],
  ['trackingNoPrefixes', 100, '跟踪号开头'],
  ['trackingNoContains', 100, '跟踪号包含'],
  ['tiktokWarehouseCodes', 200, 'TikTok仓库代码'],
  ['temuWarehouseNames', 200, 'Temu仓库名称'],
  ['sheinWarehouseNames', 200, 'Shein仓库名称'],
]

export function validateOrderRuleInput(input: OrderRuleInput): string {
  if (!input.name.trim()) return '规则名称必填'
  if (!input.warehouseId) return '发货仓库必填'
  if (!input.channelCode.trim()) return '物流渠道必填'
  if (!Number.isInteger(input.delayHours) || input.delayHours < 0 || input.delayHours > 24) {
    return '延时生效小时数须在 0–24 之间'
  }
  for (const [key, limit, label] of CONDITION_LINE_LIMITS) {
    const list = input.conditions[key] as string[]
    if (list.length > limit) return `${label}行数超过上限 ${limit}`
  }
  return ''
}

/** 条件摘要（列表呈现：非空维度计数 + 首个平台/国家） */
export function ruleConditionSummary(rule: OrderRule): string {
  if (rule.applyScope === 'ALL') return '全部订单'
  const parts: string[] = []
  const c = rule.conditions
  if (c.platformCodes.length) parts.push(`平台 ${c.platformCodes.join('/')}`)
  if (c.recipientCountries.length) parts.push(`国家 ${c.recipientCountries.join('/')}`)
  if (c.storeCodes.length) parts.push(`店铺 ${c.storeCodes.length} 个`)
  if (c.skus.length) parts.push(`SKU ${c.skus.length} 个`)
  if (c.weightGtKg !== null || c.weightLtKg !== null) {
    parts.push(`重量 ${c.weightGtKg ?? '—'}–${c.weightLtKg ?? '—'}kg`)
  }
  const others = [
    c.siteCodes,
    c.recipientStates,
    c.recipientCities,
    c.recipientZips,
    c.trackingNoPrefixes,
    c.trackingNoContains,
    c.orderTags,
    c.platformCarrierCodes,
    c.tiktokWarehouseCodes,
    c.temuWarehouseNames,
    c.sheinWarehouseNames,
  ].filter((l) => l.length).length
  if (others) parts.push(`其他条件 ${others} 项`)
  return parts.length ? parts.join('；') : '无条件（全部命中）'
}

// --- mock 本地引擎（同后端语义） ----------------------------------------------

let mockRules: OrderRule[] = []
let mockNextId = 1

export function resetOrderRulesMockState(): void {
  mockRules = []
  mockNextId = 1
}

function cloneRule(r: OrderRule): OrderRule {
  return { ...r, conditions: { ...emptyRuleConditions(), ...r.conditions } }
}

export function listOrderRulesLocal(customerId: number): OrderRule[] {
  return mockRules
    .filter((r) => r.customerId === customerId)
    .sort((a, b) => a.priority - b.priority)
    .map(cloneRule)
}

export function createOrderRuleLocal(customerId: number, input: OrderRuleInput): OrderRule {
  const error = validateOrderRuleInput(input)
  if (error) throw new Error(error)
  const mine = mockRules.filter((r) => r.customerId === customerId)
  const rule: OrderRule = {
    id: mockNextId++,
    customerId,
    name: input.name.trim(),
    enabled: input.enabled,
    priority: mine.length ? Math.max(...mine.map((r) => r.priority)) + 1 : 1,
    delayHours: input.delayHours,
    applyScope: input.applyScope,
    conditions: { ...emptyRuleConditions(), ...input.conditions },
    deliveryMode: 'DROP_SHIPPING',
    warehouseId: input.warehouseId,
    channelCode: input.channelCode.trim(),
    labelType: input.labelType,
    autoAudit: input.autoAudit,
  }
  mockRules.push(rule)
  return cloneRule(rule)
}

function ownedRule(customerId: number, id: number): OrderRule {
  const rule = mockRules.find((r) => r.id === id && r.customerId === customerId)
  if (!rule) throw new Error('规则不存在')
  return rule
}

export function updateOrderRuleLocal(
  customerId: number,
  id: number,
  input: OrderRuleInput,
): OrderRule {
  const error = validateOrderRuleInput(input)
  if (error) throw new Error(error)
  const rule = ownedRule(customerId, id)
  Object.assign(rule, {
    name: input.name.trim(),
    enabled: input.enabled,
    delayHours: input.delayHours,
    applyScope: input.applyScope,
    conditions: { ...emptyRuleConditions(), ...input.conditions },
    warehouseId: input.warehouseId,
    channelCode: input.channelCode.trim(),
    labelType: input.labelType,
    autoAudit: input.autoAudit,
  })
  return cloneRule(rule)
}

export function deleteOrderRuleLocal(customerId: number, id: number): void {
  ownedRule(customerId, id)
  mockRules = mockRules.filter((r) => r.id !== id)
}

/** 拖拽重排：给定序为新列表序，未列入者按原序排后 */
export function reorderOrderRulesLocal(customerId: number, ruleIds: number[]): OrderRule[] {
  const mine = listOrderRulesLocal(customerId)
  const ordered = [
    ...ruleIds.map((id) => mine.find((r) => r.id === id)).filter((r) => r !== undefined),
    ...mine.filter((r) => !ruleIds.includes(r.id)),
  ]
  ordered.forEach((r, i) => {
    ownedRule(customerId, r.id).priority = i + 1
  })
  return listOrderRulesLocal(customerId)
}

export function batchStatusOrderRulesLocal(
  customerId: number,
  ruleIds: number[],
  enabled: boolean,
): OrderRule[] {
  for (const id of ruleIds) ownedRule(customerId, id).enabled = enabled
  return listOrderRulesLocal(customerId)
}

export function batchDeleteOrderRulesLocal(customerId: number, ruleIds: number[]): number {
  for (const id of ruleIds) ownedRule(customerId, id)
  mockRules = mockRules.filter((r) => !ruleIds.includes(r.id))
  return ruleIds.length
}
