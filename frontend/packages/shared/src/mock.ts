/**
 * Mock 接口层 —— 后端接口未就绪期间，前端一律按规格契约消费本层，不等后端。
 * 数据口径来源：
 * - 账号模型：规格 §2.2（平台租户 / OMP·WMS 员工双权限树 / OMS 客户管理员 + 子账号）
 * - 登录与安全：规格 §8.3（停用客户在密码校验后、二次验证前被拒）
 * - 菜单结构：规格 §3 三端功能清单（权限树全量 418/509/348 节点为后端建模范围，
 * 本层只给菜单级骨架，即第 0 波渲染所需）
 * - 子账号数据范围：规格 §8.2（仓库权限只收窄数据口径）
 * - F5 定案：子账号个人中心回显联系方式，不回显主账号。
 */

import { collectMenuCodes, filterMenus, type MenuNode } from './permissions'

export type AppId = 'omp' | 'oms' | 'wms'

export interface UserProfile {
  account: string
  displayName: string
  email: string
  phone: string
  roleName: string
  accountType: 'employee' | 'customer_admin' | 'customer_sub'
  customerCode?: string
  customerName?: string
}

export interface WarehouseOption {
  code: string
  name: string
  timeZone: string
  currency: string
}

export interface CustomerOption {
  code: string
  name: string
}

export interface LoginResult {
  token: string
  profile: UserProfile
  /** 已授予的菜单权限码（过滤后的菜单由 menus 字段直接给出） */
  permissions: string[]
  menus: MenuNode[]
  warehouses: WarehouseOption[]
  customers: CustomerOption[]
}

interface MockAccount {
  app: AppId
  username: string
  /** Mock 专用密码，仅用于本地演示，非真实凭证 */
  password: string
  profile: UserProfile
  /** '*' 表示该端全部菜单；否则为权限码清单 */
  grants: '*' | string[]
  warehouses: WarehouseOption[]
  customers?: CustomerOption[]
  /** 客户被停用：密码校验通过后拒绝登录（§8.3） */
  disabled?: boolean
}

export const MOCK_WAREHOUSES: Record<string, WarehouseOption> = {
  MUSEZIYING: {
    code: 'MUSEZIYING',
    name: 'MUSETEST自营仓',
    timeZone: 'America/Los_Angeles',
    currency: 'USD',
  },
  MUSEDAILI: {
    code: 'MUSEDAILI',
    name: 'MUSETEST代理仓',
    timeZone: 'America/Los_Angeles',
    currency: 'USD',
  },
  MUSEEU01: {
    code: 'MUSEEU01',
    name: 'MUSETEST欧洲仓',
    timeZone: 'Europe/Berlin',
    currency: 'EUR',
  },
}

/** §3.1 OMP 菜单骨架 */
export const OMP_MENUS: MenuNode[] = [
  { code: 'omp.dashboard', title: '首页看板', path: '/home' },
  {
    code: 'omp.customer',
    title: '客户管理',
    children: [
      { code: 'omp.customer.list', title: '客户列表', path: '/customer/list' },
      { code: 'omp.customer.credit', title: '授信与余额', path: '/customer/credit' },
    ],
  },
  { code: 'omp.recharge', title: '充值审核', path: '/recharge' },
  {
    code: 'omp.global-orders',
    title: '全局订单',
    children: [
      { code: 'omp.global-orders.inbound', title: '入库单', path: '/orders/inbound' },
      { code: 'omp.global-orders.outbound', title: '一件代发出库', path: '/orders/outbound' },
      { code: 'omp.global-orders.returns', title: '退件', path: '/orders/returns' },
      { code: 'omp.global-orders.transshipment', title: '转运', path: '/orders/transshipment' },
      { code: 'omp.global-orders.claims', title: '入库认领', path: '/orders/claims' },
      { code: 'omp.global-orders.workorders', title: '工单', path: '/orders/workorders' },
    ],
  },
  { code: 'omp.product', title: '产品管理', path: '/product' },
  {
    code: 'omp.logistics',
    title: '物流管理',
    children: [
      { code: 'omp.logistics.carriers', title: '物流商账号', path: '/logistics/carriers' },
      { code: 'omp.logistics.channels', title: '物流渠道', path: '/logistics/channels' },
      { code: 'omp.logistics.routing', title: '物流优选', path: '/logistics/routing' },
    ],
  },
  {
    code: 'omp.warehouse',
    title: '仓库管理',
    children: [
      { code: 'omp.warehouse.list', title: '仓库列表', path: '/warehouse/list' },
      { code: 'omp.warehouse.locations', title: '库区/库位', path: '/warehouse/locations' },
    ],
  },
  {
    code: 'omp.freight-setup',
    title: '运费设置',
    children: [
      { code: 'omp.freight-setup.fuel', title: '燃油规则', path: '/freight/fuel' },
      { code: 'omp.freight-setup.zones', title: '分区方案', path: '/freight/zones' },
      { code: 'omp.freight-setup.surcharges', title: '附加费规则', path: '/freight/surcharges' },
      { code: 'omp.freight-setup.templates', title: '运费模板', path: '/freight/templates' },
    ],
  },
  {
    code: 'omp.pricing',
    title: '报价设置',
    children: [
      { code: 'omp.pricing.freight', title: '物流费', path: '/pricing/freight' },
      { code: 'omp.pricing.fees', title: '操作费', path: '/pricing/fees' },
      { code: 'omp.pricing.rent', title: '仓租费', path: '/pricing/rent' },
      { code: 'omp.pricing.plans', title: '总报价方案', path: '/pricing/plans' },
      { code: 'omp.pricing.value-added', title: '增值服务', path: '/pricing/value-added' },
    ],
  },
  {
    code: 'omp.finance',
    title: '财务结算',
    children: [
      { code: 'omp.finance.fee-documents', title: '费用单', path: '/finance/fee-documents' },
      { code: 'omp.finance.bills', title: '应收账单', path: '/finance/bills' },
      { code: 'omp.finance.cost', title: '成本对账', path: '/finance/cost' },
    ],
  },
  {
    code: 'omp.accounts',
    title: '账号权限',
    children: [
      { code: 'omp.accounts.employees', title: '员工账号', path: '/accounts/employees' },
      { code: 'omp.accounts.roles', title: '角色管理', path: '/accounts/roles' },
    ],
  },
  {
    code: 'omp.system',
    title: '系统设置',
    children: [
      { code: 'omp.system.print-templates', title: '打印模板', path: '/system/print-templates' },
      { code: 'omp.system.exchange-rates', title: '汇率管理', path: '/system/exchange-rates' },
      { code: 'omp.system.notices', title: '预警/公告', path: '/system/notices' },
    ],
  },
  {
    code: 'omp.tools',
    title: '工具模块',
    children: [
      { code: 'omp.tools.trial', title: '费用试算', path: '/tools/trial' },
      { code: 'omp.tools.tasks', title: '任务中心', path: '/tools/tasks' },
    ],
  },
]

/** §3.2 OMS 菜单骨架 */
export const OMS_MENUS: MenuNode[] = [
  { code: 'oms.home', title: '首页', path: '/home' },
  {
    code: 'oms.platform-orders',
    title: '平台订单',
    children: [
      { code: 'oms.platform-orders.stores', title: '店铺授权', path: '/platform/stores' },
      { code: 'oms.platform-orders.orders', title: '平台订单', path: '/platform/orders' },
      { code: 'oms.platform-orders.rules', title: '订单规则', path: '/platform/rules' },
    ],
  },
  { code: 'oms.online-products', title: '在线商品', path: '/online-products' },
  {
    code: 'oms.warehouse-service',
    title: '仓储服务',
    children: [
      { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
      { code: 'oms.warehouse-service.outbound', title: '一件代发出库', path: '/service/outbound' },
      { code: 'oms.warehouse-service.stocking', title: '备货中转', path: '/service/stocking' },
      { code: 'oms.warehouse-service.defective', title: '次品处理', path: '/service/defective' },
      { code: 'oms.warehouse-service.claims', title: '入库认领', path: '/service/claims' },
      { code: 'oms.warehouse-service.workorders', title: '工单', path: '/service/workorders' },
    ],
  },
  { code: 'oms.returns', title: '退件', path: '/returns' },
  { code: 'oms.transshipment', title: '转运', path: '/transshipment' },
  { code: 'oms.fba-returns', title: 'FBA 退货', path: '/fba-returns' },
  {
    code: 'oms.inventory',
    title: '库存',
    children: [
      { code: 'oms.inventory.products', title: '产品库存', path: '/inventory/products' },
      { code: 'oms.inventory.returns', title: '退货库存', path: '/inventory/returns' },
      { code: 'oms.inventory.analysis', title: '库存分析', path: '/inventory/analysis' },
      { code: 'oms.inventory.aging', title: '库龄分析', path: '/inventory/aging' },
    ],
  },
  { code: 'oms.products', title: '产品管理', path: '/products' },
  { code: 'oms.statistics', title: '统计分析', path: '/statistics' },
  {
    code: 'oms.account',
    title: '我的账户',
    children: [
      { code: 'oms.account.assets', title: '账户资产', path: '/account/assets' },
      { code: 'oms.account.bills', title: '账单', path: '/account/bills' },
      { code: 'oms.account.recharge', title: '充值', path: '/account/recharge' },
    ],
  },
  {
    code: 'oms.system',
    title: '系统设置',
    children: [
      { code: 'oms.system.accounts', title: '账号管理', path: '/system/accounts' },
      { code: 'oms.system.platform-auth', title: '平台授权', path: '/system/platform-auth' },
      { code: 'oms.system.address-book', title: '地址簿', path: '/system/address-book' },
      { code: 'oms.system.api-info', title: 'API 信息', path: '/system/api-info' },
    ],
  },
]

/** §3.3 WMS 菜单骨架 */
export const WMS_MENUS: MenuNode[] = [
  { code: 'wms.home', title: '首页', path: '/home' },
  {
    code: 'wms.master-data',
    title: '基础数据',
    children: [
      { code: 'wms.master-data.zones', title: '库区', path: '/master/zones' },
      { code: 'wms.master-data.locations', title: '库位', path: '/master/locations' },
      { code: 'wms.master-data.products', title: '产品主数据', path: '/master/products' },
    ],
  },
  {
    code: 'wms.inbound',
    title: '入库',
    children: [
      { code: 'wms.inbound.arrival-scan', title: '到仓扫描', path: '/inbound/arrival-scan' },
      { code: 'wms.inbound.receiving', title: '收货', path: '/inbound/receiving' },
      { code: 'wms.inbound.new-product', title: '新品维护', path: '/inbound/new-product' },
      { code: 'wms.inbound.putaway', title: '上架', path: '/inbound/putaway' },
    ],
  },
  {
    code: 'wms.outbound',
    title: '出库',
    children: [
      { code: 'wms.outbound.pending', title: '一件代发待处理', path: '/outbound/pending' },
      { code: 'wms.outbound.waves', title: '波次管理', path: '/outbound/waves' },
      { code: 'wms.outbound.picking', title: '拣货', path: '/outbound/picking' },
      { code: 'wms.outbound.review', title: '复核/验货', path: '/outbound/review' },
      { code: 'wms.outbound.quick', title: '快捷出库', path: '/outbound/quick' },
      { code: 'wms.outbound.interception', title: '截单处理', path: '/outbound/interception' },
      { code: 'wms.outbound.exceptions', title: '异常件处理', path: '/outbound/exceptions' },
      { code: 'wms.outbound.relabel', title: '换单工作台', path: '/outbound/relabel' },
    ],
  },
  {
    code: 'wms.returns',
    title: '退件',
    children: [
      { code: 'wms.returns.receiving', title: '收货', path: '/returns/receiving' },
      { code: 'wms.returns.counting', title: '清点', path: '/returns/counting' },
      { code: 'wms.returns.putaway', title: '上架', path: '/returns/putaway' },
    ],
  },
  { code: 'wms.transshipment', title: '转运', path: '/transshipment' },
  {
    code: 'wms.internal',
    title: '库内',
    children: [
      { code: 'wms.internal.stock', title: '库存查询', path: '/internal/stock' },
      { code: 'wms.internal.transfer', title: '移库', path: '/internal/transfer' },
      { code: 'wms.internal.counting', title: '盘点', path: '/internal/counting' },
      { code: 'wms.internal.adjustment', title: '库存调整', path: '/internal/adjustment' },
      { code: 'wms.internal.destroy', title: '销毁', path: '/internal/destroy' },
    ],
  },
  {
    code: 'wms.reports',
    title: '报表',
    children: [
      { code: 'wms.reports.outbound', title: '出库记录', path: '/reports/outbound' },
      { code: 'wms.reports.stock', title: '库存报表', path: '/reports/stock' },
    ],
  },
  { code: 'wms.settings', title: '设置', path: '/settings' },
]

export const APP_MENUS: Record<AppId, MenuNode[]> = {
  omp: OMP_MENUS,
  oms: OMS_MENUS,
  wms: WMS_MENUS,
}

const ALL_WAREHOUSES = [
  MOCK_WAREHOUSES.MUSEZIYING,
  MOCK_WAREHOUSES.MUSEDAILI,
  MOCK_WAREHOUSES.MUSEEU01,
]

export const MOCK_ACCOUNTS: MockAccount[] = [
  {
    app: 'omp',
    username: 'admin',
    password: 'mock1234',
    profile: {
      account: 'admin',
      displayName: '平台管理员',
      email: 'admin@fleexspace.example',
      phone: '13800000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    grants: '*',
    warehouses: ALL_WAREHOUSES,
    customers: [
      { code: '5PAE001', name: 'MUSETEST客户' },
      { code: '5PAE002', name: 'MUSETEST-EUR客户' },
      { code: '5PAE003', name: 'MUSETEST-JDT客户' },
    ],
  },
  {
    app: 'omp',
    username: 'omp.ops',
    password: 'mock1234',
    profile: {
      account: 'omp.ops',
      displayName: '运营专员',
      email: 'ops@fleexspace.example',
      phone: '13800000001',
      roleName: '运营专员',
      accountType: 'employee',
    },
    grants: [
      'omp.dashboard',
      'omp.customer.list',
      'omp.global-orders.inbound',
      'omp.global-orders.outbound',
      'omp.global-orders.returns',
      'omp.finance.fee-documents',
      'omp.tools.tasks',
    ],
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING],
    customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
  },
  {
    app: 'oms',
    username: 'musetest',
    password: 'mock1234',
    profile: {
      account: 'musetest',
      displayName: 'MUSETEST客户管理员',
      email: 'musetest@example.com',
      phone: '13800000000',
      roleName: '客户管理员',
      accountType: 'customer_admin',
      customerCode: '5PAE001',
      customerName: 'MUSETEST客户',
    },
    grants: '*',
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING, MOCK_WAREHOUSES.MUSEEU01],
  },
  {
    app: 'oms',
    username: 'musetestsub01',
    password: 'mock1234',
    profile: {
      account: 'musetestsub01',
      displayName: 'MUSETEST子账号01',
      // F5 定案：个人中心回显子账号联系方式（与主账号 musetest@example.com 不同）
      email: 'sub01@musetest.example',
      phone: '13900000001',
      roleName: 'MUSETEST子账号角色',
      accountType: 'customer_sub',
      customerCode: '5PAE001',
      customerName: 'MUSETEST客户',
    },
    grants: [
      'oms.home',
      'oms.warehouse-service.inbound',
      'oms.warehouse-service.outbound',
      'oms.warehouse-service.claims',
      'oms.inventory.products',
      'oms.products',
    ],
    // §8.2：仓库权限收窄只影响数据口径——子账号仅可见自营仓
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING],
  },
  {
    app: 'oms',
    username: 'disabled01',
    password: 'mock1234',
    profile: {
      account: 'disabled01',
      displayName: '已停用客户管理员',
      email: 'disabled@example.com',
      phone: '13800000009',
      roleName: '客户管理员',
      accountType: 'customer_admin',
      customerCode: '5PAE009',
      customerName: 'MUSETEST停用客户',
    },
    grants: '*',
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING],
    disabled: true,
  },
  {
    app: 'wms',
    username: 'musetestwms',
    password: 'mock1234',
    profile: {
      account: 'musetestwms',
      displayName: '仓库员工',
      email: 'wms@fleexspace.example',
      phone: '13800000002',
      roleName: 'MUSETEST角色',
      accountType: 'employee',
    },
    grants: '*',
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING],
  },
  {
    app: 'wms',
    username: 'wms.picker',
    password: 'mock1234',
    profile: {
      account: 'wms.picker',
      displayName: '拣货员',
      email: 'picker@fleexspace.example',
      phone: '13800000003',
      roleName: '拣货角色',
      accountType: 'employee',
    },
    grants: [
      'wms.home',
      'wms.inbound.receiving',
      'wms.inbound.putaway',
      'wms.outbound.pending',
      'wms.outbound.picking',
      'wms.outbound.quick',
    ],
    warehouses: [MOCK_WAREHOUSES.MUSEZIYING],
  },
]

/**
 * Mock 登录。错误口径（§8.3）：
 * - 账号不存在或密码错误 →「账号或密码不正确」
 * - 密码校验通过但客户已停用 →「账号已经被停用，请联系WMS管理员」
 */
export async function mockLogin(
  app: AppId,
  username: string,
  password: string,
): Promise<LoginResult> {
  const account = MOCK_ACCOUNTS.find((a) => a.app === app && a.username === username)
  if (!account || account.password !== password) {
    throw new Error('账号或密码不正确')
  }
  if (account.disabled) {
    throw new Error('账号已经被停用，请联系WMS管理员')
  }
  const allMenus = APP_MENUS[app]
  const grantedCodes = account.grants === '*' ? collectMenuCodes(allMenus) : [...account.grants]
  const menus = filterMenus(allMenus, new Set(grantedCodes))
  return {
    token: `mock-token-${app}-${username}`,
    profile: account.profile,
    permissions: grantedCodes,
    menus,
    warehouses: account.warehouses,
    customers: account.customers ?? [],
  }
}
