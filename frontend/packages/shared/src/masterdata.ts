/**
 * 主数据 Mock 数据层 —— 第 1 波（主数据 9 页）的数据契约与演示数据。
 * 后端主数据接口（WP-02）就绪后，本层函数签名即接口契约，页面层不感知替换。
 *
 * 口径来源：
 * - 实体字段：规格 §4.1（组织与主数据）/ §4.2（产品）；★ = 创建后不可改
 * - 仓库/库区/库位/客户/产品演示数据：领星实测保留的 MUSETEST 测试对象
 *   （自营仓 MUSEZIYING、库区 MUSEAQ01/02、库位 MUSEKW01/02、客户 5PAE001~003、SKU01 等）
 * - 员工数据范围三维：规格 §8.2（WMS 可见仓 / OMP 可见仓 / 可见客户，复核 F10）
 * - OMS 子账号下单随角色走：规格 §8.2（复核 F13 定案 A，用户 2026-12-06 定）
 * - 凭证不回显明文：规格 §4.5 铁律（API Secret 页面只给脱敏值）
 */

import type { MenuNode } from './permissions'
import { volumetricWeightKg } from './units'

// ---------------------------------------------------------------------------
// 仓库 / 库区 / 库位（规格 §4.1）
// ---------------------------------------------------------------------------

export interface WarehouseRecord {
  /** ★ 创建后不可改 */
  code: string
  name: string
  type: '自营仓' | '代理仓'
  /** ★ 结算币种，创建后不可改 */
  currency: string
  timeZone: string
  address: string
  enabled: boolean
}

export interface ZoneRecord {
  id: string
  warehouseCode: string
  code: string
  name: string
  type: '正品区' | '次品区'
  enabled: boolean
  /** 系统对象（Virtual_Zone），不可删 */
  system?: boolean
}

export interface LocationRecord {
  id: string
  warehouseCode: string
  zoneCode: string
  code: string
  enabled: boolean
  /** 系统虚拟库位（异常/暂存），不可删、不可被业务误选（TC-WP02-009） */
  system?: boolean
}

export const MOCK_WAREHOUSE_RECORDS: WarehouseRecord[] = [
  {
    code: 'MUSEZIYING',
    name: 'MUSETEST自营仓',
    type: '自营仓',
    currency: 'USD',
    timeZone: 'America/Los_Angeles',
    address: 'Los Angeles, CA 90001',
    enabled: true,
  },
  {
    // 保留的实测测试对象；代理仓模式不在一期范围（规格 §1.3），仅作主数据演示
    code: 'MUSEDAILI',
    name: 'MUSETEST代理仓',
    type: '代理仓',
    currency: 'USD',
    timeZone: 'America/Los_Angeles',
    address: 'Los Angeles, CA 90001',
    enabled: true,
  },
  {
    code: 'MUSEEU01',
    name: 'MUSETEST欧洲仓',
    type: '自营仓',
    currency: 'EUR',
    timeZone: 'Europe/Berlin',
    address: 'Berlin, DE 10115',
    enabled: true,
  },
]

export const MOCK_ZONES: ZoneRecord[] = [
  {
    id: 'z1',
    warehouseCode: 'MUSEZIYING',
    code: 'MUSEAQ01',
    name: '正品库区',
    type: '正品区',
    enabled: true,
  },
  {
    id: 'z2',
    warehouseCode: 'MUSEZIYING',
    code: 'MUSEAQ02',
    name: '次品库区',
    type: '次品区',
    enabled: true,
  },
  {
    id: 'z3',
    warehouseCode: 'MUSEZIYING',
    code: 'Virtual_Zone',
    name: '系统虚拟区',
    type: '正品区',
    enabled: true,
    system: true,
  },
  {
    id: 'z4',
    warehouseCode: 'MUSEEU01',
    code: 'EUAQ01',
    name: '正品库区',
    type: '正品区',
    enabled: true,
  },
]

export const MOCK_LOCATIONS: LocationRecord[] = [
  { id: 'l1', warehouseCode: 'MUSEZIYING', zoneCode: 'MUSEAQ01', code: 'MUSEKW01', enabled: true },
  { id: 'l2', warehouseCode: 'MUSEZIYING', zoneCode: 'MUSEAQ02', code: 'MUSEKW02', enabled: true },
  {
    id: 'l3',
    warehouseCode: 'MUSEZIYING',
    zoneCode: 'Virtual_Zone',
    code: 'Virtual_Location',
    enabled: true,
    system: true,
  },
  { id: 'l4', warehouseCode: 'MUSEEU01', zoneCode: 'EUAQ01', code: 'EUKW01', enabled: true },
]

export function listZones(warehouseCode: string): ZoneRecord[] {
  return MOCK_ZONES.filter((z) => z.warehouseCode === warehouseCode)
}

export function listLocations(warehouseCode: string): LocationRecord[] {
  return MOCK_LOCATIONS.filter((l) => l.warehouseCode === warehouseCode)
}

// ---------------------------------------------------------------------------
// 库区/库位写面本地引擎（深挖十一轮）：与服务端同语义——同仓库区编码唯一、
// 同库区库位编码唯一、系统虚拟区/位不可删（SYSTEM_OBJECT_PROTECTED，
// TC-WP02-009）；real 走契约 POST/DELETE zones/locations，mock 走本引擎。
// ---------------------------------------------------------------------------

export interface ZoneLocationLocalResult<T> {
  ok: boolean
  code: string
  message: string
  value?: T
}

function zoneLocationFail<T>(code: string, message: string): ZoneLocationLocalResult<T> {
  return { ok: false, code, message }
}

export function createZoneLocal(
  zones: ZoneRecord[],
  warehouseCode: string,
  code: string,
  type: ZoneRecord['type'],
): ZoneLocationLocalResult<ZoneRecord> {
  const trimmed = code.trim()
  if (!trimmed) return zoneLocationFail('VALIDATION_FAILED', '库区编码不能为空')
  if (zones.some((z) => z.warehouseCode === warehouseCode && z.code === trimmed)) {
    return zoneLocationFail('DUPLICATE_CODE', '库区编码已存在')
  }
  const record: ZoneRecord = {
    id: `z-${Date.now()}-${zones.length}`,
    warehouseCode,
    code: trimmed,
    name: trimmed,
    type,
    enabled: true,
  }
  zones.push(record)
  return { ok: true, code: '0', message: 'ok', value: record }
}

export function createLocationLocal(
  locations: LocationRecord[],
  warehouseCode: string,
  zoneCode: string,
  code: string,
): ZoneLocationLocalResult<LocationRecord> {
  const trimmed = code.trim()
  if (!trimmed) return zoneLocationFail('VALIDATION_FAILED', '库位编码不能为空')
  if (
    locations.some(
      (l) => l.warehouseCode === warehouseCode && l.zoneCode === zoneCode && l.code === trimmed,
    )
  ) {
    return zoneLocationFail('DUPLICATE_CODE', '库位编码已存在')
  }
  const record: LocationRecord = {
    id: `l-${Date.now()}-${locations.length}`,
    warehouseCode,
    zoneCode,
    code: trimmed,
    enabled: true,
  }
  locations.push(record)
  return { ok: true, code: '0', message: 'ok', value: record }
}

export function deleteZoneLocal(
  zones: ZoneRecord[],
  id: string,
): ZoneLocationLocalResult<ZoneRecord> {
  const idx = zones.findIndex((z) => z.id === id)
  if (idx < 0) return zoneLocationFail('NOT_FOUND', '库区不存在')
  if (zones[idx].system) {
    return zoneLocationFail('SYSTEM_OBJECT_PROTECTED', '系统虚拟库区不可删除')
  }
  const [removed] = zones.splice(idx, 1)
  return { ok: true, code: '0', message: 'ok', value: removed }
}

export function deleteLocationLocal(
  locations: LocationRecord[],
  id: string,
): ZoneLocationLocalResult<LocationRecord> {
  const idx = locations.findIndex((l) => l.id === id)
  if (idx < 0) return zoneLocationFail('NOT_FOUND', '库位不存在')
  if (locations[idx].system) {
    return zoneLocationFail('SYSTEM_OBJECT_PROTECTED', '系统虚拟库位不可删除')
  }
  const [removed] = locations.splice(idx, 1)
  return { ok: true, code: '0', message: 'ok', value: removed }
}

/**
 * 仓库编辑校验（规格 §4.1）：code 与 currency 为 ★ 字段，创建后不可改；
 * 其余字段可改。返回错误文案数组，空数组 = 通过。
 */
export function validateWarehouseEdit(
  original: WarehouseRecord,
  patch: Partial<WarehouseRecord>,
): string[] {
  const errors: string[] = []
  if (patch.code !== undefined && patch.code !== original.code) {
    errors.push('仓库编码创建后不可修改')
  }
  if (patch.currency !== undefined && patch.currency !== original.currency) {
    errors.push('结算币种创建后不可修改')
  }
  if (patch.name !== undefined && patch.name.trim() === '') {
    errors.push('仓库名称不能为空')
  }
  return errors
}

/** 仓库编码唯一性（TC-WP02-001：含已停用仓的编码也不得重复新建） */
export function isWarehouseCodeTaken(code: string, excludeCode?: string): boolean {
  return MOCK_WAREHOUSE_RECORDS.some((w) => w.code === code && w.code !== excludeCode)
}

// ---------------------------------------------------------------------------
// 客户（规格 §4.1）
// ---------------------------------------------------------------------------

export type CustomerStatus = '待激活' | '可用' | '停用'

export interface CustomerRecord {
  /** 系统生成，如 5PAE001 */
  code: string
  name: string
  company: string
  country: string
  /** ★ 客户管理员账号，创建后不可改 */
  adminAccount: string
  usableWarehouses: string[]
  /** 客户联系方式（资料层，backend §145 更新面；mock 样例可缺省） */
  contactEmail?: string
  contactPhone?: string
  /** 产品免审开关：开则该客户产品免 OMP 审核直接已审核 */
  productReviewExempt: boolean
  status: CustomerStatus
  /** 多币种余额，金额字符串（内部 6 位口径，展示走 formatMoney） */
  balances: Record<string, string>
  creditLimit: string
  creditExpiry: string | null
  warningBalance: string
  orderLimitAmount: string
  frozenAmount: string
}

export const MOCK_CUSTOMERS: CustomerRecord[] = [
  {
    code: '5PAE001',
    name: 'MUSETEST客户',
    company: 'MUSETEST客户',
    country: 'CN',
    adminAccount: 'musetest',
    usableWarehouses: ['MUSEZIYING'],
    productReviewExempt: true,
    status: '可用',
    balances: { USD: '12.6000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  },
  {
    code: '5PAE002',
    name: 'MUSETEST-EUR',
    company: 'MUSETEST-EUR',
    country: 'DE',
    adminAccount: 'museteur',
    usableWarehouses: ['MUSEEU01'],
    productReviewExempt: false,
    status: '可用',
    balances: { USD: '-0.1200' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  },
  {
    code: '5PAE003',
    name: 'MUSETEST-JDT',
    company: 'MUSETEST-JDT',
    country: 'CN',
    adminAccount: 'musetest-jdt',
    usableWarehouses: ['MUSEZIYING'],
    productReviewExempt: false,
    status: '可用',
    balances: { USD: '270.8175' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  },
  {
    code: '5PAE009',
    name: 'MUSETEST停用客户',
    company: 'MUSETEST停用客户',
    country: 'CN',
    adminAccount: 'disabled01',
    usableWarehouses: ['MUSEZIYING'],
    productReviewExempt: false,
    status: '停用',
    balances: { USD: '0.0000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  },
  {
    code: '5PAE010',
    name: 'MUSETEST待激活客户',
    company: 'MUSETEST待激活客户',
    country: 'CN',
    adminAccount: 'pending01',
    usableWarehouses: ['MUSEZIYING'],
    productReviewExempt: false,
    status: '待激活',
    balances: { USD: '0.0000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  },
]

/**
 * 客户授信额度行（计费设置面接线包 2026-12-08，契约 OMP v1.0.10，后端
 * backend/README §39⑤）：授信按「客户 × 币种」逐行建模（决策 D0006），
 * 一客户可有多行、每币种至多一行；无该币种行时授信按 0 计。Customer 上的
 * 标量 creditLimit / creditExpiry 为一期遗留兼容回落，新维护一律走本行集。
 * limitAmount 为金额字符串（内部口径，展示走 formatMoney）。
 */
export interface CustomerCreditLimitRecord {
  customerCode: string
  currency: string
  limitAmount: string
  /** 到期日（YYYY-MM-DD）；null = 无到期日（长期有效） */
  expiryDate: string | null
}

/**
 * 授信行 mock 样例（与 MOCK_CUSTOMERS 同客户集）：5PAE001 双币种行
 * （USD 未到期 / EUR 无到期日）、5PAE002 一行已过到期日（到期日 < 演示
 * 时点，供运维「授信到期清零」mock 触发首跑有 clearedCount = 1 保形）。
 */
export const MOCK_CUSTOMER_CREDIT_LIMITS: CustomerCreditLimitRecord[] = [
  { customerCode: '5PAE001', currency: 'USD', limitAmount: '5000.0000', expiryDate: '2027-06-30' },
  { customerCode: '5PAE001', currency: 'EUR', limitAmount: '3000.0000', expiryDate: null },
  { customerCode: '5PAE002', currency: 'EUR', limitAmount: '2000.0000', expiryDate: '2026-12-01' },
]

/** 授信行设定本地规则（与 CustomerCreditService 同口径）：同客户同币种覆盖、其余行不动 */
export function upsertCreditLimitLocal(
  rows: CustomerCreditLimitRecord[],
  row: CustomerCreditLimitRecord,
): CustomerCreditLimitRecord[] {
  const rest = rows.filter(
    (r) => !(r.customerCode === row.customerCode && r.currency === row.currency),
  )
  return [...rest, { ...row }]
}

export interface CreditExpiryRunLocalResult {
  rows: CustomerCreditLimitRecord[]
  clearedCount: number
}

/**
 * 授信到期清零本地规则（与 CustomerCreditService.expireCreditLimits 口径
 * 一致，TC-WP07-024）：到期日 < 仓库时区今日的行逐行清零（limit → 0 且
 * 清空到期日），其余行不动；已清零行重复触发不再计数（幂等）。
 * today 由调用方按仓库时区推出（dateInTimeZone），不在本函数内用查看端时区。
 */
export function creditExpiryRunLocal(
  rows: CustomerCreditLimitRecord[],
  todayInWarehouseTz: string,
): CreditExpiryRunLocalResult {
  let clearedCount = 0
  const next = rows.map((r) => {
    if (r.expiryDate !== null && r.expiryDate < todayInWarehouseTz) {
      clearedCount += 1
      return { ...r, limitAmount: '0.0000', expiryDate: null }
    }
    return r
  })
  return { rows: next, clearedCount }
}

export interface CustomerFilter {
  keyword?: string
  status?: CustomerStatus | ''
  warehouseCode?: string
}

export function filterCustomers(
  customers: CustomerRecord[],
  filter: CustomerFilter,
): CustomerRecord[] {
  const keyword = (filter.keyword ?? '').trim().toLowerCase()
  return customers.filter((c) => {
    if (
      keyword &&
      !c.code.toLowerCase().includes(keyword) &&
      !c.name.toLowerCase().includes(keyword) &&
      !c.adminAccount.toLowerCase().includes(keyword)
    ) {
      return false
    }
    if (filter.status && c.status !== filter.status) return false
    if (filter.warehouseCode && !c.usableWarehouses.includes(filter.warehouseCode)) return false
    return true
  })
}

/** 客户状态机（实测）：待激活 → 可用 ⇄ 停用；待激活不得直达停用 */
export const CUSTOMER_STATUS_TRANSITIONS: Record<CustomerStatus, CustomerStatus[]> = {
  待激活: ['可用'],
  可用: ['停用'],
  停用: ['可用'],
}

export function canCustomerTransition(from: CustomerStatus, to: CustomerStatus): boolean {
  return CUSTOMER_STATUS_TRANSITIONS[from].includes(to)
}

/** 生成下一个客户代码（5PAE 序列，TC-WP02-002：全租户唯一） */
export function generateCustomerCode(existingCodes: string[]): string {
  let max = 0
  for (const code of existingCodes) {
    const match = /^5PAE(\d+)$/.exec(code)
    if (match) max = Math.max(max, Number(match[1]))
  }
  return `5PAE${String(max + 1).padStart(3, '0')}`
}

// ---------------------------------------------------------------------------
// 员工与平台角色（规格 §4.1 / §8）
// ---------------------------------------------------------------------------

export interface EmployeeRecord {
  account: string
  name: string
  roleId: string
  /** 数据范围三维之一：WMS 端可见仓（按作业仓，§8.2 F10） */
  visibleWarehousesWms: string[]
  /** 数据范围三维之二：OMP 端可见仓（按监管范围，与 WMS 独立配置） */
  visibleWarehousesOmp: string[]
  /** 数据范围三维之三：可见客户 */
  visibleCustomers: string[]
  status: '启用' | '停用'
}

export interface PlatformRole {
  id: string
  name: string
  ompPermissions: string[]
  wmsPermissions: string[]
}

/**
 * 权限树（渲染骨架）：规格 §8.1 全量节点 OMP 418 / WMS 509 为后端建模范围，
 * 本层给菜单级 + 每模块代表性按钮节点，供角色管理双树勾选演示与口径对齐。
 */
export const OMP_PERMISSION_TREE: MenuNode[] = [
  { code: 'omp.dashboard', title: '首页看板' },
  {
    code: 'omp.customer',
    title: '客户管理',
    children: [
      { code: 'omp.customer.list', title: '客户列表' },
      { code: 'omp.customer.create', title: '新建客户（按钮）' },
      { code: 'omp.customer.credit-edit', title: '授信编辑（按钮）' },
      { code: 'omp.customer.recharge-audit', title: '充值审核' },
    ],
  },
  {
    code: 'omp.global-orders',
    title: '全局订单',
    children: [
      { code: 'omp.global-orders.arrival', title: '到货通知单' },
      { code: 'omp.global-orders.outbound', title: '一件代发出库' },
      { code: 'omp.global-orders.cancel-abnormal', title: '取消异常单（按钮）' },
    ],
  },
  // 仓库列表为独立一级页（无二级）；库区/库位是 WMS 基础数据，不入 OMP 树（S3-4 对齐）
  { code: 'omp.warehouse', title: '仓库列表' },
  {
    code: 'omp.finance',
    title: '财务结算',
    children: [
      { code: 'omp.finance.fee-documents', title: '费用单' },
      { code: 'omp.finance.bills', title: '应收账单' },
    ],
  },
  { code: 'omp.tools.trial', title: '费用试算' },
  // 深挖三十八轮（backend §158）：OMP-7.12 PDA设备管理（系统设置二级 +
  // 6 按钮，飞思博自有增量尾插汇率管理之后不 renumber）角色树勾选呈现；
  // 菜单面维持任务中心页内入口（后端 menu-catalog 未增菜单行，见 §131 登记）
  {
    code: 'omp.system',
    title: '系统设置',
    children: [
      {
        code: 'omp.system.pda-devices',
        title: 'PDA设备管理',
        children: [
          { code: 'omp.system.pda-devices.view', title: '查看设备（按钮）' },
          { code: 'omp.system.pda-devices.issue-token', title: '签发绑定令牌（按钮）' },
          { code: 'omp.system.pda-devices.view-tokens', title: '查看绑定令牌（按钮）' },
          { code: 'omp.system.pda-devices.revoke-token', title: '撤销绑定令牌（按钮）' },
          { code: 'omp.system.pda-devices.disable', title: '停用设备（按钮）' },
          { code: 'omp.system.pda-devices.enable', title: '启用设备（按钮）' },
        ],
      },
    ],
  },
]

export const WMS_PERMISSION_TREE: MenuNode[] = [
  { code: 'wms.home', title: '首页' },
  {
    code: 'wms.inbound',
    title: '入库',
    children: [
      { code: 'wms.inbound.receiving', title: '收货' },
      { code: 'wms.inbound.putaway', title: '上架' },
    ],
  },
  {
    code: 'wms.outbound',
    title: '出库',
    children: [
      { code: 'wms.outbound.pending', title: '一件代发待处理' },
      { code: 'wms.outbound.picking', title: '拣货' },
      { code: 'wms.outbound.quick', title: '快捷出库' },
    ],
  },
  {
    code: 'wms.internal',
    title: '库内',
    children: [
      { code: 'wms.internal.stock', title: '库存查询' },
      { code: 'wms.internal.destroy', title: '销毁' },
    ],
  },
]

export const MOCK_PLATFORM_ROLES: PlatformRole[] = [
  { id: 'r-admin', name: '超级管理员', ompPermissions: ['*'], wmsPermissions: ['*'] },
  {
    id: 'r-ops',
    name: '运营专员',
    ompPermissions: [
      'omp.dashboard',
      'omp.customer',
      'omp.customer.list',
      'omp.global-orders',
      'omp.global-orders.arrival',
      'omp.global-orders.outbound',
      'omp.finance',
      'omp.finance.fee-documents',
    ],
    wmsPermissions: [],
  },
  {
    id: 'r-wms',
    name: 'MUSETEST角色',
    ompPermissions: [],
    wmsPermissions: ['*'],
  },
]

export const MOCK_EMPLOYEES: EmployeeRecord[] = [
  {
    account: 'admin',
    name: '平台管理员',
    roleId: 'r-admin',
    visibleWarehousesWms: ['MUSEZIYING', 'MUSEDAILI', 'MUSEEU01'],
    visibleWarehousesOmp: ['MUSEZIYING', 'MUSEDAILI', 'MUSEEU01'],
    visibleCustomers: ['5PAE001', '5PAE002', '5PAE003'],
    status: '启用',
  },
  {
    account: 'omp.ops',
    name: '运营专员',
    roleId: 'r-ops',
    visibleWarehousesWms: [],
    visibleWarehousesOmp: ['MUSEZIYING'],
    visibleCustomers: ['5PAE001'],
    status: '启用',
  },
  {
    account: 'musetestwms',
    name: '仓库员工',
    roleId: 'r-wms',
    visibleWarehousesWms: ['MUSEZIYING'],
    visibleWarehousesOmp: [],
    visibleCustomers: [],
    status: '启用',
  },
  {
    account: 'museteststaff',
    name: '已停用员工',
    roleId: 'r-ops',
    visibleWarehousesWms: [],
    visibleWarehousesOmp: ['MUSEZIYING'],
    visibleCustomers: ['5PAE001'],
    status: '停用',
  },
]

// ---------------------------------------------------------------------------
// 产品（规格 §4.2）
// ---------------------------------------------------------------------------

/**
 * 产品审核状态：与后端 Product.Status 三值对齐（PENDING_REVIEW 待审核 /
 * APPROVED 已审核 / REJECTED 已驳回）——主数据簇接线包（2026-12-09）补
 * 「已驳回」：驳回后 OMS 列表可见状态 + reviewReason 原文（TC-WP02-004）。
 */
export type ProductStatus = '待审核' | '已审核' | '已驳回'

export interface ProductRecord {
  id: string
  customerCode: string
  sku: string
  barcode: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
  /** 申报价格（金额字符串） */
  declaredPrice: string
  origin: string
  type: string
  status: ProductStatus
  /** 首入仓待 WMS 新品维护确认实测尺寸重量，未维护不能收货 */
  isNewPending: boolean
  /** 系统自动生成的产品（建客户产物 ceshi），计数口径须显式标注（TC-WP02-002） */
  systemGenerated?: boolean
  /** 已被单据引用：删除拦截、仅可停用（TC-WP02-003） */
  referenced?: boolean
  /** 审核驳回原因（驳回必填，OMS 可见，TC-WP02-004） */
  reviewRejectReason?: string
  /** 废弃（停用）标记：废弃后新单据不可引用、历史单据仍可查（TC-WP02-003） */
  retired?: boolean
  /** 组合产品（kind = COMBO）：子件展开走 expand 面，本体不产生独立库存行（TC-WP02-005） */
  combo?: boolean
}

export const MOCK_PRODUCTS: ProductRecord[] = [
  {
    id: 'p1',
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU01',
    barcode: 'MUSETEST-FNSKU-001',
    name: 'MUSETEST产品01',
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
    declaredPrice: '10.0000',
    origin: 'CN',
    type: '普货',
    status: '已审核',
    isNewPending: false,
    referenced: true,
  },
  {
    id: 'p2',
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU02-BIG',
    barcode: 'MUSETEST-FNSKU-002',
    name: 'MUSETEST大件样品',
    lengthCm: 100,
    widthCm: 100,
    heightCm: 100,
    weightKg: 5,
    declaredPrice: '50.0000',
    origin: 'CN',
    type: '普货',
    status: '已审核',
    isNewPending: false,
    referenced: true,
  },
  {
    id: 'p3',
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU03-LONG',
    barcode: 'MUSETEST-FNSKU-003',
    name: 'MUSETEST长条产品',
    lengthCm: 120,
    widthCm: 10,
    heightCm: 10,
    weightKg: 2,
    declaredPrice: '20.0000',
    origin: 'CN',
    type: '普货',
    status: '已审核',
    isNewPending: true,
  },
  {
    id: 'p4',
    customerCode: '5PAE001',
    sku: 'MUSETESTSKU04-HEAVY',
    barcode: 'MUSETEST-FNSKU-004',
    name: 'MUSETEST重货',
    lengthCm: 40,
    widthCm: 30,
    heightCm: 20,
    weightKg: 35,
    declaredPrice: '80.0000',
    origin: 'CN',
    type: '普货',
    status: '已审核',
    isNewPending: false,
  },
  {
    id: 'p5',
    customerCode: '5PAE001',
    sku: 'ceshi',
    barcode: '',
    name: '测试（系统生成）',
    lengthCm: 1,
    widthCm: 1,
    heightCm: 1,
    weightKg: 0.1,
    declaredPrice: '0.0000',
    origin: 'CN',
    type: '普货',
    status: '已审核',
    isNewPending: false,
    systemGenerated: true,
  },
  {
    id: 'p6',
    customerCode: '5PAE002',
    sku: 'MUSE-J10-001',
    barcode: 'MUSE-J10-001',
    name: 'MUSE J10 产品',
    lengthCm: 20,
    widthCm: 15,
    heightCm: 10,
    weightKg: 1,
    declaredPrice: '15.0000',
    origin: 'DE',
    type: '普货',
    status: '已审核',
    isNewPending: false,
  },
  {
    id: 'p7',
    customerCode: '5PAE003',
    sku: 'JDT-PEND-001',
    barcode: 'JDT-PEND-001',
    name: 'JDT 待审核产品',
    lengthCm: 30,
    widthCm: 20,
    heightCm: 15,
    weightKg: 1.5,
    declaredPrice: '25.0000',
    origin: 'CN',
    type: '普货',
    status: '待审核',
    isNewPending: false,
  },
  {
    id: 'p8',
    customerCode: '5PAE003',
    sku: 'MUSETESTSKU05-NEW',
    barcode: 'MUSETEST-FNSKU-005',
    name: 'MUSETEST新品待审',
    lengthCm: 25,
    widthCm: 25,
    heightCm: 10,
    weightKg: 0.8,
    declaredPrice: '12.0000',
    origin: 'CN',
    type: '普货',
    status: '待审核',
    isNewPending: false,
  },
]

export interface ProductFilter {
  customerCode?: string
  keyword?: string
  status?: ProductStatus | ''
}

export function filterProducts(products: ProductRecord[], filter: ProductFilter): ProductRecord[] {
  const keyword = (filter.keyword ?? '').trim().toLowerCase()
  return products.filter((p) => {
    if (filter.customerCode && p.customerCode !== filter.customerCode) return false
    if (filter.status && p.status !== filter.status) return false
    if (
      keyword &&
      !p.sku.toLowerCase().includes(keyword) &&
      !p.name.toLowerCase().includes(keyword) &&
      !p.barcode.toLowerCase().includes(keyword)
    ) {
      return false
    }
    return true
  })
}

/**
 * SKU 冲突校验（TC-WP02-003 / TC-WP02-004）：SKU 客户内唯一、跨客户可重名
 * （D0006 裁定：产品为客户所有，规格 §4.2；原用例「跨客户撞码被驳」括注无实测
 * 证据，已废弃）——只在同一客户名下查同码，返回冲突产品，无冲突返回 null。
 */
export function findSkuConflict(
  products: ProductRecord[],
  customerCode: string,
  sku: string,
  excludeId?: string,
): ProductRecord | null {
  return (
    products.find((p) => p.customerCode === customerCode && p.sku === sku && p.id !== excludeId) ??
    null
  )
}

/** 产品表单校验：SKU/名称必填，长宽高与重量必须为正数（主数据必填口径，TC-WP02-006） */
export function validateProduct(input: {
  sku: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
}): string[] {
  const errors: string[] = []
  if (input.sku.trim() === '') errors.push('SKU 不能为空')
  if (input.name.trim() === '') errors.push('产品名称不能为空')
  if (!(input.lengthCm > 0) || !(input.widthCm > 0) || !(input.heightCm > 0)) {
    errors.push('长宽高必须为正数（入库计费主数据必填）')
  }
  if (!(input.weightKg > 0)) errors.push('重量必须为正数')
  return errors
}

/** 产品体积重（kg，公制除数 5000，走共享单位口径） */
export function productVolumetricWeightKg(p: ProductRecord): number {
  return volumetricWeightKg(p.lengthCm, p.widthCm, p.heightCm)
}

// ---------------------------------------------------------------------------
// OMS 角色与子账号（规格 §4.1 / §8.2）
// ---------------------------------------------------------------------------

export interface OmsRole {
  id: string
  name: string
  /** 菜单 + 按钮级权限码；仓储服务创建权码形如 oms.warehouse-service.outbound.create */
  permissions: string[]
}

export interface SubAccountRecord {
  account: string
  name: string
  email: string
  phone: string
  roleId: string
  /** 仓库数据范围：仓库代码清单；空数组以外的收窄只影响数据口径（§8.2） */
  warehouseScope: string[]
  status: '启用' | '停用'
}

export const OMS_PERMISSION_TREE: MenuNode[] = [
  { code: 'oms.home', title: '首页' },
  {
    code: 'oms.warehouse-service',
    title: '仓储服务',
    children: [
      { code: 'oms.warehouse-service.inbound', title: '入库预报' },
      { code: 'oms.warehouse-service.inbound.create', title: '新建入库单（按钮）' },
      { code: 'oms.warehouse-service.outbound', title: '一件代发出库' },
      { code: 'oms.warehouse-service.outbound.create', title: '新建出库单（按钮）' },
      { code: 'oms.warehouse-service.claims', title: '入库认领' },
    ],
  },
  {
    code: 'oms.inventory',
    title: '库存',
    children: [{ code: 'oms.inventory.products', title: '产品库存' }],
  },
  { code: 'oms.products', title: '产品管理' },
]

export const MOCK_OMS_ROLES: OmsRole[] = [
  { id: 'or-admin', name: '客户管理员', permissions: ['*'] },
  {
    id: 'or-sub',
    name: 'MUSETEST子账号角色',
    permissions: [
      'oms.home',
      'oms.warehouse-service.inbound',
      'oms.warehouse-service.outbound',
      'oms.warehouse-service.claims',
      'oms.inventory.products',
      'oms.products',
    ],
  },
  {
    id: 'or-operator',
    name: '仓储操作角色',
    permissions: [
      'oms.home',
      'oms.warehouse-service.inbound',
      'oms.warehouse-service.inbound.create',
      'oms.warehouse-service.outbound',
      'oms.warehouse-service.outbound.create',
      'oms.inventory.products',
      'oms.products',
    ],
  },
]

export const MOCK_SUB_ACCOUNTS: SubAccountRecord[] = [
  {
    account: 'musetestsub01',
    name: 'MUSETEST子账号01',
    email: 'sub01@musetest.example',
    phone: '13900000001',
    roleId: 'or-sub',
    warehouseScope: ['MUSEZIYING'],
    status: '启用',
  },
  {
    account: 'musetestsub02',
    name: 'MUSETEST子账号02',
    email: 'sub02@musetest.example',
    phone: '13900000002',
    roleId: 'or-operator',
    warehouseScope: ['MUSEZIYING', 'MUSEEU01'],
    status: '启用',
  },
]

/**
 * 子账号下单能力随角色走（F13 定案 A）：角色含对应创建权限码即放行，
 * 未授予则菜单无入口、直链与接口均拦截（批次 G4 实测即未授予情形）。
 */
export function omsRoleCanCreate(role: OmsRole, kind: 'inbound' | 'outbound'): boolean {
  if (role.permissions.includes('*')) return true
  return role.permissions.includes(`oms.warehouse-service.${kind}.create`)
}

// ---------------------------------------------------------------------------
// API 凭证（规格 §4.1 / §4.5）
// ---------------------------------------------------------------------------

export interface ApiCredential {
  customerCode: string
  appKey: string
  /** 仅 Mock 演示数据持有；页面一律走 maskSecret 脱敏，禁止回显明文（§4.5 铁律） */
  appSecret: string
  remark: string
  createdAt: string
  createdBy: string
}

export const MOCK_API_CREDENTIALS: ApiCredential[] = [
  {
    customerCode: '5PAE001',
    appKey: 'AK5PAE001DEMOKEY',
    appSecret: 'sk-demo-5pae001-9f8e7d6c5b4a',
    remark: '客户创建时系统自动生成',
    createdAt: '2026-11-21 10:00:00',
    createdBy: '系统',
  },
]

export function getApiCredential(customerCode: string): ApiCredential | null {
  return MOCK_API_CREDENTIALS.find((c) => c.customerCode === customerCode) ?? null
}

/** 凭证脱敏：只留首尾各 2 位，中间以 * 替代；短凭证全遮 */
export function maskSecret(secret: string): string {
  if (secret.length <= 8) return '********'
  return `${secret.slice(0, 2)}${'*'.repeat(secret.length - 4)}${secret.slice(-2)}`
}

// ---------------------------------------------------------------------------
// OMP 首页看板聚合（第 1 波基础版）
// ---------------------------------------------------------------------------

export interface DashboardSummary {
  warehouseTotal: number
  warehouseEnabled: number
  zoneTotal: number
  locationTotal: number
  customerTotal: number
  customerActive: number
  customerPending: number
  customerDisabled: number
  employeeTotal: number
  /** 待 OMP 审核的产品数（免审客户产品不入此数） */
  pendingReviewCount: number
}

export function dashboardSummary(): DashboardSummary {
  const exemptCodes = new Set(
    MOCK_CUSTOMERS.filter((c) => c.productReviewExempt).map((c) => c.code),
  )
  return {
    warehouseTotal: MOCK_WAREHOUSE_RECORDS.length,
    warehouseEnabled: MOCK_WAREHOUSE_RECORDS.filter((w) => w.enabled).length,
    zoneTotal: MOCK_ZONES.length,
    locationTotal: MOCK_LOCATIONS.length,
    customerTotal: MOCK_CUSTOMERS.length,
    customerActive: MOCK_CUSTOMERS.filter((c) => c.status === '可用').length,
    customerPending: MOCK_CUSTOMERS.filter((c) => c.status === '待激活').length,
    customerDisabled: MOCK_CUSTOMERS.filter((c) => c.status === '停用').length,
    employeeTotal: MOCK_EMPLOYEES.length,
    pendingReviewCount: MOCK_PRODUCTS.filter(
      (p) => p.status === '待审核' && !exemptCodes.has(p.customerCode),
    ).length,
  }
}

// ---------------------------------------------------------------------------
// 审计日志（规格 §12；账号簇接线包 2026-12-08 mock 侧口径；审计查询面
// backend §112 / 契约 OMP v1.0.45 增分类、操作者类型与关键词筛选）
// 与后端 AuditLogView 同形（actorType：EMPLOYEE / OMS_ACCOUNT / SYSTEM；
// category：BATCH / CONFIGURATION / CONNECTION / OPERATION）；mock 模式按
// 与服务端 AuditService.pageLogs 相同的筛选语义本地过滤（分类/操作者类型/
// 对象/动作/操作者等值、关键词对动作/对象/操作者/detail 不分大小写包含、
// 时间窗闭区间、id 降序分页），种子覆盖四分类与三类操作者。敏感字段在
// 后端写入与回读双重脱敏，mock 种子同以 [REDACTED] 呈现、不造敏感原文。
// ---------------------------------------------------------------------------

export type AuditLogCategory = 'BATCH' | 'CONFIGURATION' | 'CONNECTION' | 'OPERATION'

export const AUDIT_LOG_CATEGORY_OPTIONS: { value: AuditLogCategory; label: string }[] = [
  { value: 'BATCH', label: '批量操作' },
  { value: 'CONFIGURATION', label: '配置变更' },
  { value: 'CONNECTION', label: '连接管理' },
  { value: 'OPERATION', label: '一般操作' },
]

export function auditLogCategoryLabel(category?: string | null): string {
  return AUDIT_LOG_CATEGORY_OPTIONS.find((option) => option.value === category)?.label ?? '一般操作'
}

/** 与后端 AuditService.classify 同序同口径：批量优先，其次连接，再次配置，其余一般操作。 */
export function classifyAuditLogLocal(
  action?: string | null,
  targetType?: string | null,
): AuditLogCategory {
  const a = (action ?? '').toUpperCase()
  const t = (targetType ?? '').toUpperCase()
  if (a.startsWith('BATCH_') || a.includes('_BATCH_') || t.includes('BATCH')) {
    return 'BATCH'
  }
  if (a.includes('CONNECTION') || a.startsWith('PLATFORM_') || t.includes('CONNECTION')) {
    return 'CONNECTION'
  }
  if (
    a.includes('CONFIG') ||
    a.includes('SETTING') ||
    a.includes('ROUTING') ||
    a.includes('ZONE') ||
    a.includes('EXCHANGE_RATE') ||
    a.includes('BRAND') ||
    a.includes('DASHBOARD') ||
    a.includes('WARNING_RULE') ||
    a.includes('SYNC_SETTINGS') ||
    t.includes('CONFIG') ||
    t.includes('SETTING') ||
    t.includes('ROUTING')
  ) {
    return 'CONFIGURATION'
  }
  return 'OPERATION'
}

export interface AuditLogRecord {
  id: number
  actorType: string
  actorAccount: string | null
  category: AuditLogCategory
  action: string
  targetType: string | null
  targetId: string | null
  detail: string | null
  createdAtIso: string
}

export const MOCK_AUDIT_LOGS: AuditLogRecord[] = [
  {
    id: 107,
    actorType: 'EMPLOYEE',
    actorAccount: 'museomp',
    category: 'BATCH',
    action: 'INTEGRATION_ORDER_POOL_BATCH_RELEASED',
    targetType: 'INTEGRATION_ORDER_POOL',
    targetId: '11,12,13',
    detail: 'total=3 succeeded=2 failed=1',
    createdAtIso: '2026-12-17T02:00:00Z',
  },
  {
    id: 106,
    actorType: 'EMPLOYEE',
    actorAccount: 'museomp',
    category: 'CONNECTION',
    action: 'PLATFORM_CONNECTION_CUSTOM_TOKEN_CONNECTED',
    targetType: 'PLATFORM_CONNECTION',
    targetId: '42',
    detail: 'custom token 已录入，token=[REDACTED]',
    createdAtIso: '2026-12-17T01:30:00Z',
  },
  {
    id: 105,
    actorType: 'EMPLOYEE',
    actorAccount: 'museomp',
    category: 'CONFIGURATION',
    action: 'WAREHOUSE_ROUTING_CONFIG_UPDATED',
    targetType: 'ROUTING_CONFIG',
    targetId: '11',
    detail: '选仓配置更新，zone 比较承运商 UPS',
    createdAtIso: '2026-12-17T01:00:00Z',
  },
  {
    id: 104,
    actorType: 'OMS_ACCOUNT',
    actorAccount: 'musetest',
    category: 'OPERATION',
    action: 'OMS_ROLE_CREATED',
    targetType: 'OMS_ROLE',
    targetId: '5',
    detail: '新建客户内角色「MUSETEST子账号角色」',
    createdAtIso: '2026-12-08T01:42:00Z',
  },
  {
    id: 103,
    actorType: 'EMPLOYEE',
    actorAccount: 'museomp',
    category: 'OPERATION',
    action: 'OMS_ACCOUNT_DISABLED',
    targetType: 'OMS_ACCOUNT',
    targetId: 'musetestsub02',
    detail: '停用子账号（停用即失效）',
    createdAtIso: '2026-12-08T01:20:00Z',
  },
  {
    id: 102,
    actorType: 'EMPLOYEE',
    actorAccount: 'museomp',
    category: 'OPERATION',
    action: 'FEE_DOCUMENT_ADJUSTED',
    targetType: 'FEE_DOCUMENT',
    targetId: 'FD2612070001',
    detail: '费用单金额调整并留痕',
    createdAtIso: '2026-12-07T08:05:00Z',
  },
  {
    id: 101,
    actorType: 'SYSTEM',
    actorAccount: null,
    category: 'OPERATION',
    action: 'CLAIM_EXPIRED',
    targetType: 'CLAIM_ORDER',
    targetId: 'IC2612010RS',
    detail: '认领单到期自动关闭',
    createdAtIso: '2026-12-07T03:00:00Z',
  },
]

export interface AuditLogLocalFilter {
  category?: string
  actorType?: string
  keyword?: string
  targetType?: string
  targetId?: string
  action?: string
  actorAccount?: string
  fromIso?: string
  toIso?: string
}

/**
 * 与服务端 pageLogs 同语义：分类先 trim + 大写后等值（非法分类在 mock
 * 自然无命中，real 由后端 400 明示），操作者类型/对象/动作/操作者等值，
 * 关键词 trim 后对动作/对象类型/对象 ID/操作者不分大小写包含（backend §145
 * 语义收窄：不搜 detail 原文，防存量敏感值存在性预言机），
 * 空白不过滤；时间窗闭区间、id 降序后分页。不改入参顺序。
 */
export function filterAuditLogsLocal(
  rows: AuditLogRecord[],
  filter: AuditLogLocalFilter,
  page: number,
  size: number,
): { items: AuditLogRecord[]; total: number } {
  const category = filter.category?.trim().toUpperCase()
  const keyword = filter.keyword?.trim().toLowerCase()
  const matched = rows
    .filter((row) => !category || row.category === category)
    .filter((row) => !filter.actorType || row.actorType === filter.actorType)
    .filter((row) => !filter.targetType || row.targetType === filter.targetType)
    .filter((row) => !filter.targetId || row.targetId === filter.targetId)
    .filter((row) => !filter.action || row.action === filter.action)
    .filter((row) => !filter.actorAccount || row.actorAccount === filter.actorAccount)
    .filter(
      (row) =>
        !keyword ||
        [row.action, row.targetType, row.targetId, row.actorAccount].some((value) =>
          (value ?? '').toLowerCase().includes(keyword),
        ),
    )
    .filter((row) => !filter.fromIso || row.createdAtIso >= filter.fromIso)
    .filter((row) => !filter.toIso || row.createdAtIso <= filter.toIso)
    .sort((a, b) => b.id - a.id)
  return { items: matched.slice(page * size, page * size + size), total: matched.length }
}

// ---------------------------------------------------------------------------
// 汇率管理（系统设置 · TC-WP01-014 汇率腿；OMP 汇率管理页接线包 2026-12-10）
// mock 本地规则与后端 SystemSettingService 逐项同语义：
// - searchRates：keyword 空白即全量；否则 trim + 大写后对源/目标币种代码
//   包含匹配（不分大小写），原序返回（服务端仓储原序）。
// - upsertRate：校验顺序与后端一致（BV 文案在前：币种空 → 汇率空 →
//   汇率 ≤ 0；服务层同币对守卫在后）；同币对已存在即原地更新（id /
//   createdAt 不变、rate 与 updatedAt 刷新），否则新建；两种情形均落
//   审计 EXCHANGE_RATE_UPDATED（操作人取会话账号，legacy 回落 omp-admin，backend §148、
//   detail = FROM->TO=rate）。
// - deleteRate：物理删除 + 审计 EXCHANGE_RATE_DELETED；不存在回
//   NOT_FOUND「汇率不存在: {id}」（与后端 404 不泄露口径同文）。
// 操作日志本地回读直接复用 filterAuditLogsLocal（targetType 固定
// ExchangeRate），种子与会话内新增留痕同集供数。
// 定位注记与 real 面一致：汇率仅为参考表，不接任何计费路径。
// ---------------------------------------------------------------------------

export interface ExchangeRateRecord {
  id: number
  fromCurrency: string
  toCurrency: string
  rate: number
  createdAtIso: string
  /** 上次更新时间（TC-WP01-014 留痕要求） */
  updatedAtIso: string
}

export const MOCK_EXCHANGE_RATES: ExchangeRateRecord[] = [
  {
    id: 1,
    fromCurrency: 'USD',
    toCurrency: 'CNY',
    rate: 7.123456,
    createdAtIso: '2026-12-05T02:00:00Z',
    updatedAtIso: '2026-12-08T03:15:00Z',
  },
  {
    id: 2,
    fromCurrency: 'EUR',
    toCurrency: 'USD',
    rate: 1.08425,
    createdAtIso: '2026-12-05T02:05:00Z',
    updatedAtIso: '2026-12-05T02:05:00Z',
  },
  {
    id: 3,
    fromCurrency: 'USD',
    toCurrency: 'EUR',
    rate: 0.922315,
    createdAtIso: '2026-12-06T06:30:00Z',
    updatedAtIso: '2026-12-06T06:30:00Z',
  },
  {
    id: 4,
    fromCurrency: 'GBP',
    toCurrency: 'USD',
    rate: 1.2674,
    createdAtIso: '2026-12-07T01:10:00Z',
    updatedAtIso: '2026-12-07T01:10:00Z',
  },
]

/** 汇率操作日志种子（与 MOCK_AUDIT_LOGS 同形，targetType 固定 ExchangeRate） */
export const MOCK_EXCHANGE_RATE_LOGS: AuditLogRecord[] = [
  {
    id: 204,
    actorType: 'EMPLOYEE',
    actorAccount: 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_UPDATED',
    targetType: 'ExchangeRate',
    targetId: '1',
    detail: 'USD->CNY=7.123456',
    createdAtIso: '2026-12-08T03:15:00Z',
  },
  {
    id: 203,
    actorType: 'EMPLOYEE',
    actorAccount: 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_UPDATED',
    targetType: 'ExchangeRate',
    targetId: '4',
    detail: 'GBP->USD=1.2674',
    createdAtIso: '2026-12-07T01:10:00Z',
  },
  {
    id: 202,
    actorType: 'EMPLOYEE',
    actorAccount: 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_UPDATED',
    targetType: 'ExchangeRate',
    targetId: '3',
    detail: 'USD->EUR=0.922315',
    createdAtIso: '2026-12-06T06:30:00Z',
  },
  {
    id: 201,
    actorType: 'EMPLOYEE',
    actorAccount: 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_DELETED',
    targetType: 'ExchangeRate',
    targetId: '9',
    detail: 'AUD->USD=0.6591',
    createdAtIso: '2026-12-05T04:40:00Z',
  },
]

// 本地规则结果（与 WarningLocalResult / DispositionLocalResult 同形）
export interface ExchangeRateLocalResult<T> {
  ok: boolean
  code: string
  message: string
  value?: T
}

function exchangeRateFail<T>(code: string, message: string): ExchangeRateLocalResult<T> {
  return { ok: false, code, message }
}

/** 与服务端 searchRates 同语义：空白全量、否则币种代码包含匹配（不分大小写） */
export function searchExchangeRatesLocal(
  rows: ExchangeRateRecord[],
  keyword?: string,
): ExchangeRateRecord[] {
  if (!keyword || !keyword.trim()) return [...rows]
  const kw = keyword.trim().toUpperCase()
  return rows.filter(
    (row) =>
      row.fromCurrency.toUpperCase().includes(kw) || row.toCurrency.toUpperCase().includes(kw),
  )
}

export interface ExchangeRateUpsertOutcome {
  /** 保存后记录（新建或原地更新后的同一条） */
  rate: ExchangeRateRecord
  /** true = 本次为新建币对；false = 同币对原地更新 */
  created: boolean
  /** 本次维护落下的审计留痕（EXCHANGE_RATE_UPDATED） */
  log: AuditLogRecord
}

/**
 * 与服务端 upsertRate 同语义（含校验顺序与文案）：返回新数组（不改入参），
 * 页面以 outcome.rate 替换/追加行、outcome.log 追加进本地日志集。
 */
export function upsertExchangeRateLocal(
  rows: ExchangeRateRecord[],
  input: { fromCurrency: string; toCurrency: string; rate: number | null },
  ctx: { nextId: number; nextLogId: number; nowIso: string; actor?: string },
): ExchangeRateLocalResult<{ rows: ExchangeRateRecord[]; outcome: ExchangeRateUpsertOutcome }> {
  const from = input.fromCurrency ?? ''
  const to = input.toCurrency ?? ''
  if (!from.trim()) return exchangeRateFail('VALIDATION_FAILED', '源币种不能为空')
  if (!to.trim()) return exchangeRateFail('VALIDATION_FAILED', '目标币种不能为空')
  if (input.rate == null || Number.isNaN(input.rate))
    return exchangeRateFail('VALIDATION_FAILED', '汇率不能为空')
  if (input.rate <= 0) return exchangeRateFail('VALIDATION_FAILED', '汇率必须大于 0')
  if (from === to) return exchangeRateFail('VALIDATION_FAILED', '源币种与目标币种不能相同')

  const existing = rows.find((row) => row.fromCurrency === from && row.toCurrency === to)
  const saved: ExchangeRateRecord = existing
    ? { ...existing, rate: input.rate, updatedAtIso: ctx.nowIso }
    : {
        id: ctx.nextId,
        fromCurrency: from,
        toCurrency: to,
        rate: input.rate,
        createdAtIso: ctx.nowIso,
        updatedAtIso: ctx.nowIso,
      }
  const log: AuditLogRecord = {
    id: ctx.nextLogId,
    actorType: 'EMPLOYEE',
    actorAccount: ctx.actor ?? 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_UPDATED',
    targetType: 'ExchangeRate',
    targetId: String(saved.id),
    detail: `${from}->${to}=${input.rate}`,
    createdAtIso: ctx.nowIso,
  }
  return {
    ok: true,
    code: '0',
    message: 'ok',
    value: {
      rows: existing ? rows.map((row) => (row.id === saved.id ? saved : row)) : [...rows, saved],
      outcome: { rate: saved, created: !existing, log },
    },
  }
}

export interface ExchangeRateDeleteOutcome {
  /** 本次删除落下的审计留痕（EXCHANGE_RATE_DELETED） */
  log: AuditLogRecord
}

/** 与服务端 deleteRate 同语义：物理删除 + 审计；不存在回 NOT_FOUND 原文 */
export function deleteExchangeRateLocal(
  rows: ExchangeRateRecord[],
  id: number,
  ctx: { nextLogId: number; nowIso: string; actor?: string },
): ExchangeRateLocalResult<{ rows: ExchangeRateRecord[]; outcome: ExchangeRateDeleteOutcome }> {
  const existing = rows.find((row) => row.id === id)
  if (!existing) return exchangeRateFail('NOT_FOUND', `汇率不存在: ${id}`)
  const log: AuditLogRecord = {
    id: ctx.nextLogId,
    actorType: 'EMPLOYEE',
    actorAccount: ctx.actor ?? 'omp-admin',
    category: 'CONFIGURATION',
    action: 'EXCHANGE_RATE_DELETED',
    targetType: 'ExchangeRate',
    targetId: String(existing.id),
    detail: `${existing.fromCurrency}->${existing.toCurrency}=${existing.rate}`,
    createdAtIso: ctx.nowIso,
  }
  return {
    ok: true,
    code: '0',
    message: 'ok',
    value: { rows: rows.filter((row) => row.id !== id), outcome: { log } },
  }
}

export interface EmployeeLocalFilter {
  /** 账号或姓名包含匹配（大小写不敏感），空白不过滤 */
  keyword?: string
  /** ENABLED / DISABLED（与服务端枚举同名，本地按员工记录的中文状态映射） */
  status?: string
}

/**
 * 与服务端 pageEmployees 同语义（契约 OMP v1.0.15）：keyword 对账号/姓名包含
 * 匹配（大小写不敏感、空白不过滤）、status 枚举过滤，原序（服务端 id 升序的
 * 本地对应）分页；员工页 mock 模式以此供数，与 real 模式筛选/分页口径一致。
 */
export function filterEmployeesLocal(
  rows: EmployeeRecord[],
  filter: EmployeeLocalFilter,
  page: number,
  size: number,
): { items: EmployeeRecord[]; total: number } {
  const keyword = filter.keyword?.trim().toLowerCase()
  const matched = rows
    .filter(
      (row) =>
        !keyword ||
        row.account.toLowerCase().includes(keyword) ||
        row.name.toLowerCase().includes(keyword),
    )
    .filter(
      (row) =>
        !filter.status ||
        (filter.status === 'ENABLED' && row.status === '启用') ||
        (filter.status === 'DISABLED' && row.status === '停用'),
    )
  return { items: matched.slice(page * size, page * size + size), total: matched.length }
}

// ---------------------------------------------------------------------------
// 箱型 / 店铺 / 来源平台 / API Key 查询面（主数据簇接线包 2026-12-09）
//
// 后端主数据 REST（backend/README §42，契约 OMS v1.0.13 / OMP v1.0.13）落地后
// 本节补齐四面的页面记录形状与 mock 本地同源规则：校验原文与服务层逐字
// 一致（箱型撞码/引用拦截、店铺代码不可改、来源不存在/撞码），real 模式
// 页面改走 api.ts 端点函数、后端原文为最终判定，本地规则只作 mock 同语义
// 保形与前端预检。凭证口径：店铺 credentialRef 与客户 appSecret 在任何
// 回读面只出掩码/长度，本地记录亦不持有明文（见 StoreRecord / ApiKeyViewRecord）。
// ---------------------------------------------------------------------------

/** 本地规则结果（与 warnings.ts WarningLocalResult 同形：ok + 错误码 + 原文） */
export interface MasterDataLocalResult<T> {
  ok: boolean
  code: string | null
  message: string
  value?: T
}

function localOk<T>(message: string, value: T): MasterDataLocalResult<T> {
  return { ok: true, code: null, message, value }
}

function localFail<T>(code: string, message: string): MasterDataLocalResult<T> {
  return { ok: false, code, message }
}

// --- 箱型（TC-WP02-008） ------------------------------------------------------

export interface BoxTypeRecord {
  id: string
  customerCode: string
  /** 箱条码，客户内唯一 */
  barcode: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
  /** 已被入库单引用（条码字符串引用）：删除拦截、原文与后端 SPI 口径一致 */
  referenced?: boolean
}

export const MOCK_BOX_TYPES: BoxTypeRecord[] = [
  {
    id: 'bt1',
    customerCode: '5PAE001',
    barcode: 'MUSEBOX-001',
    name: 'MUSETEST标准箱',
    lengthCm: 40,
    widthCm: 30,
    heightCm: 20,
    weightKg: 0.5,
    referenced: true,
  },
  {
    id: 'bt2',
    customerCode: '5PAE001',
    barcode: 'MUSEBOX-002',
    name: 'MUSETEST大箱',
    lengthCm: 60,
    widthCm: 40,
    heightCm: 40,
    weightKg: 0.9,
  },
  {
    id: 'bt3',
    customerCode: '5PAE002',
    barcode: 'MUSEBOX-EU-001',
    name: 'MUSETEST欧洲箱',
    lengthCm: 35,
    widthCm: 25,
    heightCm: 15,
    weightKg: 0.4,
  },
]

export interface BoxTypeInput {
  barcode: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
}

/** 建箱型本地规则（与 BoxTypeService 同口径）：条码客户内唯一，撞码回 DUPLICATE_CODE 原文 */
export function createBoxTypeLocal(
  rows: BoxTypeRecord[],
  customerCode: string,
  input: BoxTypeInput,
  nextId: string,
): MasterDataLocalResult<BoxTypeRecord> {
  if (rows.some((r) => r.customerCode === customerCode && r.barcode === input.barcode)) {
    return localFail('DUPLICATE_CODE', `箱条码在该客户内已存在: ${input.barcode}`)
  }
  const record: BoxTypeRecord = { id: nextId, customerCode, ...input }
  return localOk('箱型已创建', record)
}

/** 改箱型本地规则：不属该客户回 NOT_FOUND；改条码撞同客户已有同口径 409 */
export function updateBoxTypeLocal(
  rows: BoxTypeRecord[],
  id: string,
  customerCode: string,
  patch: BoxTypeInput,
): MasterDataLocalResult<BoxTypeRecord> {
  const existing = rows.find((r) => r.id === id)
  if (!existing || existing.customerCode !== customerCode) {
    return localFail('NOT_FOUND', `箱型不存在: ${id}`)
  }
  if (
    patch.barcode !== existing.barcode &&
    rows.some((r) => r.customerCode === customerCode && r.barcode === patch.barcode)
  ) {
    return localFail('DUPLICATE_CODE', `箱条码在该客户内已存在: ${patch.barcode}`)
  }
  return localOk('箱型已保存', { ...existing, ...patch })
}

/** 删箱型本地规则：被入库单引用（条码留痕）回引用拦截原文（backend §46 SPI 口径） */
export function deleteBoxTypeLocal(
  rows: BoxTypeRecord[],
  id: string,
  customerCode: string,
): MasterDataLocalResult<true> {
  const existing = rows.find((r) => r.id === id)
  if (!existing || existing.customerCode !== customerCode) {
    return localFail('NOT_FOUND', `箱型不存在: ${id}`)
  }
  if (existing.referenced) {
    return localFail('VALIDATION_FAILED', `箱型已被入库单引用，不可删除: ${existing.barcode}`)
  }
  return localOk('箱型已删除', true)
}

// --- 来源平台 / ERP（TC-WP01-016 / TC-WP02-010 来源段） -----------------------

export type SourceTypeCode = 'PLATFORM' | 'ERP'

export interface SourcePlatformRecord {
  id: string
  /** 来源代码，租户内唯一 */
  code: string
  name: string
  sourceType: SourceTypeCode
  adapterId: string | null
  /** 是否支持授权接入 */
  authorizable: boolean
}

export const MOCK_SOURCE_PLATFORMS: SourcePlatformRecord[] = [
  {
    id: 'sp1',
    code: 'AMAZON',
    name: '亚马逊',
    sourceType: 'PLATFORM',
    adapterId: 'amazon-sp',
    authorizable: true,
  },
  {
    id: 'sp2',
    code: 'SHOPIFY',
    name: 'Shopify',
    sourceType: 'PLATFORM',
    adapterId: 'shopify',
    authorizable: true,
  },
  {
    id: 'sp3',
    code: 'TIKTOK',
    name: 'TikTok Shop',
    sourceType: 'PLATFORM',
    adapterId: 'tiktok-shop',
    authorizable: true,
  },
  {
    id: 'sp4',
    code: 'GENERIC_ERP',
    name: '通用 ERP',
    sourceType: 'ERP',
    adapterId: null,
    authorizable: false,
  },
]

/** 建来源本地规则（与 StoreService.createSource 同口径）：代码租户内唯一 */
export function createSourcePlatformLocal(
  rows: SourcePlatformRecord[],
  input: Omit<SourcePlatformRecord, 'id'>,
  nextId: string,
): MasterDataLocalResult<SourcePlatformRecord> {
  if (rows.some((r) => r.code === input.code)) {
    return localFail('DUPLICATE_CODE', `来源代码已存在: ${input.code}`)
  }
  return localOk('来源已创建', { id: nextId, ...input })
}

// --- 店铺（TC-WP02-010） -------------------------------------------------------

export type StoreAuthStatus = 'UNAUTHORIZED' | 'AUTHORIZED' | 'EXPIRED'
export type StoreSyncStatus = 'ENABLED' | 'PAUSED'

export const STORE_AUTH_STATUS_LABELS: Record<StoreAuthStatus, string> = {
  UNAUTHORIZED: '未授权',
  AUTHORIZED: '已授权',
  EXPIRED: '授权过期',
}

export const STORE_SYNC_STATUS_LABELS: Record<StoreSyncStatus, string> = {
  ENABLED: '同步开启',
  PAUSED: '同步暂停',
}

export interface StoreRecord {
  id: string
  customerCode: string
  /** 来源代码（平台/ERP 维度，须为已建来源） */
  sourceCode: string
  /** ★ 店铺代码，创建后不可改 */
  shopCode: string
  name: string
  siteRegion: string | null
  authStatus: StoreAuthStatus
  syncStatus: StoreSyncStatus
  connectionId: string | null
  /** 凭证引用掩码（**** + 末 4 位）；回读面只出掩码，明文引用不出本地记录 */
  credentialRefMasked: string | null
  credentialRefPresent: boolean
  extAttrs: Record<string, string>
  inventorySyncEnabled: boolean
}

export const MOCK_STORES: StoreRecord[] = [
  {
    id: 'st1',
    customerCode: '5PAE001',
    sourceCode: 'AMAZON',
    shopCode: 'MUSE-SHOP-US',
    name: 'MUSETEST美国站店铺',
    siteRegion: 'US',
    authStatus: 'AUTHORIZED',
    syncStatus: 'ENABLED',
    connectionId: 'conn-demo-001',
    credentialRefMasked: '****1234',
    credentialRefPresent: true,
    extAttrs: {},
    inventorySyncEnabled: false,
  },
  {
    id: 'st2',
    customerCode: '5PAE001',
    sourceCode: 'SHOPIFY',
    shopCode: 'MUSE-SHOP-SHOPIFY',
    name: 'MUSETEST独立站店铺',
    siteRegion: null,
    authStatus: 'UNAUTHORIZED',
    syncStatus: 'PAUSED',
    connectionId: null,
    credentialRefMasked: null,
    credentialRefPresent: false,
    extAttrs: {},
    inventorySyncEnabled: false,
  },
]

export interface StoreCreateInput {
  sourceCode: string
  shopCode: string
  name: string
  siteRegion: string | null
  connectionId: string | null
  /** 保险库引用（只提交、不回显；本地仅落掩码与在册标记） */
  credentialRef: string | null
  inventorySyncEnabled: boolean
}

export interface StoreUpdateInput {
  shopCode: string
  name: string
  siteRegion: string | null
  authStatus: StoreAuthStatus
  syncStatus: StoreSyncStatus
  /** null = 不换引用；非空 = 换新引用（本地只落掩码） */
  credentialRef: string | null
}

/** 凭证引用掩码（与后端 StoreView 同口径：末 4 位，短引用全遮） */
export function maskCredentialRef(ref: string): string {
  return ref.length <= 4 ? '****' : `****${ref.slice(-4)}`
}

/** 建店铺本地规则（与 StoreService 同口径）：来源须已建，否则 NOT_FOUND 原文 */
export function createStoreLocal(
  sources: SourcePlatformRecord[],
  customerCode: string,
  input: StoreCreateInput,
  nextId: string,
): MasterDataLocalResult<StoreRecord> {
  if (!sources.some((s) => s.code === input.sourceCode)) {
    return localFail('NOT_FOUND', `来源不存在: ${input.sourceCode}`)
  }
  const record: StoreRecord = {
    id: nextId,
    customerCode,
    sourceCode: input.sourceCode,
    shopCode: input.shopCode,
    name: input.name,
    siteRegion: input.siteRegion,
    authStatus: 'UNAUTHORIZED',
    syncStatus: 'ENABLED',
    connectionId: input.connectionId,
    credentialRefMasked: input.credentialRef ? maskCredentialRef(input.credentialRef) : null,
    credentialRefPresent: input.credentialRef !== null && input.credentialRef !== '',
    extAttrs: {},
    inventorySyncEnabled: input.inventorySyncEnabled,
  }
  return localOk('店铺已创建', record)
}

/** 改店铺本地规则：shopCode 携带异值回 IMMUTABLE_FIELD 原文（服务层硬校验同口径） */
export function updateStoreLocal(
  stores: StoreRecord[],
  id: string,
  customerCode: string,
  patch: StoreUpdateInput,
): MasterDataLocalResult<StoreRecord> {
  const existing = stores.find((s) => s.id === id)
  if (!existing || existing.customerCode !== customerCode) {
    return localFail('NOT_FOUND', `店铺不存在: ${id}`)
  }
  if (patch.shopCode !== existing.shopCode) {
    return localFail('IMMUTABLE_FIELD', `店铺代码创建后不可改: ${existing.shopCode}`)
  }
  const next: StoreRecord = {
    ...existing,
    name: patch.name,
    siteRegion: patch.siteRegion,
    authStatus: patch.authStatus,
    syncStatus: patch.syncStatus,
    credentialRefMasked: patch.credentialRef
      ? maskCredentialRef(patch.credentialRef)
      : existing.credentialRefMasked,
    credentialRefPresent: patch.credentialRef ? true : existing.credentialRefPresent,
  }
  return localOk('店铺已保存', next)
}

// --- 客户 API Key 查询面（TC-WP02-002） ----------------------------------------

/**
 * API Key 回读视图（与后端 ApiKeyView 同形）：appKey 为公开标识可全文；
 * appSecret 只回长度 + 固定掩码，本地视图亦不含原文任何片段。
 */
export interface ApiKeyViewRecord {
  id: string
  customerCode: string
  appKey: string
  appSecretLength: number
  appSecretMasked: string
  remark: string
  createdAt: string
  createdBy: string
}

/** 本地视图组装：由 mock 凭证种子派生长度与固定掩码（原文只在种子内、永不进视图） */
export function apiKeyViewsLocal(customerCode: string): ApiKeyViewRecord[] {
  return MOCK_API_CREDENTIALS.filter((c) => c.customerCode === customerCode).map((c, idx) => ({
    id: `ak-${idx + 1}`,
    customerCode: c.customerCode,
    appKey: c.appKey,
    appSecretLength: c.appSecret.length,
    appSecretMasked: '********',
    remark: c.remark,
    createdAt: c.createdAt,
    createdBy: c.createdBy,
  }))
}
