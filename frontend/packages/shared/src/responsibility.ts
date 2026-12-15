/**
 * 员工责任面（P0011 员工停用客户绑定转交，契约 OMP v1.0.23）：责任模型 =
 * 员工-客户绑定（一客户至多一负责员工、一员工可绑多客户，单据责任随客户走；
 * 不设单据责任人字段、不设认领队列；未绑定为显式状态）。
 *
 * 本模块两部分：
 * ① 与契约 v1.0.23 新增 schema 逐字对齐的 DTO 形状（api.ts 端点函数消费）；
 * ② mock 本地同语义引擎：上级维护校验、兜底指定、客户绑定权限、停用预览
 *    （解析链/目标可达/唯一可见人三维/blockers·warnings·canDisable）、确认
 *    原子转交、紧急停用真空待办——判定口径与文案与后端
 *    EmployeeResponsibilityService（backend/README §72）逐项同源，mock 不得
 *    只演 happy path。real 模式判定真源恒为后端，本引擎只供 mock 供数与
 *    前端权限呈现门控（双保险，后端 403/409 原文仍为最终判定）。
 */
import { MOCK_CUSTOMERS, MOCK_EMPLOYEES, MOCK_WAREHOUSE_RECORDS } from './masterdata'

// ---------------------------------------------------------------------------
// DTO（契约 OMP v1.0.23 新增 schema 逐字对齐）
// ---------------------------------------------------------------------------

export interface ResponsibilityFallbackDto {
  employeeId: number | null
  account: string | null
  name: string | null
}

export interface CustomerResponsibleEmployeeDto {
  customerId: number
  customerCode: string
  customerName: string
  /** PENDING_ACTIVATION / ACTIVE / DISABLED */
  customerStatus: string
  /** null = 未绑定（显式状态） */
  employeeId: number | null
  employeeAccount: string | null
  employeeName: string | null
  warnings: string[]
}

export type DisableResolutionCode =
  | 'DIRECT_SUPERIOR'
  | 'NEAREST_ENABLED_ANCESTOR'
  | 'FALLBACK_ADMINISTRATOR'
  | 'MANUAL_ANCESTOR'
  | 'MANUAL_FALLBACK'

export interface EmployeeDisableTransferTargetDto {
  employeeId: number
  account: string
  name: string
  resolution: DisableResolutionCode
  explanation: string
}

export interface EmployeeDisableTransferCustomerDto {
  customerId: number
  customerCode: string
  customerName: string
  customerStatus: string
  inFlightDocumentCount: number
  reachable: boolean
  unreachableReasons: string[]
}

export type ResponsibilityDimensionCode = 'WMS_WAREHOUSE' | 'OMP_WAREHOUSE' | 'VISIBLE_CUSTOMER'

export interface EmployeeDisableInterceptionDto {
  dimension: ResponsibilityDimensionCode
  objectId: number
  objectCode: string | null
  objectName: string | null
  message: string
}

export interface EmployeeDisableBlockerDto {
  code: string
  message: string
  dimension: string | null
  objectId: number | null
}

export interface EmployeeDisablePreviewDto {
  employeeId: number
  account: string
  name: string
  status: string
  alreadyDisabled: boolean
  boundCustomerCount: number
  inFlightDocumentCount: number
  directSubordinateCount: number
  fallbackAdministrator: boolean
  fallbackAdministratorId: number | null
  transferTarget: EmployeeDisableTransferTargetDto | null
  transferCustomers: EmployeeDisableTransferCustomerDto[]
  interceptions: EmployeeDisableInterceptionDto[]
  blockers: EmployeeDisableBlockerDto[]
  warnings: string[]
  canDisable: boolean
}

export interface EmployeeDisableResultDto {
  employeeId: number
  status: string
  alreadyDisabled: boolean
  emergency: boolean
  transferBatchNo: string | null
  transferredCustomerCount: number
  inFlightDocumentCount: number
  transferTargetEmployeeId: number | null
  fallbackAdministratorId: number | null
  vacuumTodoCount: number
}

export interface ResponsibilityVacuumTodoDto {
  id: number
  employeeId: number
  employeeAccount: string | null
  customerId: number | null
  warehouseId: number | null
  dimension: ResponsibilityDimensionCode
  reason: string
  /** PENDING / RESOLVED */
  status: string
  resolvedBy: string | null
  resolvedAt: string | null
  createdAt: string
}

// ---------------------------------------------------------------------------
// 权限判定（与后端 covers 同口径：直命中或祖先勾选覆盖）
// ---------------------------------------------------------------------------

export interface ResponsibilityActor {
  account: string
  employeeId: number | null
  /** OMP 目录码集（real 为 /me 下发；mock 为种子员工目录码） */
  permissions: string[]
  /** 过渡期无令牌系统管理员（real 前端会话恒为令牌员工，通常 false） */
  systemAdmin?: boolean
}

export function responsibilityPermissionCovers(actor: ResponsibilityActor, code: string): boolean {
  if (actor.systemAdmin) return true
  const perms = actor.permissions ?? []
  if (perms.includes(code)) return true
  let prefix = code
  let dot = prefix.lastIndexOf('.')
  while (dot > 0) {
    prefix = prefix.substring(0, dot)
    if (perms.includes(prefix)) return true
    dot = prefix.lastIndexOf('.')
  }
  return false
}

/** 员工管理员（上级/兜底维护）：OMP-4.1.2 账号编辑 */
export function isEmployeeAdminActor(actor: ResponsibilityActor): boolean {
  return responsibilityPermissionCovers(actor, 'OMP-4.1.2')
}

/** 可停用：员工管理员或 OMP-4.1.7 禁用 */
export function canDisableEmployeeActor(actor: ResponsibilityActor): boolean {
  return isEmployeeAdminActor(actor) || responsibilityPermissionCovers(actor, 'OMP-4.1.7')
}

/** 可预览：可停用或 OMP-4.1.8 / OMP-4.1.3 */
export function canPreviewDisableActor(actor: ResponsibilityActor): boolean {
  return (
    canDisableEmployeeActor(actor) ||
    responsibilityPermissionCovers(actor, 'OMP-4.1.8') ||
    responsibilityPermissionCovers(actor, 'OMP-4.1.3')
  )
}

/** 客户绑定管理员：OMP-1.1.22 或 OMP-1.1.2 */
export function isCustomerBindingAdminActor(actor: ResponsibilityActor): boolean {
  return (
    responsibilityPermissionCovers(actor, 'OMP-1.1.22') ||
    responsibilityPermissionCovers(actor, 'OMP-1.1.2')
  )
}

/** 最高管理员（紧急停用）：系统管理员或同时具 OMP-4.1.2 + OMP-4.2.2 */
export function isHighestAdminActor(actor: ResponsibilityActor): boolean {
  return (
    actor.systemAdmin === true ||
    (responsibilityPermissionCovers(actor, 'OMP-4.1.2') &&
      responsibilityPermissionCovers(actor, 'OMP-4.2.2'))
  )
}

// ---------------------------------------------------------------------------
// mock 本地状态与引擎（与后端服务同语义）
// ---------------------------------------------------------------------------

export interface ResponsibilityEmployeeState {
  id: number
  account: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  roleId: number | null
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
  superiorEmployeeId: number | null
  /** mock 种子目录码（actor 判定用；real 不消费） */
  ompPermissions: string[]
}

export interface ResponsibilityCustomerState {
  id: number
  code: string
  name: string
  status: 'PENDING_ACTIVATION' | 'ACTIVE' | 'DISABLED'
  usableWarehouseIds: number[]
  deleted: boolean
}

export interface ResponsibilityWarehouseState {
  id: number
  code: string
  name: string
  enabled: boolean
}

export interface ResponsibilityInFlightReach {
  dimension: ResponsibilityDimensionCode
  warehouseId: number
  docType: string
}

export interface ResponsibilityInFlightState {
  customerId: number
  count: number
  reaches: ResponsibilityInFlightReach[]
}

export interface ResponsibilityChangeRecord {
  customerId: number
  fromEmployeeId: number | null
  toEmployeeId: number | null
  trigger: string
  transferBatchNo: string | null
  operatorAccount: string
}

export interface ResponsibilityState {
  employees: ResponsibilityEmployeeState[]
  customers: ResponsibilityCustomerState[]
  warehouses: ResponsibilityWarehouseState[]
  bindings: { customerId: number; employeeId: number }[]
  fallbackEmployeeId: number | null
  inFlight: ResponsibilityInFlightState[]
  todos: ResponsibilityVacuumTodoDto[]
  changes: ResponsibilityChangeRecord[]
  nextTodoId: number
  nextEmployeeId: number
  batchSeq: number
}

export interface ResponsibilityLocalResult<T> {
  ok: boolean
  code: string | null
  message: string
  value?: T
}

function localOk<T>(value: T): ResponsibilityLocalResult<T> {
  return { ok: true, code: null, message: 'ok', value }
}

function localFail<T>(code: string, message: string): ResponsibilityLocalResult<T> {
  return { ok: false, code, message }
}

/** mock 种子：员工/客户/仓 id 按种子序 1 起，上级链与绑定为演示落点（非回填推断） */
export function createMockResponsibilityState(): ResponsibilityState {
  const warehouseIdByCode = new Map(MOCK_WAREHOUSE_RECORDS.map((w, i) => [w.code, i + 1]))
  const customerIdByCode = new Map(MOCK_CUSTOMERS.map((c, i) => [c.code, i + 1]))
  const employeeIdByAccount = new Map(MOCK_EMPLOYEES.map((e, i) => [e.account, i + 1]))
  const superiorByAccount: Record<string, string | null> = {
    admin: null,
    'omp.ops': 'admin',
    musetestwms: 'admin',
    museteststaff: 'omp.ops',
  }
  const permissionsByAccount: Record<string, string[]> = {
    admin: ['OMP-4.1.2', 'OMP-4.2.2', 'OMP-4.1.7', 'OMP-1.1.22'],
    'omp.ops': ['OMP-1.1.2'],
    musetestwms: [],
    museteststaff: [],
  }
  const customerStatus = (s: string): ResponsibilityCustomerState['status'] =>
    s === '可用' ? 'ACTIVE' : s === '停用' ? 'DISABLED' : 'PENDING_ACTIVATION'
  return {
    employees: MOCK_EMPLOYEES.map((e, i) => ({
      id: i + 1,
      account: e.account,
      name: e.name,
      status: e.status === '启用' ? 'ENABLED' : 'DISABLED',
      roleId: null,
      wmsVisibleWarehouseIds: e.visibleWarehousesWms
        .map((c) => warehouseIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      ompVisibleWarehouseIds: e.visibleWarehousesOmp
        .map((c) => warehouseIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      visibleCustomerIds: e.visibleCustomers
        .map((c) => customerIdByCode.get(c))
        .filter((v): v is number => v !== undefined),
      superiorEmployeeId: superiorByAccount[e.account]
        ? (employeeIdByAccount.get(superiorByAccount[e.account] as string) ?? null)
        : null,
      ompPermissions: permissionsByAccount[e.account] ?? [],
    })),
    customers: MOCK_CUSTOMERS.map((c, i) => ({
      id: i + 1,
      code: c.code,
      name: c.name,
      status: customerStatus(c.status),
      usableWarehouseIds: c.usableWarehouses
        .map((code) => warehouseIdByCode.get(code))
        .filter((v): v is number => v !== undefined),
      deleted: false,
    })),
    warehouses: MOCK_WAREHOUSE_RECORDS.map((w, i) => ({
      id: i + 1,
      code: w.code,
      name: w.name,
      enabled: w.enabled,
    })),
    bindings: [
      {
        customerId: customerIdByCode.get('5PAE001') ?? 1,
        employeeId: employeeIdByAccount.get('omp.ops') ?? 2,
      },
      {
        customerId: customerIdByCode.get('5PAE002') ?? 2,
        employeeId: employeeIdByAccount.get('admin') ?? 1,
      },
    ],
    fallbackEmployeeId: employeeIdByAccount.get('admin') ?? 1,
    inFlight: [
      {
        customerId: customerIdByCode.get('5PAE001') ?? 1,
        count: 3,
        reaches: [
          {
            dimension: 'WMS_WAREHOUSE',
            warehouseId: warehouseIdByCode.get('MUSEZIYING') ?? 1,
            docType: '出库单',
          },
          {
            dimension: 'OMP_WAREHOUSE',
            warehouseId: warehouseIdByCode.get('MUSEZIYING') ?? 1,
            docType: '费用单',
          },
        ],
      },
      {
        customerId: customerIdByCode.get('5PAE002') ?? 2,
        count: 1,
        reaches: [
          {
            dimension: 'WMS_WAREHOUSE',
            warehouseId: warehouseIdByCode.get('MUSEEU01') ?? 3,
            docType: '入库单',
          },
        ],
      },
    ],
    todos: [],
    changes: [],
    nextTodoId: 1,
    nextEmployeeId: MOCK_EMPLOYEES.length + 1,
    batchSeq: 0,
  }
}

let mockState: ResponsibilityState | null = null

/** mock 跨页共享状态（员工页/客户页同源；会话内演进不丢） */
export function getMockResponsibilityState(): ResponsibilityState {
  if (mockState === null) mockState = createMockResponsibilityState()
  return mockState
}

/** 测试重置（页面组件测试隔离用） */
export function resetMockResponsibilityState(): ResponsibilityState {
  mockState = createMockResponsibilityState()
  return mockState
}

/** mock actor：按会话账号匹配种子员工目录码；无会话回落演示管理员 admin */
export function mockResponsibilityActor(
  state: ResponsibilityState,
  account: string | null | undefined,
): ResponsibilityActor {
  const employee =
    state.employees.find((e) => e.account === account) ??
    state.employees.find((e) => e.account === 'admin') ??
    state.employees[0]
  return {
    account: employee?.account ?? 'admin',
    employeeId: employee?.id ?? null,
    permissions: employee ? [...employee.ompPermissions] : [],
  }
}

// --- 基础助手 ---------------------------------------------------------------

function employeeById(
  state: ResponsibilityState,
  id: number,
): ResponsibilityEmployeeState | undefined {
  return state.employees.find((e) => e.id === id)
}

function canAccessCustomer(employee: ResponsibilityEmployeeState, customerId: number): boolean {
  return (
    employee.visibleCustomerIds.length === 0 || employee.visibleCustomerIds.includes(customerId)
  )
}

function canAccessWarehouse(
  employee: ResponsibilityEmployeeState,
  dimension: ResponsibilityDimensionCode,
  warehouseId: number,
): boolean {
  const scope =
    dimension === 'WMS_WAREHOUSE'
      ? employee.wmsVisibleWarehouseIds
      : employee.ompVisibleWarehouseIds
  return scope.length === 0 || scope.includes(warehouseId)
}

export interface ResponsibilityEmployeeView {
  id: number
  account: string
  name: string
  status: string
  roleId: number | null
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
  superiorEmployeeId: number | null
  superiorAccount: string | null
  superiorName: string | null
  boundCustomerCount: number
  directSubordinateCount: number
  fallbackAdministrator: boolean
}

export function responsibilityEmployeeView(
  state: ResponsibilityState,
  employee: ResponsibilityEmployeeState,
): ResponsibilityEmployeeView {
  const superior =
    employee.superiorEmployeeId === null
      ? undefined
      : employeeById(state, employee.superiorEmployeeId)
  return {
    id: employee.id,
    account: employee.account,
    name: employee.name,
    status: employee.status,
    roleId: employee.roleId,
    wmsVisibleWarehouseIds: [...employee.wmsVisibleWarehouseIds],
    ompVisibleWarehouseIds: [...employee.ompVisibleWarehouseIds],
    visibleCustomerIds: [...employee.visibleCustomerIds],
    superiorEmployeeId: employee.superiorEmployeeId,
    superiorAccount: superior?.account ?? null,
    superiorName: superior?.name ?? null,
    boundCustomerCount: state.bindings.filter((b) => b.employeeId === employee.id).length,
    directSubordinateCount: state.employees.filter((e) => e.superiorEmployeeId === employee.id)
      .length,
    fallbackAdministrator: state.fallbackEmployeeId === employee.id,
  }
}

// --- 上级 / 兜底 -------------------------------------------------------------

export function setSuperiorLocal(
  state: ResponsibilityState,
  employeeId: number,
  superiorEmployeeId: number | null,
  actor: ResponsibilityActor,
): ResponsibilityLocalResult<ResponsibilityEmployeeView> {
  if (!isEmployeeAdminActor(actor)) {
    return localFail('FORBIDDEN', '无员工管理权限，不可维护员工上级')
  }
  const employee = employeeById(state, employeeId)
  if (!employee) return localFail('NOT_FOUND', `员工不存在: ${employeeId}`)
  if (employee.superiorEmployeeId === superiorEmployeeId) {
    return localOk(responsibilityEmployeeView(state, employee))
  }
  if (superiorEmployeeId !== null) {
    if (superiorEmployeeId === employeeId) {
      return localFail('VALIDATION_FAILED', '员工不可将自己设为上级')
    }
    const superior = employeeById(state, superiorEmployeeId)
    if (!superior) return localFail('NOT_FOUND', `员工不存在: ${superiorEmployeeId}`)
    if (superior.status !== 'ENABLED') {
      return localFail('VALIDATION_FAILED', `上级员工已停用，不可指派: ${superior.account}`)
    }
    const seen = new Set<number>()
    let cursor: number | null = superior.superiorEmployeeId
    while (cursor !== null && !seen.has(cursor)) {
      seen.add(cursor)
      if (cursor === employeeId) {
        return localFail(
          'VALIDATION_FAILED',
          `不可将下属设为上级（上级关系成环）: ${superior.account}`,
        )
      }
      cursor = employeeById(state, cursor)?.superiorEmployeeId ?? null
    }
  }
  employee.superiorEmployeeId = superiorEmployeeId
  return localOk(responsibilityEmployeeView(state, employee))
}

function fallbackView(state: ResponsibilityState): ResponsibilityFallbackDto {
  const id = state.fallbackEmployeeId
  const employee = id === null ? undefined : employeeById(state, id)
  return {
    employeeId: id,
    account: employee?.account ?? null,
    name: employee?.name ?? null,
  }
}

export function getFallbackLocal(state: ResponsibilityState): ResponsibilityFallbackDto {
  return fallbackView(state)
}

export function setFallbackLocal(
  state: ResponsibilityState,
  employeeId: number,
  actor: ResponsibilityActor,
): ResponsibilityLocalResult<ResponsibilityFallbackDto> {
  if (!isEmployeeAdminActor(actor)) {
    return localFail('FORBIDDEN', '无员工管理权限，不可指定兜底责任管理员')
  }
  const target = employeeById(state, employeeId)
  if (!target) return localFail('NOT_FOUND', `员工不存在: ${employeeId}`)
  if (target.status !== 'ENABLED') {
    return localFail('VALIDATION_FAILED', `兜底责任管理员已停用，不可指派: ${target.account}`)
  }
  state.fallbackEmployeeId = employeeId
  return localOk(fallbackView(state))
}

// --- 客户绑定 ---------------------------------------------------------------

function usableWarehouseWarnings(
  state: ResponsibilityState,
  customer: ResponsibilityCustomerState,
  employee: ResponsibilityEmployeeState,
): string[] {
  if (employee.ompVisibleWarehouseIds.length === 0 || customer.usableWarehouseIds.length === 0) {
    return []
  }
  const missing = customer.usableWarehouseIds.filter(
    (id) => !employee.ompVisibleWarehouseIds.includes(id),
  )
  if (missing.length === 0) return []
  const names = missing
    .map((id) => state.warehouses.find((w) => w.id === id)?.code ?? `#${id}`)
    .join('、')
  return [`负责员工 OMP 数据范围看不见该客户可用仓: ${names}`]
}

function bindingView(
  state: ResponsibilityState,
  customer: ResponsibilityCustomerState,
): CustomerResponsibleEmployeeDto {
  const binding = state.bindings.find((b) => b.customerId === customer.id)
  const employee = binding ? employeeById(state, binding.employeeId) : undefined
  const warnings: string[] = []
  if (employee) {
    warnings.push(...usableWarehouseWarnings(state, customer, employee))
    if (employee.status !== 'ENABLED') warnings.push('负责员工已停用，请改绑启用员工')
  }
  return {
    customerId: customer.id,
    customerCode: customer.code,
    customerName: customer.name,
    customerStatus: customer.status,
    employeeId: binding?.employeeId ?? null,
    employeeAccount: employee?.account ?? null,
    employeeName: employee?.name ?? null,
    warnings,
  }
}

export interface BindingPageLocal {
  items: CustomerResponsibleEmployeeDto[]
  total: number
  page: number
  size: number
}

/**
 * 绑定清单分页（与后端 pageBindings 同语义，盘点 A7）：page 默认 0、
 * size 默认 50，非法分页参数同后端文案拒绝（不静默钳制）；total 为
 * 同筛选口径总数，越界页空 items、total 不变。
 */
export function listBindingsLocal(
  state: ResponsibilityState,
  filter: { employeeId?: number; unboundOnly?: boolean; page?: number; size?: number } = {},
): ResponsibilityLocalResult<BindingPageLocal> {
  if (filter.employeeId !== undefined && filter.unboundOnly) {
    return localFail('VALIDATION_FAILED', 'employeeId 与 unboundOnly 不可同时筛选')
  }
  const page = filter.page ?? 0
  const size = filter.size ?? 50
  if (page < 0 || size < 1 || size > 200) {
    return localFail(
      'VALIDATION_FAILED',
      `分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=${page}, size=${size}）`,
    )
  }
  const rows = state.customers
    .filter((c) => !c.deleted)
    .sort((a, b) => a.id - b.id)
    .filter((c) => {
      const binding = state.bindings.find((b) => b.customerId === c.id)
      if (filter.unboundOnly) return binding === undefined
      return filter.employeeId === undefined || binding?.employeeId === filter.employeeId
    })
    .map((c) => bindingView(state, c))
  return localOk({
    items: rows.slice(page * size, page * size + size),
    total: rows.length,
    page,
    size,
  })
}

export function setCustomerBindingLocal(
  state: ResponsibilityState,
  customerId: number,
  employeeId: number | null,
  actor: ResponsibilityActor,
): ResponsibilityLocalResult<CustomerResponsibleEmployeeDto> {
  const customer = state.customers.find((c) => c.id === customerId && !c.deleted)
  if (!customer) return localFail('NOT_FOUND', `客户不存在: ${customerId}`)
  const current = state.bindings.find((b) => b.customerId === customerId)
  const currentEmployeeId = current?.employeeId ?? null
  const admin = isCustomerBindingAdminActor(actor)
  let superiorOfCurrent = false
  if (currentEmployeeId !== null && actor.employeeId !== null) {
    const currentEmployee = employeeById(state, currentEmployeeId)
    superiorOfCurrent = currentEmployee?.superiorEmployeeId === actor.employeeId
  }
  if (employeeId === null && actor.employeeId !== null && actor.employeeId === currentEmployeeId) {
    return localFail('FORBIDDEN', '负责员工本人不可自解绑，请联系管理员或直属上级')
  }
  if (currentEmployeeId === employeeId) {
    if (!(admin || superiorOfCurrent || actor.employeeId === currentEmployeeId)) {
      return localFail('FORBIDDEN', '无客户负责员工维护权限')
    }
    return localOk(bindingView(state, customer))
  }
  if (!(admin || superiorOfCurrent)) {
    return localFail('FORBIDDEN', '无客户负责员工维护权限')
  }
  if (employeeId !== null) {
    const target = employeeById(state, employeeId)
    if (!target) return localFail('NOT_FOUND', `员工不存在: ${employeeId}`)
    if (target.status !== 'ENABLED') {
      return localFail('VALIDATION_FAILED', `负责员工已停用，不可指派: ${target.account}`)
    }
    if (!canAccessCustomer(target, customerId)) {
      return localFail(
        'VALIDATION_FAILED',
        `负责员工数据范围看不见该客户，不可绑定: ${target.account}`,
      )
    }
  }
  const trigger =
    current === undefined ? 'MANUAL_BIND' : employeeId === null ? 'MANUAL_UNBIND' : 'MANUAL_REBIND'
  if (current === undefined && employeeId !== null) {
    state.bindings.push({ customerId, employeeId })
  } else if (employeeId === null) {
    state.bindings = state.bindings.filter((b) => b.customerId !== customerId)
  } else if (current) {
    current.employeeId = employeeId
  }
  state.changes.push({
    customerId,
    fromEmployeeId: currentEmployeeId,
    toEmployeeId: employeeId,
    trigger,
    transferBatchNo: null,
    operatorAccount: actor.account,
  })
  return localOk(bindingView(state, customer))
}

// --- 停用预览计算（与后端 computePreview 同口径） ------------------------------

interface PreviewComputation {
  employee: ResponsibilityEmployeeState
  bindings: { customerId: number; employeeId: number }[]
  target: ResponsibilityEmployeeState | null
  resolution: DisableResolutionCode | null
  explanation: string | null
  currentFallbackId: number | null
  effectiveFallbackId: number | null
  transferCustomers: EmployeeDisableTransferCustomerDto[]
  interceptions: EmployeeDisableInterceptionDto[]
  blockers: EmployeeDisableBlockerDto[]
  warnings: string[]
  directSubordinateCount: number
  inFlightTotal: number
}

function computePreview(
  state: ResponsibilityState,
  employeeId: number,
  transferTargetEmployeeId?: number | null,
  fallbackAdministratorId?: number | null,
): ResponsibilityLocalResult<PreviewComputation> {
  const employee = employeeById(state, employeeId)
  if (!employee) return localFail('NOT_FOUND', `员工不存在: ${employeeId}`)
  const bindings = state.bindings
    .filter((b) => b.employeeId === employeeId)
    .sort((a, b) => a.customerId - b.customerId)
  const warnings: string[] = []
  const blockers: EmployeeDisableBlockerDto[] = []

  const currentFallbackId = state.fallbackEmployeeId
  let effectiveFallbackId = currentFallbackId
  if (fallbackAdministratorId !== undefined && fallbackAdministratorId !== null) {
    if (fallbackAdministratorId === employeeId) {
      return localFail('VALIDATION_FAILED', '兜底责任管理员不可指定为被停用员工本人')
    }
    const fb = employeeById(state, fallbackAdministratorId)
    if (!fb) return localFail('NOT_FOUND', `员工不存在: ${fallbackAdministratorId}`)
    if (fb.status !== 'ENABLED') {
      return localFail('VALIDATION_FAILED', `兜底责任管理员已停用，不可指派: ${fb.account}`)
    }
    effectiveFallbackId = fallbackAdministratorId
  }
  let effectiveFallback =
    effectiveFallbackId === null ? undefined : employeeById(state, effectiveFallbackId)
  if (
    effectiveFallback &&
    (effectiveFallback.status !== 'ENABLED' || effectiveFallback.id === employeeId)
  ) {
    warnings.push('当前兜底责任管理员不可用（已停用或为被停用员工本人），请重新指定')
    effectiveFallback = undefined
    effectiveFallbackId = null
  }

  const ancestors: ResponsibilityEmployeeState[] = []
  const seen = new Set<number>([employeeId])
  let cursor: number | null = employee.superiorEmployeeId
  while (cursor !== null && !seen.has(cursor)) {
    seen.add(cursor)
    const ancestor = employeeById(state, cursor)
    if (!ancestor) {
      warnings.push(`上级链存在缺失员工 id=${cursor}，解析跳过`)
      break
    }
    ancestors.push(ancestor)
    cursor = ancestor.superiorEmployeeId
  }
  if (ancestors.length > 0 && ancestors[0].status !== 'ENABLED') {
    warnings.push(`直接上级 ${ancestors[0].account} 已停用，转交目标沿上级链上溯`)
  }

  let target: ResponsibilityEmployeeState | null = null
  let resolution: DisableResolutionCode | null = null
  let explanation: string | null = null
  if (transferTargetEmployeeId !== undefined && transferTargetEmployeeId !== null) {
    const picked = employeeById(state, transferTargetEmployeeId)
    if (!picked) return localFail('NOT_FOUND', `员工不存在: ${transferTargetEmployeeId}`)
    if (picked.status !== 'ENABLED') {
      return localFail('VALIDATION_FAILED', `转交目标已停用，不可指派: ${picked.account}`)
    }
    if (transferTargetEmployeeId === employeeId) {
      return localFail('VALIDATION_FAILED', '转交目标不可为被停用员工本人')
    }
    const isAncestor = ancestors.some((a) => a.id === transferTargetEmployeeId)
    const isFallback = transferTargetEmployeeId === effectiveFallbackId
    if (!isAncestor && !isFallback) {
      return localFail('VALIDATION_FAILED', '转交目标只能改选启用祖先或兜底责任管理员')
    }
    target = picked
    resolution = isAncestor ? 'MANUAL_ANCESTOR' : 'MANUAL_FALLBACK'
    explanation = isAncestor
      ? `人工改选启用祖先 ${target.account}`
      : `人工改选兜底责任管理员 ${target.account}`
  } else {
    const firstEnabledAncestor = ancestors.find((a) => a.status === 'ENABLED')
    if (firstEnabledAncestor) {
      target = firstEnabledAncestor
      const direct = ancestors[0]?.id === target.id
      resolution = direct ? 'DIRECT_SUPERIOR' : 'NEAREST_ENABLED_ANCESTOR'
      explanation = direct
        ? `直接上级 ${target.account}`
        : `直接上级不可用，最近启用祖先 ${target.account}`
    } else if (effectiveFallback) {
      target = effectiveFallback
      resolution = 'FALLBACK_ADMINISTRATOR'
      explanation = `无启用上级，兜底责任管理员 ${target.account}`
    }
  }

  const transferCustomers: EmployeeDisableTransferCustomerDto[] = []
  let inFlightTotal = 0
  for (const binding of bindings) {
    const customer = state.customers.find((c) => c.id === binding.customerId)
    const flight = state.inFlight.find((f) => f.customerId === binding.customerId)
    const count = flight?.count ?? 0
    inFlightTotal += count
    const reasons: string[] = []
    if (target === null) {
      reasons.push('无转交目标（无启用上级且未指定兜底责任管理员）')
    } else {
      if (!canAccessCustomer(target, binding.customerId)) {
        reasons.push(`转交目标 ${target.account} 可见客户范围看不见该客户`)
      }
      for (const reach of flight?.reaches ?? []) {
        if (!canAccessWarehouse(target, reach.dimension, reach.warehouseId)) {
          const warehouse = state.warehouses.find((w) => w.id === reach.warehouseId)
          reasons.push(
            `转交目标 ${target.account} 的 ${reach.dimension} 范围看不见在途单据（${reach.docType}）所在仓 ${warehouse?.code ?? `#${reach.warehouseId}`}`,
          )
        }
      }
    }
    transferCustomers.push({
      customerId: binding.customerId,
      customerCode: customer?.code ?? `#${binding.customerId}`,
      customerName: customer?.name ?? `客户#${binding.customerId}`,
      customerStatus: customer?.status ?? 'UNKNOWN',
      inFlightDocumentCount: count,
      reachable: reasons.length === 0,
      unreachableReasons: reasons,
    })
    if (target && customer) {
      warnings.push(
        ...usableWarehouseWarnings(state, customer, target).map(
          (w) => `客户 ${customer.code}：${w}`,
        ),
      )
    }
  }
  if (target && target.roleId !== null) {
    const hasCustomerMenu = target.ompPermissions.some(
      (p) => p === 'OMP-1' || p === 'OMP-1.1' || p.startsWith('OMP-1.1.'),
    )
    if (!hasCustomerMenu) {
      warnings.push(
        `转交目标 ${target.account} 角色无客户列表菜单权限（数据范围口径不拦，菜单面需另行确认）`,
      )
    }
  }

  const otherEnabled = state.employees.filter((e) => e.status === 'ENABLED' && e.id !== employeeId)
  const selfEnabled = employee.status === 'ENABLED'
  const interceptions: EmployeeDisableInterceptionDto[] = []
  if (selfEnabled) {
    for (const warehouse of state.warehouses.filter((w) => w.enabled).sort((a, b) => a.id - b.id)) {
      if (
        canAccessWarehouse(employee, 'WMS_WAREHOUSE', warehouse.id) &&
        !otherEnabled.some((e) => canAccessWarehouse(e, 'WMS_WAREHOUSE', warehouse.id))
      ) {
        interceptions.push({
          dimension: 'WMS_WAREHOUSE',
          objectId: warehouse.id,
          objectCode: warehouse.code,
          objectName: warehouse.name,
          message: `仓库 ${warehouse.code}（${warehouse.name}）WMS 维仅 ${employee.account} 可见，请先扩 WMS 数据范围给接替人`,
        })
      }
      if (
        canAccessWarehouse(employee, 'OMP_WAREHOUSE', warehouse.id) &&
        !otherEnabled.some((e) => canAccessWarehouse(e, 'OMP_WAREHOUSE', warehouse.id))
      ) {
        interceptions.push({
          dimension: 'OMP_WAREHOUSE',
          objectId: warehouse.id,
          objectCode: warehouse.code,
          objectName: warehouse.name,
          message: `仓库 ${warehouse.code}（${warehouse.name}）OMP 维仅 ${employee.account} 可见，请先扩 OMP 数据范围给接替人`,
        })
      }
    }
    for (const customer of state.customers
      .filter((c) => !c.deleted && c.status !== 'DISABLED')
      .sort((a, b) => a.id - b.id)) {
      if (
        canAccessCustomer(employee, customer.id) &&
        !otherEnabled.some((e) => canAccessCustomer(e, customer.id))
      ) {
        // 客户维命中随绑定转交解除不拦截（P0011 §六.2）：转交目标计入
        // otherEnabled，目标可达时本判定不命中；原 clearedInterceptions
        // 恒空（QA 第 47 轮 S3），契约 OMP v1.0.29 移除，结果口径不变。
        interceptions.push({
          dimension: 'VISIBLE_CUSTOMER',
          objectId: customer.id,
          objectCode: customer.code,
          objectName: customer.name,
          message: `客户 ${customer.code}（${customer.name}）仅 ${employee.account} 可见，请先扩可见客户范围给接替人`,
        })
      }
    }
  }

  const directSubordinateCount = state.employees.filter(
    (e) => e.superiorEmployeeId === employeeId,
  ).length
  if (directSubordinateCount > 0) {
    warnings.push(
      `名下有 ${directSubordinateCount} 名直属下属，停用不自动改派其上级关系，请另行维护`,
    )
  }

  if (!selfEnabled) {
    blockers.push({
      code: 'ALREADY_DISABLED',
      message: '员工已停用，重复停用为幂等无操作',
      dimension: null,
      objectId: employeeId,
    })
  }
  if (bindings.length > 0 && target === null) {
    if (effectiveFallbackId === null) {
      blockers.push({
        code: 'FALLBACK_NOT_DESIGNATED',
        message: '无启用上级且未指定兜底责任管理员，请先指定兜底后再停用',
        dimension: null,
        objectId: null,
      })
    } else {
      blockers.push({
        code: 'NO_TRANSFER_TARGET',
        message: '无可用转交目标',
        dimension: null,
        objectId: null,
      })
    }
  }
  if (
    employeeId === currentFallbackId &&
    (fallbackAdministratorId === undefined || fallbackAdministratorId === null)
  ) {
    blockers.push({
      code: 'FALLBACK_SUCCESSOR_REQUIRED',
      message: '该员工为兜底责任管理员，停用前须先指定继任兜底管理员',
      dimension: null,
      objectId: employeeId,
    })
  }
  for (const customer of transferCustomers) {
    if (!customer.reachable && target !== null) {
      blockers.push({
        code: 'TRANSFER_TARGET_UNREACHABLE',
        message: `客户 ${customer.customerCode} 转交目标不可达：${customer.unreachableReasons.join('；')}`,
        dimension: null,
        objectId: customer.customerId,
      })
    }
  }
  for (const interception of interceptions) {
    const code =
      interception.dimension === 'WMS_WAREHOUSE'
        ? 'SOLE_VISIBLE_WMS_WAREHOUSE'
        : interception.dimension === 'OMP_WAREHOUSE'
          ? 'SOLE_VISIBLE_OMP_WAREHOUSE'
          : 'SOLE_VISIBLE_CUSTOMER'
    blockers.push({
      code,
      message: interception.message,
      dimension: interception.dimension,
      objectId: interception.objectId,
    })
  }

  return localOk({
    employee,
    bindings,
    target,
    resolution,
    explanation,
    currentFallbackId,
    effectiveFallbackId,
    transferCustomers,
    interceptions,
    blockers,
    warnings,
    directSubordinateCount,
    inFlightTotal,
  })
}

export function previewDisableLocal(
  state: ResponsibilityState,
  employeeId: number,
  actor: ResponsibilityActor,
  options: {
    transferTargetEmployeeId?: number | null
    fallbackAdministratorId?: number | null
  } = {},
): ResponsibilityLocalResult<EmployeeDisablePreviewDto> {
  if (!canPreviewDisableActor(actor)) {
    return localFail('FORBIDDEN', '无员工停用预览权限')
  }
  const computed = computePreview(
    state,
    employeeId,
    options.transferTargetEmployeeId,
    options.fallbackAdministratorId,
  )
  if (!computed.ok || !computed.value) {
    return localFail(computed.code ?? 'VALIDATION_FAILED', computed.message)
  }
  const data = computed.value
  const alreadyDisabled = data.employee.status === 'DISABLED'
  return localOk({
    employeeId: data.employee.id,
    account: data.employee.account,
    name: data.employee.name,
    status: data.employee.status,
    alreadyDisabled,
    boundCustomerCount: data.bindings.length,
    inFlightDocumentCount: data.inFlightTotal,
    directSubordinateCount: data.directSubordinateCount,
    fallbackAdministrator: data.employee.id === data.currentFallbackId,
    fallbackAdministratorId: data.effectiveFallbackId,
    transferTarget:
      data.target && data.resolution && data.explanation
        ? {
            employeeId: data.target.id,
            account: data.target.account,
            name: data.target.name,
            resolution: data.resolution,
            explanation: data.explanation,
          }
        : null,
    transferCustomers: data.transferCustomers,
    interceptions: data.interceptions,
    blockers: data.blockers,
    warnings: data.warnings,
    canDisable: !alreadyDisabled && data.blockers.length === 0,
  })
}

function executeDisableLocal(
  state: ResponsibilityState,
  data: PreviewComputation,
  fallbackAdministratorId: number | null | undefined,
  actor: ResponsibilityActor,
  emergency: boolean,
): EmployeeDisableResultDto {
  if (
    fallbackAdministratorId !== undefined &&
    fallbackAdministratorId !== null &&
    fallbackAdministratorId !== data.currentFallbackId
  ) {
    state.fallbackEmployeeId = fallbackAdministratorId
  }
  state.batchSeq += 1
  const batchNo =
    data.bindings.length === 0
      ? null
      : `EMP-DISABLE-${data.employee.id}-MOCK${String(state.batchSeq).padStart(4, '0')}`
  for (const binding of data.bindings) {
    const from = binding.employeeId
    if (data.target) binding.employeeId = data.target.id
    state.changes.push({
      customerId: binding.customerId,
      fromEmployeeId: from,
      toEmployeeId: data.target?.id ?? null,
      trigger: emergency ? 'EMERGENCY_DISABLE_TRANSFER' : 'DISABLE_TRANSFER',
      transferBatchNo: batchNo,
      operatorAccount: actor.account,
    })
  }
  let vacuumTodoCount = 0
  if (emergency) {
    vacuumTodoCount = createVacuumTodosLocal(state, data, actor)
  }
  data.employee.status = 'DISABLED'
  return {
    employeeId: data.employee.id,
    status: data.employee.status,
    alreadyDisabled: false,
    emergency,
    transferBatchNo: batchNo,
    transferredCustomerCount: data.bindings.length,
    inFlightDocumentCount: data.inFlightTotal,
    transferTargetEmployeeId: data.target?.id ?? null,
    fallbackAdministratorId: data.effectiveFallbackId,
    vacuumTodoCount,
  }
}

function createVacuumTodosLocal(
  state: ResponsibilityState,
  data: PreviewComputation,
  actor: ResponsibilityActor,
): number {
  const owner = data.target?.id ?? data.effectiveFallbackId ?? actor.employeeId
  if (owner === null) return 0
  const todos = new Map<string, ResponsibilityVacuumTodoDto>()
  const add = (
    customerId: number | null,
    warehouseId: number | null,
    dimension: ResponsibilityDimensionCode,
    reason: string,
  ) => {
    const key = `${dimension}|${customerId}|${warehouseId}`
    if (!todos.has(key)) {
      todos.set(key, {
        id: state.nextTodoId++,
        employeeId: owner,
        employeeAccount: employeeById(state, owner)?.account ?? null,
        customerId,
        warehouseId,
        dimension,
        reason,
        status: 'PENDING',
        resolvedBy: null,
        resolvedAt: null,
        createdAt: new Date().toISOString(),
      })
    }
  }
  for (const interception of data.interceptions) {
    const customerDim = interception.dimension === 'VISIBLE_CUSTOMER'
    add(
      customerDim ? interception.objectId : null,
      customerDim ? null : interception.objectId,
      interception.dimension,
      `紧急停用 ${data.employee.account} 后数据范围真空：${interception.message}`,
    )
  }
  if (data.target) {
    for (const customer of data.transferCustomers) {
      if (customer.reachable) continue
      if (!canAccessCustomer(data.target, customer.customerId)) {
        add(
          customer.customerId,
          null,
          'VISIBLE_CUSTOMER',
          `紧急停用转交后目标 ${data.target.account} 数据范围看不见绑定客户 ${customer.customerCode}，请扩可见客户范围`,
        )
      }
      const flight = state.inFlight.find((f) => f.customerId === customer.customerId)
      for (const reach of flight?.reaches ?? []) {
        if (!canAccessWarehouse(data.target, reach.dimension, reach.warehouseId)) {
          add(
            customer.customerId,
            reach.warehouseId,
            reach.dimension,
            `紧急停用转交后目标 ${data.target.account} 的 ${reach.dimension} 数据范围看不见客户 ${customer.customerCode} 在途单据（${reach.docType}）所在仓，请扩数据范围`,
          )
        }
      }
    }
  }
  state.todos.push(...todos.values())
  return todos.size
}

export function disableEmployeeLocal(
  state: ResponsibilityState,
  employeeId: number,
  actor: ResponsibilityActor,
  options: {
    transferTargetEmployeeId?: number | null
    fallbackAdministratorId?: number | null
  } = {},
): ResponsibilityLocalResult<EmployeeDisableResultDto> {
  if (!canDisableEmployeeActor(actor)) {
    return localFail('FORBIDDEN', '无员工禁用权限')
  }
  const computed = computePreview(
    state,
    employeeId,
    options.transferTargetEmployeeId,
    options.fallbackAdministratorId,
  )
  if (!computed.ok || !computed.value) {
    return localFail(computed.code ?? 'VALIDATION_FAILED', computed.message)
  }
  const data = computed.value
  if (data.employee.status === 'DISABLED') {
    return localOk({
      employeeId,
      status: data.employee.status,
      alreadyDisabled: true,
      emergency: false,
      transferBatchNo: null,
      transferredCustomerCount: 0,
      inFlightDocumentCount: data.inFlightTotal,
      transferTargetEmployeeId: null,
      fallbackAdministratorId: data.currentFallbackId,
      vacuumTodoCount: 0,
    })
  }
  if (data.blockers.length > 0) {
    return localFail(
      'EMPLOYEE_DISABLE_BLOCKED',
      `员工停用被拦截：${data.blockers.map((b) => b.message).join('；')}`,
    )
  }
  return localOk(executeDisableLocal(state, data, options.fallbackAdministratorId, actor, false))
}

export function emergencyDisableLocal(
  state: ResponsibilityState,
  employeeId: number,
  reason: string,
  actor: ResponsibilityActor,
  options: {
    transferTargetEmployeeId?: number | null
    fallbackAdministratorId?: number | null
  } = {},
): ResponsibilityLocalResult<EmployeeDisableResultDto> {
  if (!isHighestAdminActor(actor)) {
    return localFail('FORBIDDEN', '紧急停用仅最高管理员可执行')
  }
  if (!reason || reason.trim() === '') {
    return localFail('VALIDATION_FAILED', '紧急停用原因不能为空')
  }
  const computed = computePreview(
    state,
    employeeId,
    options.transferTargetEmployeeId,
    options.fallbackAdministratorId,
  )
  if (!computed.ok || !computed.value) {
    return localFail(computed.code ?? 'VALIDATION_FAILED', computed.message)
  }
  const data = computed.value
  if (data.employee.status === 'DISABLED') {
    return localOk({
      employeeId,
      status: data.employee.status,
      alreadyDisabled: true,
      emergency: true,
      transferBatchNo: null,
      transferredCustomerCount: 0,
      inFlightDocumentCount: data.inFlightTotal,
      transferTargetEmployeeId: null,
      fallbackAdministratorId: data.currentFallbackId,
      vacuumTodoCount: 0,
    })
  }
  const fallbackSelf = employeeId === data.currentFallbackId
  if (
    (data.bindings.length > 0 && data.target === null) ||
    (fallbackSelf &&
      (options.fallbackAdministratorId === undefined || options.fallbackAdministratorId === null))
  ) {
    return localFail(
      'EMPLOYEE_DISABLE_BLOCKED',
      '紧急停用仍须转交绑定客户：请同请求指定兜底责任管理员/继任后重试',
    )
  }
  const todoOwner = data.target?.id ?? data.effectiveFallbackId ?? actor.employeeId
  const needsTodo =
    data.interceptions.length > 0 || data.transferCustomers.some((c) => !c.reachable)
  if (needsTodo && todoOwner === null) {
    return localFail(
      'EMPLOYEE_DISABLE_BLOCKED',
      '紧急停用将产生数据范围真空待办：请同请求指定兜底责任管理员承接待办',
    )
  }
  return localOk(executeDisableLocal(state, data, options.fallbackAdministratorId, actor, true))
}

/** 重新启用不拉回已转交客户（P0011）；幂等 */
export function enableEmployeeLocal(
  state: ResponsibilityState,
  employeeId: number,
  actor: ResponsibilityActor,
): ResponsibilityLocalResult<ResponsibilityEmployeeView> {
  if (!isEmployeeAdminActor(actor) && !responsibilityPermissionCovers(actor, 'OMP-4.1.6')) {
    return localFail('FORBIDDEN', '无员工启用权限')
  }
  const employee = employeeById(state, employeeId)
  if (!employee) return localFail('NOT_FOUND', `员工不存在: ${employeeId}`)
  employee.status = 'ENABLED'
  return localOk(responsibilityEmployeeView(state, employee))
}

// --- 真空待办队列 -------------------------------------------------------------

export function listVacuumTodosLocal(
  state: ResponsibilityState,
  actor: ResponsibilityActor,
  filter: { status?: string; employeeId?: number } = {},
): ResponsibilityLocalResult<ResponsibilityVacuumTodoDto[]> {
  if (filter.status && filter.status !== 'PENDING' && filter.status !== 'RESOLVED') {
    return localFail('VALIDATION_FAILED', `待办状态非法: ${filter.status}（PENDING/RESOLVED）`)
  }
  let scopeEmployeeId = filter.employeeId
  if (!actor.systemAdmin && !isEmployeeAdminActor(actor)) {
    if (filter.employeeId !== undefined && filter.employeeId !== actor.employeeId) {
      return localFail('FORBIDDEN', '只能查看自己名下的数据范围真空待办')
    }
    scopeEmployeeId = actor.employeeId ?? undefined
  }
  const rows = state.todos
    .filter((t) => scopeEmployeeId === undefined || t.employeeId === scopeEmployeeId)
    .filter((t) => !filter.status || t.status === filter.status)
    .sort((a, b) => b.id - a.id)
    .map((t) => ({
      ...t,
      employeeAccount: employeeById(state, t.employeeId)?.account ?? t.employeeAccount,
    }))
  return localOk(rows)
}

export function resolveVacuumTodoLocal(
  state: ResponsibilityState,
  todoId: number,
  actor: ResponsibilityActor,
): ResponsibilityLocalResult<ResponsibilityVacuumTodoDto> {
  const todo = state.todos.find((t) => t.id === todoId)
  if (!todo) return localFail('NOT_FOUND', `真空待办不存在: ${todoId}`)
  if (!(actor.systemAdmin || isEmployeeAdminActor(actor) || todo.employeeId === actor.employeeId)) {
    return localFail('FORBIDDEN', '只能出清自己名下的数据范围真空待办')
  }
  if (todo.status !== 'RESOLVED') {
    todo.status = 'RESOLVED'
    todo.resolvedBy = actor.account
    todo.resolvedAt = new Date().toISOString()
  }
  return localOk({
    ...todo,
    employeeAccount: employeeById(state, todo.employeeId)?.account ?? todo.employeeAccount,
  })
}
