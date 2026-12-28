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

import {
  collectMenuCodes,
  filterMenus,
  type MenuNode,
  type PageEntryVisibility,
} from './permissions'
import { catalogCodeCovers, MENU_CATALOG_CODES } from './menu-catalog'
import { menuNodesFromDto, type AuthMenusDto, type EmployeeMeDto, type OmsMeDto } from './api'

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
  /**
   * 所属客户数值 ID（real 装配由 /me 的 customer.id 透传，D-50-01 首页
   * real 供数用；mock 演示装配不带——按 customerId 调真实端点的页面在
   * mock 模式走本地演示口径，real 模式以本字段为客户 ID 真源，
   * 为 A23 会话上下文真源）。
   */
  customerId?: number
}

export interface WarehouseOption {
  /**
   * 服务端仓库数字 ID（real 装配由 /me 下发的 MeWarehouseDto.id 透传；
   * mock 演示装配不带——按仓库维度调真实端点的页面在 mock 模式以页面
   * 本地演示口径映射代码 → ID，real 模式以本字段为当前仓 ID 真源）。
   */
  id?: number
  code: string
  name: string
  timeZone: string
  currency: string
}

export interface CustomerOption {
  /** 服务端客户数字 ID（real 装配由 /me 下发的 MeCustomerDto.id 透传，A23 当前客户真源；mock 不带） */
  id?: number
  code: string
  name: string
}

export interface LoginResult {
  token: string
  profile: UserProfile
  /** 已授予的菜单权限码（过滤后的菜单由 menus 字段直接给出） */
  permissions: string[]
  menus: MenuNode[]
  /** 页内入口键可见性（real 由 /auth/menus 下发、mock 由本地装配同语义生成） */
  pageEntries: PageEntryVisibility[]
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

/**
 * §3.1 OMP 菜单骨架（菜单口径：一级 14 / 二级 48）
 * 2026-12-06 按 QA 第 4 轮 S3-4 差额复核的权威枚举对齐（《OMP二级菜单差额复核.md》，
 * 主证＝开发文档 §15.1 实测菜单树）：此前按 §3.1 散文表字面实现，净差 −3 实为
 * 漏 8 个实测节点 + 多算 5 个非菜单节点的双向偏差，本轮逐项对齐——
 * 补分类管理/序列号管理/全局设置/代理设置/ERP授权/预警消息，合并节点「预警/公告/品牌」
 * 拆回公告/品牌/预警设置 3 项；撤增值服务（操作费页内页签）、入库单/转运（散文功能词）、
 * 库区/库位（WMS 基础数据）；仓库列表恢复独立一级页。规格侧枚举落表走补丁单 P0003（待批），
 * 本实现先行按实测对齐（总控定）。序列号管理为实测 A 单证项，先按套餐锁占位计入，
 * 其 OMP 归属待下次领星窗口核对（复核文件第五节 (c)）。
 * 🔒 套餐锁项（locked）：序列号管理、公告设置、品牌设置、预警设置——菜单可见 + 锁定标记。
 */
export const OMP_MENUS: MenuNode[] = [
  { code: 'omp.dashboard', title: '首页', path: '/home' },
  {
    code: 'omp.customer',
    title: '客户管理',
    children: [
      { code: 'omp.customer.list', title: '客户列表', path: '/customer/list' },
      { code: 'omp.customer.recharge-audit', title: '充值审核', path: '/customer/recharge-audit' },
    ],
  },
  {
    code: 'omp.global-orders',
    title: '全局订单',
    children: [
      { code: 'omp.global-orders.arrival', title: '到货通知单', path: '/orders/arrival' },
      { code: 'omp.global-orders.outbound', title: '一件代发出库', path: '/orders/outbound' },
      { code: 'omp.global-orders.stocking', title: '备货中转出库', path: '/orders/stocking' },
      { code: 'omp.global-orders.returns', title: '退件', path: '/orders/returns' },
      { code: 'omp.global-orders.claims', title: '入库认领', path: '/orders/claims' },
      { code: 'omp.global-orders.workorders', title: '工单', path: '/orders/workorders' },
    ],
  },
  {
    code: 'omp.global-inventory',
    title: '全局库存',
    children: [
      { code: 'omp.global-inventory.products', title: '产品库存', path: '/inventory/products' },
      { code: 'omp.global-inventory.boxes', title: '箱库存', path: '/inventory/boxes' },
      { code: 'omp.global-inventory.returns', title: '退货库存', path: '/inventory/returns' },
    ],
  },
  {
    code: 'omp.product',
    title: '产品管理',
    children: [
      { code: 'omp.product.review', title: '产品审核', path: '/product/review' },
      { code: 'omp.product.categories', title: '分类管理', path: '/product/categories' },
      {
        code: 'omp.product.serial-numbers',
        title: '序列号管理',
        path: '/product/serial-numbers',
        locked: true,
      },
    ],
  },
  {
    code: 'omp.logistics',
    title: '物流管理',
    children: [
      { code: 'omp.logistics.carriers', title: '物流商账号', path: '/logistics/carriers' },
      { code: 'omp.logistics.channels', title: '物流渠道列表', path: '/logistics/channels' },
      { code: 'omp.logistics.routing', title: '物流优选', path: '/logistics/routing' },
    ],
  },
  { code: 'omp.warehouse', title: '仓库列表', path: '/warehouse/list' },
  {
    code: 'omp.freight-setup',
    title: '运费设置',
    children: [
      { code: 'omp.freight-setup.fuel', title: '燃油规则', path: '/freight/fuel' },
      { code: 'omp.freight-setup.zones', title: '分区规则', path: '/freight/zones' },
      { code: 'omp.freight-setup.surcharges', title: '附加费规则', path: '/freight/surcharges' },
      { code: 'omp.freight-setup.templates', title: '物流费模板', path: '/freight/templates' },
    ],
  },
  {
    code: 'omp.pricing',
    title: '报价设置',
    children: [
      { code: 'omp.pricing.freight', title: '物流费', path: '/pricing/freight' },
      { code: 'omp.pricing.fees', title: '操作费', path: '/pricing/fees' },
      { code: 'omp.pricing.rent', title: '仓租费', path: '/pricing/rent', hidden: true }, // D0019 B14 锁藏：不展示、权限节点保留
      { code: 'omp.pricing.plans', title: '总报价方案', path: '/pricing/plans' },
    ],
  },
  {
    code: 'omp.finance',
    title: '财务结算',
    children: [
      { code: 'omp.finance.fee-documents', title: '业务费用', path: '/finance/fee-documents' },
      { code: 'omp.finance.bills', title: '应收账单', path: '/finance/bills' },
      { code: 'omp.finance.cost', title: '成本对账', path: '/finance/cost' },
      { code: 'omp.finance.bill-templates', title: '账单模版', path: '/finance/bill-templates' },
    ],
  },
  {
    code: 'omp.statistics',
    title: '统计分析',
    children: [
      { code: 'omp.statistics.inventory', title: '库存分析', path: '/statistics/inventory' },
      { code: 'omp.statistics.aging', title: '库龄分析', path: '/statistics/aging' },
      { code: 'omp.statistics.logistics', title: '物流分析', path: '/statistics/logistics' },
    ],
  },
  {
    code: 'omp.accounts',
    title: '账号权限',
    children: [
      { code: 'omp.accounts.employees', title: '账号列表', path: '/accounts/employees' },
      { code: 'omp.accounts.roles', title: '角色管理', path: '/accounts/roles' },
    ],
  },
  {
    code: 'omp.system',
    title: '系统设置',
    children: [
      { code: 'omp.system.global', title: '全局设置', path: '/system/global' },
      {
        code: 'omp.system.print-templates',
        title: '打印模板',
        path: '/system/print-templates',
        hidden: true,
      }, // D0017 B1 锁藏：不展示、权限节点保留
      {
        // 公告模块已落地（P0010 入规格 §10.4、契约 OMP v1.0.22）：套餐锁定
        // 形态解除，节点按权限授予正常可见（公告前端接线包 2026-12-10，
        // 同预警设置解除锁定先例；后端菜单种子与基线夹具同轮同步）
        code: 'omp.system.announcements',
        title: '公告设置',
        path: '/system/announcements',
      },
      { code: 'omp.system.branding', title: '品牌设置', path: '/system/branding', locked: true },
      { code: 'omp.system.agents', title: '代理设置', path: '/system/agents' },
      { code: 'omp.system.erp-auth', title: 'ERP授权', path: '/system/erp-auth' },
      {
        // 预警规则模块已落地（P0009 入规格 §10.3、契约 OMP v1.0.16）：
        // 套餐锁定形态解除，节点按权限授予正常可见（前端预警包 2026-12-08）
        code: 'omp.system.alert-settings',
        title: '预警设置',
        path: '/system/alert-settings',
      },
      { code: 'omp.system.alert-messages', title: '预警消息', path: '/system/alert-messages' },
      { code: 'omp.system.payment-accounts', title: '收款账号', path: '/system/payment-accounts' },
      { code: 'omp.system.exchange-rates', title: '汇率管理', path: '/system/exchange-rates' },
      // 深挖三十九轮：PDA设备管理菜单行（↔ OMP-7.12，后端 menu-catalog 同步）
      { code: 'omp.system.pda-devices', title: 'PDA设备管理', path: '/tools/pda-devices' },
    ],
  },
  {
    code: 'omp.tools',
    title: '工具模块',
    children: [
      { code: 'omp.tools.trial', title: '费用试算', path: '/tools/trial' },
      { code: 'omp.tools.push-records', title: '接口推送记录', path: '/tools/push-records' },
      { code: 'omp.tools.zone-test', title: '测试物流费分区', path: '/tools/zone-test' },
      { code: 'omp.tools.tasks', title: '任务中心', path: '/tools/tasks' },
    ],
  },
]

/**
 * §3.2 OMS 菜单骨架（菜单口径：一级 12 / 二级 33）
 * 第 1 波按复核第 2 片并入后的 §3.2 校准（2026-12-06）：
 * 系统设置补齐实测 9 项（F8）；库存行改回实测 7 个二级（综合库存 + 三种库龄），
 * 库存分析/库龄分析归位「统计分析」；API 信息在头像菜单，不入系统设置。
 */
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
  {
    code: 'oms.fba-returns',
    title: 'FBA 退货',
    children: [
      { code: 'oms.fba-returns.inbound', title: '退货入库', path: '/fba/inbound' },
      { code: 'oms.fba-returns.relabel', title: '换标服务', path: '/fba/relabel' },
      { code: 'oms.fba-returns.outbound', title: '退货出库', path: '/fba/outbound' },
    ],
  },
  {
    code: 'oms.inventory',
    title: '库存',
    children: [
      { code: 'oms.inventory.products', title: '产品库存', path: '/inventory/products' },
      { code: 'oms.inventory.boxes', title: '箱库存', path: '/inventory/boxes' },
      { code: 'oms.inventory.returns', title: '退货库存', path: '/inventory/returns' },
      { code: 'oms.inventory.combined', title: '综合库存', path: '/inventory/combined' },
      { code: 'oms.inventory.product-aging', title: '产品库龄', path: '/inventory/product-aging' },
      { code: 'oms.inventory.box-aging', title: '箱库龄', path: '/inventory/box-aging' },
      { code: 'oms.inventory.return-aging', title: '退货库龄', path: '/inventory/return-aging' },
    ],
  },
  { code: 'oms.products', title: '产品管理', path: '/products' },
  {
    code: 'oms.statistics',
    title: '统计分析',
    children: [
      { code: 'oms.statistics.inventory', title: '库存分析', path: '/statistics/inventory' },
      { code: 'oms.statistics.aging', title: '库龄分析', path: '/statistics/aging' },
    ],
  },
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
      { code: 'oms.system.platform-auth', title: '平台授权', path: '/system/platform-auth' },
      { code: 'oms.system.order-rules', title: '平台订单规则', path: '/system/order-rules' },
      { code: 'oms.system.inventory-sync', title: '库存同步规则', path: '/system/inventory-sync' },
      { code: 'oms.system.product-pairing', title: '产品配对', path: '/system/product-pairing' },
      { code: 'oms.system.accounts', title: '账号管理', path: '/system/accounts' },
      { code: 'oms.system.roles', title: '角色管理', path: '/system/roles' },
      { code: 'oms.system.address-book', title: '地址簿', path: '/system/address-book' },
      { code: 'oms.system.login-log', title: '登录日志', path: '/system/login-log' },
      { code: 'oms.system.units', title: '计量单位', path: '/system/units' },
    ],
  },
]

/**
 * §3.3 WMS 菜单骨架（菜单口径：左侧一级 10 个 + 顶栏入口 1 个）
 * 第 1 波按复核第 2 片并入后的 §3.3 校准（2026-12-06）：
 * 补「工单」「FBA 退货换标」一级（F9）；出库补备货中转/二次分拣/包裹复核/称重/拆单/换标；
 * 基础数据补包材/播种墙/拣货车；报表改实测三项（人效看板/入库效率/出库效率）。
 * 「设置」不在左侧菜单：实测为顶栏入口（对应领星 /wms/system/），以 placement: 'topbar'
 * 标记、由 WMS 壳渲染到顶栏（总控裁定，规格已同步标注；QA 第 4 轮 S3-3 销项）。
 */
export const WMS_MENUS: MenuNode[] = [
  { code: 'wms.home', title: '首页', path: '/home' },
  {
    code: 'wms.master-data',
    title: '基础数据',
    children: [
      { code: 'wms.master-data.zones', title: '库区', path: '/master/zones' },
      { code: 'wms.master-data.locations', title: '库位', path: '/master/locations' },
      { code: 'wms.master-data.products', title: '产品主数据', path: '/master/products' },
      { code: 'wms.master-data.packaging', title: '包材', path: '/master/packaging' },
      { code: 'wms.master-data.walls', title: '播种墙', path: '/master/walls' },
      { code: 'wms.master-data.carts', title: '拣货车', path: '/master/carts' },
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
      { code: 'wms.outbound.stocking', title: '备货中转', path: '/outbound/stocking' },
      { code: 'wms.outbound.waves', title: '波次管理', path: '/outbound/waves' },
      { code: 'wms.outbound.picking', title: '拣货', path: '/outbound/picking' },
      { code: 'wms.outbound.sorting', title: '二次分拣', path: '/outbound/sorting' },
      { code: 'wms.outbound.review', title: '复核/验货', path: '/outbound/review' },
      { code: 'wms.outbound.package-review', title: '包裹复核', path: '/outbound/package-review' },
      { code: 'wms.outbound.weighing', title: '称重', path: '/outbound/weighing' },
      { code: 'wms.outbound.quick', title: '快捷出库', path: '/outbound/quick' },
      { code: 'wms.outbound.split', title: '拆单', path: '/outbound/split' },
      { code: 'wms.outbound.interception', title: '截单处理', path: '/outbound/interception' },
      { code: 'wms.outbound.exceptions', title: '异常件处理', path: '/outbound/exceptions' },
      {
        code: 'wms.outbound.label-swap',
        title: '换单工作台',
        path: '/outbound/label-swap',
        hidden: true,
      }, // D0017 B1 锁藏：不展示、权限节点保留
      { code: 'wms.outbound.relabel', title: '换标', path: '/outbound/relabel' },
    ],
  },
  {
    code: 'wms.returns',
    title: '退件',
    children: [
      { code: 'wms.returns.receiving', title: '收货', path: '/returns/receiving' },
      { code: 'wms.returns.counting', title: '清点', path: '/returns/counting' },
      { code: 'wms.returns.putaway', title: '上架', path: '/returns/putaway' },
      { code: 'wms.returns.defective', title: '次品处置', path: '/returns/defective' },
    ],
  },
  {
    code: 'wms.transshipment',
    title: '转运',
    children: [
      { code: 'wms.transshipment.receiving', title: '收货', path: '/transshipment/receiving' },
      { code: 'wms.transshipment.picking', title: '拣货', path: '/transshipment/picking' },
      { code: 'wms.transshipment.outbound', title: '出库', path: '/transshipment/outbound' },
    ],
  },
  { code: 'wms.workorders', title: '工单', path: '/workorders' },
  {
    code: 'wms.fba',
    title: 'FBA 退货换标',
    children: [
      { code: 'wms.fba.inbound', title: '退货入库', path: '/fba/inbound' },
      { code: 'wms.fba.relabel', title: '换标服务', path: '/fba/relabel' },
      { code: 'wms.fba.outbound', title: '退货出库', path: '/fba/outbound' },
    ],
  },
  {
    code: 'wms.internal',
    title: '库内',
    children: [
      { code: 'wms.internal.stock', title: '库存查询', path: '/internal/stock' },
      { code: 'wms.internal.transfer', title: '移库', path: '/internal/transfer' },
      { code: 'wms.internal.counting', title: '盘点', path: '/internal/counting' },
      { code: 'wms.internal.adjustment', title: '库存调整', path: '/internal/adjustment' },
      { code: 'wms.internal.destroy', title: '销毁', path: '/internal/destroy' },
      { code: 'wms.internal.disposition', title: '次品处理', path: '/internal/disposition' },
      {
        code: 'wms.internal.disposition-states',
        title: '处置状态配置',
        path: '/internal/disposition-states',
      },
    ],
  },
  {
    code: 'wms.reports',
    title: '报表',
    children: [
      { code: 'wms.reports.efficiency', title: '人效看板', path: '/reports/efficiency' },
      { code: 'wms.reports.inbound-efficiency', title: '入库效率', path: '/reports/inbound' },
      { code: 'wms.reports.outbound-efficiency', title: '出库效率', path: '/reports/outbound' },
    ],
  },
  // 设置：顶栏入口（placement: 'topbar'），不进左侧菜单；路径对应实测 /wms/system/
  { code: 'wms.settings', title: '设置', path: '/system', placement: 'topbar' },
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
      'omp.global-orders.arrival',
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
 * mock 模式页内入口键可见性（与后端 MenuCatalog.pageEntryVisibilities 同语义）：
 * 入口键 = 对应表中属本端、且不在本端菜单树内的键（现行仅 OMP 3 个）；可见性按
 * 叶子口径判定——mock 授权是菜单码，先经对应表译为目录码集（'*' 全量直通），
 * 再判授权集含入口键本身（自由字符串兼容）或与入口目录码同链覆盖；入口无目录
 * 对应码时恒可见。
 */
function mockPageEntries(app: AppId, grants: '*' | string[]): PageEntryVisibility[] {
  const treeCodes = new Set(collectMenuCodes(APP_MENUS[app]))
  const codes = Object.keys(MENU_CATALOG_CODES).filter(
    (code) => code.startsWith(`${app}.`) && !treeCodes.has(code),
  )
  return codes.map((code) => {
    const catalogCode = MENU_CATALOG_CODES[code] ?? null
    let visible: boolean
    if (grants === '*' || catalogCode === null) {
      visible = true
    } else {
      const catalogSet = new Set(
        grants
          .map((g) => MENU_CATALOG_CODES[g])
          .filter((c): c is string => c !== null && c !== undefined),
      )
      visible = grants.includes(code) || catalogCodeCovers(catalogSet, catalogCode)
    }
    return { code, catalogCode, visible }
  })
}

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
    pageEntries: mockPageEntries(app, account.grants),
    warehouses: account.warehouses,
    customers: account.customers ?? [],
  }
}

/**
 * real 模式会话装配（安全轮 · 会话装配接线，2026-12-07；2026-12-09 菜单目录
 * 消费包改版）：以服务端 /auth/me + /auth/menus 双下发装配 LoginResult
 * （backend/README §22.1 / §58），无兜底保留——real 模式登录/恢复一律以服务端
 * 下发为装配真源，任一回读失败即装配失败（调用方清令牌/保留旧会话并明示，
 * 不回落本地菜单），mock 模式不走本函数。
 *
 * 口径：
 * - profile 只填 /me 可证实字段：员工端 name / roleName（联系方式不在员工装配内，
 *   置空串不臆造）；OMS 端 email / phone 为账号本人字段（F5）、customer 回所属客户；
 * - 菜单树与页内入口键可见性以 /auth/menus 下发为准（节点/锁定/排序/过滤均由
 *   后端按当前账号权限集装配，OMS 管理员全量亦由后端直通下发），前端只做 DTO →
 *   MenuNode 规范化映射（menuNodesFromDto），不再本地过滤——本地 menu-catalog.ts
 *   与 APP_MENUS 退出 real 装配路径（仅 mock 模式与基线断言在用）；
 * - warehouses / customers 用 /me 下发清单（{id, code, name, timezone}）：
 *   WarehouseOption.timeZone 消费下发 timezone 原值（D-53-02 装配消费包，
 *   退役空串置空；旧载荷缺字段防御性置空串，呈现层 §58 兜底明示）；
 *   currency 消费下发原值（D0019 B16①，旧载荷缺字段防御置空串）；permissions 原样保存目录码集。
 * 装配只是呈现层：授权边界仍在服务端各业务端点（规格 §8.2）。
 */
export function buildLoginResultFromEmployeeMe(
  me: EmployeeMeDto,
  menus: AuthMenusDto,
  token: string,
): LoginResult {
  return {
    token,
    profile: {
      account: me.account,
      displayName: me.name,
      email: '',
      phone: '',
      roleName: me.roleName ?? '',
      accountType: 'employee',
    },
    permissions: [...me.permissions],
    menus: menuNodesFromDto(menus.menus),
    pageEntries: menus.pageEntries.map((e) => ({
      code: e.code,
      catalogCode: e.catalogCode,
      visible: e.visible,
    })),
    warehouses: me.warehouses.map((w) => ({
      id: w.id,
      code: w.code,
      name: w.name,
      timeZone: w.timezone ?? '',
      currency: w.currency ?? '',
    })),
    customers: me.customers.map((c) => ({ id: c.id, code: c.code, name: c.name })),
  }
}

/** OMS 会话装配：口径同上；所属客户落 profile，仓库清单用账号有效范围。 */
export function buildLoginResultFromOmsMe(
  me: OmsMeDto,
  menus: AuthMenusDto,
  token: string,
): LoginResult {
  return {
    token,
    profile: {
      account: me.account,
      displayName: me.account,
      email: me.email ?? '',
      phone: me.phone ?? '',
      roleName: me.roleName ?? '',
      accountType: me.type === 'SUB' ? 'customer_sub' : 'customer_admin',
      customerCode: me.customer.code,
      customerName: me.customer.name,
      customerId: me.customer.id,
    },
    permissions: [...me.permissions],
    menus: menuNodesFromDto(menus.menus),
    pageEntries: menus.pageEntries.map((e) => ({
      code: e.code,
      catalogCode: e.catalogCode,
      visible: e.visible,
    })),
    warehouses: me.warehouses.map((w) => ({
      id: w.id,
      code: w.code,
      name: w.name,
      timeZone: w.timezone ?? '',
      currency: w.currency ?? '',
    })),
    customers: [],
  }
}
