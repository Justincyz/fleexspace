/**
 * 前端菜单 ↔ 后端权限目录 对应表（安全轮 · 会话装配接线，2026-12-07；
 * 2026-12-09 菜单目录消费包更新定位）。
 *
 * 定位更新（后端 §58 / 契约 OMP v1.0.19 · OMS v1.0.15 · WMS v1.0.18）：菜单↔目录
 * 映射已收归后端权威，real 模式三端壳菜单改消费 GET /api/{end}/auth/menus 下发
 * （见 api.ts 的 AuthMenusDto 与 mock.ts 的装配函数），本表退出 real 装配路径。
 * 本表保留的消费方只有：① mock 模式装配（mockLogin 的页内入口键可见性推导，
 * 与后端 MenuCatalog.pageEntryVisibilities 同语义）；② OMS 转运页建单入口门
 * 的 mock 模式腿（以 /me 权限集为据的按钮级判定；real 模式自菜单目录退役
 * 收口包起改读会话装配菜单集，本表退出该页 real 路径）；③ menu-catalog.test.ts
 * 的基线完备性断言（本地菜单树 + 本表须与后端基线夹具逐项一致）。本表数据与
 * mock.ts 三端菜单树同为后端种子的前端基线镜像，任一侧变更须同步后端
 * menu-catalog.tsv 与基线夹具（后端 MenuCatalogBaselineTest 同步守住）。
 *
 * 背景：后端 /api/{end}/auth/me 下发的 permissions 是权限目录节点码
 * （PermissionCatalog 编码 `<树>-<一级序号>[.<二级序号>[.<按钮序号>]]`，源 =
 * backend/fleex-platform/src/main/resources/permission-catalog.tsv），与前端菜单码
 * （语义码，如 omp.customer.list）分属两套代码空间——规格切片 2 复核 F6 已定论
 * 「菜单树 ≠ 权限树」。本表是呈现层对应关系：逐节点按名称/功能语义对齐目录
 * 一级/二级节点，生成方法可复核（TSV 顺序编号 + 下方逐条对应）。
 *
 * 取值口径：
 * - 字符串：该菜单节点的目录对应节点；可见性判定与服务端校验同口径
 *   （OmsReportController.assertHasStockMenu 先例）：授权集含对应节点本身、
 *   其任一子孙节点或其任一祖先节点，即视为已授予（目录码点分层级前缀判定）。
 * - 个别叶子无专属目录节点时按所属目录组节点对应（如 WMS 拣货/快捷出库 → 出库组），
 *   明细见 frontend/README §16.10 的对应说明。
 * - null：目录中无对应节点（如 OMS 首页——目录无此节点），呈现层不设门，
 *   该节点恒显示；授权边界仍在服务端各业务端点，本表不放宽任何校验。
 * - 授权集含前端菜单码本身（骨架期自由字符串角色）时同样视为已授予，
 *   与后端 expandSelection「不在目录中的自由字符串原样保留」的兼容口径一致。
 */

export const MENU_CATALOG_CODES: Record<string, string | null> = {
  'omp.dashboard': 'OMP-15',
  'omp.customer': 'OMP-1',
  'omp.customer.list': 'OMP-1.1',
  'omp.customer.recharge-audit': 'OMP-1.2',
  'omp.global-orders': 'OMP-13',
  'omp.global-orders.arrival': 'OMP-13.2',
  'omp.global-orders.outbound': 'OMP-13.1',
  'omp.global-orders.stocking': 'OMP-13.3',
  'omp.global-orders.returns': 'OMP-13.6',
  'omp.global-orders.claims': 'OMP-13.5',
  'omp.global-orders.workorders': 'OMP-13.4',
  'omp.global-inventory': 'OMP-12',
  'omp.global-inventory.products': 'OMP-12.1',
  'omp.global-inventory.boxes': 'OMP-12.2',
  'omp.global-inventory.returns': 'OMP-12.3',
  'omp.product': 'OMP-2',
  'omp.product.review': 'OMP-2.1',
  'omp.product.categories': 'OMP-2.2',
  'omp.product.serial-numbers': null,
  'omp.logistics': 'OMP-6',
  'omp.logistics.carriers': 'OMP-6.1',
  'omp.logistics.channels': 'OMP-6.2',
  'omp.logistics.routing': 'OMP-6.4',
  'omp.warehouse': 'OMP-3.1',
  'omp.freight-setup': 'OMP-8',
  'omp.freight-setup.fuel': 'OMP-8.1',
  'omp.freight-setup.zones': 'OMP-8.2',
  'omp.freight-setup.surcharges': 'OMP-6.3',
  'omp.freight-setup.templates': 'OMP-8.3',
  'omp.pricing': 'OMP-9',
  'omp.pricing.freight': 'OMP-8.4',
  'omp.pricing.fees': 'OMP-9.1',
  'omp.pricing.rent': 'OMP-9.2',
  'omp.pricing.plans': 'OMP-9.3',
  'omp.finance': 'OMP-10',
  'omp.finance.fee-documents': 'OMP-10.1',
  'omp.finance.bills': 'OMP-10.2',
  'omp.finance.cost': 'OMP-10.3',
  'omp.finance.bill-templates': 'OMP-10.4',
  'omp.statistics': 'OMP-14',
  'omp.statistics.inventory': 'OMP-14.1',
  'omp.statistics.aging': 'OMP-14.2',
  'omp.statistics.logistics': 'OMP-14.3',
  'omp.accounts': 'OMP-4',
  'omp.accounts.employees': 'OMP-4.1',
  'omp.accounts.roles': 'OMP-4.2',
  'omp.system': 'OMP-7',
  'omp.system.global': 'OMP-7.7',
  'omp.system.print-templates': 'OMP-7.9',
  'omp.system.announcements': 'OMP-7.2',
  'omp.system.branding': 'OMP-7.3',
  'omp.system.agents': 'OMP-7.5',
  'omp.system.erp-auth': 'OMP-7.6',
  // 预警设置 = 权限目录 OMP-7.4「消息推送」（前端预警包 2026-12-08 推导修正）：
  // 目录 OMP-7 二级序为 7.1 应用下载 / 7.2 公告设置 / 7.3 品牌设置 / 7.4 消息
  // 推送 / 7.5 代理设置 / 7.6 ERP授权 / 7.7 全局设置 / 7.8 预警消息 / 7.9 拣货
  // 单模板管理 / 7.10 收款账号管理 / 7.11 汇率管理；7.4 的按钮集（添加推送 /
  // 删除 / 编辑 / 搜索）恰为预警规则 CRUD——先前误挂父级 OMP-7，现按位修正。
  'omp.system.alert-settings': 'OMP-7.4',
  'omp.system.alert-messages': 'OMP-7.8',
  'omp.system.payment-accounts': 'OMP-7.10',
  'omp.system.exchange-rates': 'OMP-7.11',
  'omp.system.pda-devices': 'OMP-7.12',
  'omp.tools': 'OMP-11',
  'omp.tools.trial': 'OMP-11.2',
  'omp.tools.push-records': 'OMP-11.7',
  'omp.tools.zone-test': 'OMP-11.4',
  'omp.tools.tasks': 'OMP-11.1',
  // 页内入口型页面（非菜单节点，账号簇接线包 2026-12-08 注记）：审计日志查询页
  // 沿 OpsView 先例不新增菜单节点、经任务中心页内入口进入，可见性对应取任务
  // 中心节点 OMP-11.1。本条目使对应表键集 = 菜单节点集 + 本条 1 个页面入口键，
  // menu-catalog.test.ts 完备性断言已按此口径同步。
  'omp.tools.audit-logs': 'OMP-11.1',
  // 页内入口型页面（非菜单节点，前端预警包 2026-12-08 注记）：预警消息队列页
  // （规则命中队列 + 处理闭环，契约 OMP v1.0.16）沿审计日志先例不新增菜单
  // 节点、经预警设置页内入口进入，可见性对应取预警消息节点 OMP-7.8（与既有
  // 预警事件页 alert-messages 同节点）。本条目使对应表键集 = 菜单节点集 +
  // 页面入口键 2 个，menu-catalog.test.ts 完备性断言已按此口径同步。
  'omp.system.warning-messages': 'OMP-7.8',
  // 页内入口型页面（非菜单节点，主数据簇接线包 2026-12-09 注记）：来源平台
  // 维护页（平台/ERP 全局维度，契约 OMP v1.0.13）沿审计日志先例不新增菜单
  // 节点、经任务中心页内入口进入，可见性对应取来源/ERP 维度最近的目录节点
  // OMP-7.6（ERP授权）。本条目使对应表键集 = 菜单节点集 + 页面入口键 3 个，
  // menu-catalog.test.ts 完备性断言已按此口径同步。
  'omp.tools.source-platforms': 'OMP-7.6',
  'wms.home': 'WMS-13',
  'wms.master-data': 'WMS-2',
  'wms.master-data.zones': 'WMS-2.3',
  'wms.master-data.locations': 'WMS-2.4',
  'wms.master-data.products': 'WMS-2.2',
  'wms.master-data.packaging': 'WMS-2.5',
  'wms.master-data.walls': 'WMS-2.7',
  'wms.master-data.carts': 'WMS-2.9',
  'wms.inbound': 'WMS-1',
  'wms.inbound.arrival-scan': 'WMS-1.5',
  'wms.inbound.receiving': 'WMS-1.1',
  'wms.inbound.new-product': 'WMS-1.3',
  'wms.inbound.putaway': 'WMS-1.2',
  'wms.outbound': 'WMS-3',
  'wms.outbound.pending': 'WMS-3.1',
  'wms.outbound.stocking': 'WMS-3.5',
  'wms.outbound.waves': 'WMS-3.2',
  'wms.outbound.picking': 'WMS-3',
  'wms.outbound.sorting': 'WMS-3.6',
  'wms.outbound.review': 'WMS-3.3',
  'wms.outbound.package-review': 'WMS-3.10',
  'wms.outbound.weighing': 'WMS-3.4',
  'wms.outbound.quick': 'WMS-3',
  'wms.outbound.split': 'WMS-3.9',
  'wms.outbound.interception': 'WMS-3.7',
  'wms.outbound.exceptions': 'WMS-3.8',
  'wms.outbound.label-swap': 'WMS-3.12',
  'wms.outbound.relabel': 'WMS-3.13',
  'wms.returns': 'WMS-8',
  'wms.returns.receiving': 'WMS-8.1',
  'wms.returns.counting': 'WMS-8.1',
  'wms.returns.putaway': 'WMS-8.1',
  'wms.returns.defective': 'WMS-8.1',
  'wms.transshipment': 'WMS-5',
  'wms.transshipment.receiving': 'WMS-5.1',
  'wms.transshipment.picking': 'WMS-5.1',
  'wms.transshipment.outbound': 'WMS-5.1',
  'wms.workorders': 'WMS-7.1',
  'wms.fba': 'WMS-6',
  'wms.fba.inbound': 'WMS-6.1',
  'wms.fba.relabel': 'WMS-6.2',
  'wms.fba.outbound': 'WMS-6.3',
  'wms.internal': 'WMS-4',
  'wms.internal.stock': 'WMS-4',
  'wms.internal.transfer': 'WMS-4',
  'wms.internal.counting': 'WMS-4.11',
  'wms.internal.adjustment': 'WMS-4',
  'wms.internal.destroy': 'WMS-4',
  // 次品处理 = 目录 WMS-4.10（permission-catalog.tsv 库内 L1 下第 10 个 L2 节点，
  // 位置推导与既有映射交叉核对：盘点 WMS-4.11 紧随其后，与目录原文序一致）
  'wms.internal.disposition': 'WMS-4.10',
  'wms.internal.disposition-states': 'WMS-4.10',
  'wms.reports': 'WMS-9',
  'wms.reports.efficiency': 'WMS-9.1',
  'wms.reports.inbound-efficiency': 'WMS-9.3',
  'wms.reports.outbound-efficiency': 'WMS-9.2',
  'wms.settings': 'WMS-12',
  'oms.home': null,
  'oms.platform-orders': 'OMS-10',
  'oms.platform-orders.stores': 'OMS-10.1',
  'oms.platform-orders.orders': 'OMS-10.3',
  'oms.platform-orders.rules': 'OMS-12',
  'oms.online-products': 'OMS-16.1',
  'oms.warehouse-service': 'OMS-2',
  'oms.warehouse-service.inbound': 'OMS-2.1',
  'oms.warehouse-service.outbound': 'OMS-2.3',
  'oms.warehouse-service.stocking': 'OMS-2.2',
  'oms.warehouse-service.defective': 'OMS-2.7',
  'oms.warehouse-service.claims': 'OMS-2.6',
  'oms.warehouse-service.workorders': 'OMS-2.8',
  'oms.returns': 'OMS-11.1',
  'oms.transshipment': 'OMS-3.1',
  'oms.fba-returns': 'OMS-4',
  'oms.fba-returns.inbound': 'OMS-4.1',
  'oms.fba-returns.relabel': 'OMS-4.3',
  'oms.fba-returns.outbound': 'OMS-4.4',
  'oms.inventory': null,
  'oms.inventory.products': 'OMS-2.4',
  'oms.inventory.boxes': 'OMS-2.5',
  'oms.inventory.returns': 'OMS-4.2',
  'oms.inventory.combined': 'OMS-9.1',
  'oms.inventory.product-aging': 'OMS-9.2',
  'oms.inventory.box-aging': 'OMS-9.3',
  'oms.inventory.return-aging': 'OMS-9.4',
  'oms.products': 'OMS-1.1',
  'oms.statistics': 'OMS-13',
  'oms.statistics.inventory': 'OMS-13.1',
  'oms.statistics.aging': 'OMS-13.2',
  'oms.account': 'OMS-7',
  'oms.account.assets': 'OMS-7.1',
  'oms.account.bills': 'OMS-7.3',
  'oms.account.recharge': 'OMS-7.1',
  'oms.system': 'OMS-5',
  'oms.system.platform-auth': 'OMS-10.1',
  'oms.system.order-rules': 'OMS-12',
  'oms.system.inventory-sync': 'OMS-17.1',
  'oms.system.product-pairing': 'OMS-10.2',
  'oms.system.accounts': 'OMS-8.1',
  'oms.system.roles': 'OMS-8.2',
  'oms.system.address-book': 'OMS-5.1',
  'oms.system.login-log': 'OMS-5.2',
  'oms.system.units': 'OMS-5',
}

/**
 * 目录码可比判定：granted 与 node 同链（相等 / granted 为 node 的子孙 /
 * granted 为 node 的祖先）即视为覆盖。目录码以点分层级、序号为数字，
 * 带点边界的前缀判定不会串扰（如 OMP-12 与 OMP-1.2 互不覆盖）。
 */
export function catalogCodeCovers(granted: ReadonlySet<string>, catalogCode: string): boolean {
  for (const code of granted) {
    if (code === catalogCode) return true
    if (code.startsWith(`${catalogCode}.`)) return true
    if (catalogCode.startsWith(`${code}.`)) return true
  }
  return false
}
