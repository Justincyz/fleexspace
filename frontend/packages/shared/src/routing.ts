/**
 * 多仓选仓模型与 mock 引擎（决策 D0018 / 规格 §5.9，契约 OMP v1.0.40，
 * backend/README §97）：按客户选仓配置（策略开关/比较承运商/仓库优先级）
 * 与承运商 zone 表（仓 × 承运商 × 收件邮编段 → zone）。第一阶段只做
 * 美国订单选仓；zone 表数据运营按承运商官方表维护导入，不臆造。
 * real 走 api.ts 选仓端点；mock 本地状态同语义同校验（优先级不重复、
 * 邮编段起止、zone 正整数、整表导入全行校验后替换）。
 */

export interface WarehouseRoutingConfig {
  customerId: number
  enabled: boolean
  carrierCode: string
  priorityWarehouseIds: number[]
}

export interface WarehouseRoutingConfigInput {
  enabled: boolean
  carrierCode: string
  priorityWarehouseIds: number[]
}

export interface CarrierZoneRule {
  id: number
  warehouseId: number
  carrierCode: string
  zipFrom: string
  zipTo: string
  zone: number
}

export interface CarrierZoneInput {
  warehouseId: number
  carrierCode: string
  zipFrom: string
  zipTo: string
  zone: number
}

export interface CarrierZoneRow {
  zipFrom: string
  zipTo: string
  zone: number
}

/** 选仓比较承运商常用项（配置可填任意承运商编码，此为快捷选项） */
export const ROUTING_CARRIER_OPTIONS = ['USPS', 'UPS', 'FedEx', 'DHL'] as const

// ---------------------------------------------------------------------------
// mock 引擎（种子：客户 1 已启用 UPS 选仓 + 两仓 zone 段）
// ---------------------------------------------------------------------------

interface RoutingMockState {
  configs: WarehouseRoutingConfig[]
  zones: CarrierZoneRule[]
  nextId: number
}

function seedState(): RoutingMockState {
  return {
    configs: [{ customerId: 1, enabled: true, carrierCode: 'UPS', priorityWarehouseIds: [1, 2] }],
    zones: [
      { id: 1, warehouseId: 1, carrierCode: 'UPS', zipFrom: '90000', zipTo: '96199', zone: 5 },
      { id: 2, warehouseId: 2, carrierCode: 'UPS', zipFrom: '90000', zipTo: '96199', zone: 2 },
      { id: 3, warehouseId: 1, carrierCode: 'UPS', zipFrom: '10000', zipTo: '19999', zone: 8 },
      { id: 4, warehouseId: 2, carrierCode: 'UPS', zipFrom: '10000', zipTo: '19999', zone: 7 },
    ],
    nextId: 100,
  }
}

let mockState = seedState()

export function resetWarehouseRoutingMockState(): void {
  mockState = seedState()
}

export function getWarehouseRoutingConfigLocal(customerId: number): WarehouseRoutingConfig | null {
  const found = mockState.configs.find((c) => c.customerId === customerId)
  return found ? { ...found, priorityWarehouseIds: [...found.priorityWarehouseIds] } : null
}

export function saveWarehouseRoutingConfigLocal(
  customerId: number,
  input: WarehouseRoutingConfigInput,
): WarehouseRoutingConfig {
  if (!input.carrierCode?.trim()) throw new Error('比较承运商不能为空')
  const ids = input.priorityWarehouseIds ?? []
  if (new Set(ids).size !== ids.length) throw new Error('仓库优先级不可重复')
  const config: WarehouseRoutingConfig = {
    customerId,
    enabled: input.enabled,
    carrierCode: input.carrierCode.trim(),
    priorityWarehouseIds: [...ids],
  }
  const index = mockState.configs.findIndex((c) => c.customerId === customerId)
  if (index >= 0) mockState.configs.splice(index, 1, config)
  else mockState.configs = [...mockState.configs, config]
  return { ...config, priorityWarehouseIds: [...config.priorityWarehouseIds] }
}

function validateZoneRow(row: CarrierZoneRow): void {
  if (!row.zipFrom?.trim() || !row.zipTo?.trim()) throw new Error('邮编段起止不能为空')
  if (row.zipFrom.trim() > row.zipTo.trim()) {
    throw new Error(`邮编段起止不合法：${row.zipFrom} > ${row.zipTo}`)
  }
  if (!Number.isInteger(row.zone) || row.zone <= 0) throw new Error('zone 须为正整数')
}

export function listCarrierZonesLocal(warehouseId: number, carrierCode: string): CarrierZoneRule[] {
  return mockState.zones
    .filter((z) => z.warehouseId === warehouseId && z.carrierCode === carrierCode)
    .map((z) => ({ ...z }))
}

export function upsertCarrierZoneLocal(input: CarrierZoneInput): CarrierZoneRule {
  if (!input.warehouseId || !input.carrierCode?.trim()) {
    throw new Error('仓库与承运商不能为空')
  }
  validateZoneRow(input)
  const carrier = input.carrierCode.trim()
  const existing = mockState.zones.find(
    (z) =>
      z.warehouseId === input.warehouseId &&
      z.carrierCode === carrier &&
      z.zipFrom === input.zipFrom.trim() &&
      z.zipTo === input.zipTo.trim(),
  )
  if (existing) {
    existing.zone = input.zone
    return { ...existing }
  }
  const rule: CarrierZoneRule = {
    id: mockState.nextId++,
    warehouseId: input.warehouseId,
    carrierCode: carrier,
    zipFrom: input.zipFrom.trim(),
    zipTo: input.zipTo.trim(),
    zone: input.zone,
  }
  mockState.zones = [...mockState.zones, rule]
  return { ...rule }
}

/** 整表导入：同仓同承运商替换，全行先校验后落库（失败不替换既有表） */
export function importCarrierZonesLocal(
  warehouseId: number,
  carrierCode: string,
  rows: CarrierZoneRow[],
): number {
  if (!warehouseId || !carrierCode?.trim()) throw new Error('仓库与承运商不能为空')
  rows.forEach(validateZoneRow)
  const carrier = carrierCode.trim()
  mockState.zones = [
    ...mockState.zones.filter((z) => !(z.warehouseId === warehouseId && z.carrierCode === carrier)),
    ...rows.map((row) => ({
      id: mockState.nextId++,
      warehouseId,
      carrierCode: carrier,
      zipFrom: row.zipFrom.trim(),
      zipTo: row.zipTo.trim(),
      zone: row.zone,
    })),
  ]
  return rows.length
}
