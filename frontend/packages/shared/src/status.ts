/**
 * 单据状态字典 —— 依据《飞思博物流管理体系 · 完整开发规格》第 5 章状态机。
 * 每台机器给出：状态码/中文名、初始态、终态、允许的状态迁移。
 * 前端渲染、按钮可用性、Mock 数据一律以此为准，不得另行硬编码状态字符串。
 */

export interface StatusDef {
  code: string
  label: string
}

export interface StateMachine {
  id: string
  name: string
  states: StatusDef[]
  initial: string
  terminal: string[]
  transitions: Record<string, string[]>
}

function machine(
  id: string,
  name: string,
  states: Array<[string, string]>,
  initial: string,
  terminal: string[],
  transitions: Record<string, string[]>,
): StateMachine {
  return {
    id,
    name,
    states: states.map(([code, label]) => ({ code, label })),
    initial,
    terminal,
    transitions,
  }
}

/** §5.1 OMS 入库单 */
export const inboundOrderMachine = machine(
  'inboundOrder',
  '入库单（OMS）',
  [
    ['draft', '草稿'],
    ['submitted', '已提交（待入库）'],
    ['receiving', '收货中'],
    ['received', '已收货'],
    ['putaway_in_progress', '上架中'],
    ['completed', '已完成'],
  ],
  'draft',
  ['completed'],
  {
    draft: ['submitted'],
    submitted: ['receiving'],
    receiving: ['received'],
    received: ['putaway_in_progress', 'completed'],
    putaway_in_progress: ['completed'],
    completed: [],
  },
)

/** §5.1 WMS 上架单 */
export const putawayOrderMachine = machine(
  'putawayOrder',
  '上架单（WMS）',
  [
    ['pending', '待上架'],
    ['in_progress', '上架中'],
    ['done', '已上架'],
  ],
  'pending',
  ['done'],
  {
    pending: ['in_progress'],
    in_progress: ['done'],
    done: [],
  },
)

/** §5.2 OMS 一件代发出库单 */
export const outboundOmsMachine = machine(
  'outboundOms',
  '出库单（OMS）',
  [
    ['draft', '草稿'],
    ['pending_submit', '待提交'],
    ['warehouse_processing', '仓库处理中'],
    ['exception', '异常'],
    ['shipped', '已出库'],
    ['cancelled', '已取消'],
  ],
  'draft',
  ['shipped', 'cancelled'],
  {
    draft: ['pending_submit'],
    pending_submit: ['warehouse_processing'],
    warehouse_processing: ['shipped', 'exception'],
    exception: ['warehouse_processing', 'cancelled'],
    shipped: [],
    cancelled: [],
  },
)

/** §5.2 WMS 出库作业（含快捷出库跳过中间态、截单处理） */
export const outboundWmsMachine = machine(
  'outboundWms',
  '出库作业（WMS）',
  [
    ['pending', '待处理'],
    ['picking', '拣货中'],
    ['pending_review', '待复核'],
    ['pending_outbound', '待出库'],
    ['intercepting', '截单处理中'],
    ['intercepted', '已截单回库'],
    ['shipped', '已出库'],
  ],
  'pending',
  ['shipped', 'intercepted'],
  {
    // pending → shipped 为快捷出库（跳过中间态，规格 §5.2 实测口径）
    pending: ['picking', 'shipped', 'intercepting'],
    picking: ['pending_review', 'intercepting'],
    pending_review: ['pending_outbound', 'intercepting'],
    pending_outbound: ['shipped', 'intercepting'],
    intercepting: ['intercepted', 'pending'],
    intercepted: [],
    shipped: [],
  },
)

/** §5.4 退件单 */
export const returnOrderMachine = machine(
  'returnOrder',
  '退件单',
  [
    ['forecast', '预报'],
    ['received', '已收货'],
    ['counted', '已清点'],
    ['putaway', '已上架'],
    ['disposed', '已处置'],
  ],
  'forecast',
  ['disposed'],
  {
    forecast: ['received'],
    received: ['counted'],
    counted: ['putaway'],
    putaway: ['disposed'],
    disposed: [],
  },
)

/** §5.5 转运单 */
export const transshipmentMachine = machine(
  'transshipment',
  '转运单',
  [
    ['created', '已建单'],
    ['received', '已收货'],
    ['picked', '已拣货'],
    ['outbound', '已出库'],
    ['completed', '已转运'],
  ],
  'created',
  ['completed'],
  {
    created: ['received'],
    received: ['picked'],
    picked: ['outbound'],
    outbound: ['completed'],
    completed: [],
  },
)

/** §5.6 入库认领单（到期后仍保留可认领路径，复刻要求） */
export const claimOrderMachine = machine(
  'claimOrder',
  '入库认领单',
  [
    ['pending', '待认领'],
    ['claimed', '已认领'],
    ['expired', '已到期'],
  ],
  'pending',
  ['claimed'],
  {
    pending: ['claimed', 'expired'],
    expired: ['claimed'],
    claimed: [],
  },
)

/** §5.7 费用单 */
export const feeDocumentMachine = machine(
  'feeDocument',
  '费用单',
  [
    ['unbilled', '未计费'],
    ['billed', '已计费'],
    ['posted', '已出账'],
  ],
  'unbilled',
  ['posted'],
  {
    unbilled: ['billed'],
    billed: ['posted'],
    posted: [],
  },
)

/** §5.7 账单 */
export const billMachine = machine(
  'bill',
  '账单',
  [
    ['unreconciled', '未对账'],
    ['reconciling', '对账中'],
    ['reconciled', '已对账'],
    ['written_off', '已核销'],
    ['discarded', '已废弃'],
  ],
  'unreconciled',
  ['written_off', 'discarded'],
  {
    unreconciled: ['reconciling', 'discarded'],
    reconciling: ['reconciled', 'discarded'],
    reconciled: ['written_off'],
    written_off: [],
    discarded: [],
  },
)

/** §5.7 报价方案（到期自动转「已过期」为复刻修正口径） */
export const pricingPlanMachine = machine(
  'pricingPlan',
  '报价方案',
  [
    ['draft', '草稿'],
    ['pending_review', '待审核'],
    ['approved', '已审核'],
    ['expired', '已过期'],
  ],
  'draft',
  ['expired'],
  {
    draft: ['pending_review'],
    pending_review: ['approved', 'draft'],
    approved: ['expired'],
    expired: [],
  },
)

export const STATE_MACHINES: Record<string, StateMachine> = {
  inboundOrder: inboundOrderMachine,
  putawayOrder: putawayOrderMachine,
  outboundOms: outboundOmsMachine,
  outboundWms: outboundWmsMachine,
  returnOrder: returnOrderMachine,
  transshipment: transshipmentMachine,
  claimOrder: claimOrderMachine,
  feeDocument: feeDocumentMachine,
  bill: billMachine,
  pricingPlan: pricingPlanMachine,
}

export function getMachine(machineId: string): StateMachine {
  const m = STATE_MACHINES[machineId]
  if (!m) throw new Error(`未知状态机: ${machineId}`)
  return m
}

export function statusLabel(machineId: string, code: string): string {
  const def = getMachine(machineId).states.find((s) => s.code === code)
  if (!def) throw new Error(`状态机 ${machineId} 无此状态: ${code}`)
  return def.label
}

export function canTransition(machineId: string, from: string, to: string): boolean {
  return (getMachine(machineId).transitions[from] ?? []).includes(to)
}

export function nextStates(machineId: string, from: string): string[] {
  return [...(getMachine(machineId).transitions[from] ?? [])]
}

export function isTerminal(machineId: string, code: string): boolean {
  return getMachine(machineId).terminal.includes(code)
}
