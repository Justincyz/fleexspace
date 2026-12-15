import { createRouter, createWebHashHistory } from 'vue-router'
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
import ProfileView from './views/ProfileView.vue'
import PlaceholderView from './views/PlaceholderView.vue'
import WarehouseView from './views/WarehouseView.vue'
import CustomerView from './views/CustomerView.vue'
import EmployeesView from './views/EmployeesView.vue'
import RolesView from './views/RolesView.vue'
import ProductReviewView from './views/ProductReviewView.vue'
import LogisticsView from './views/LogisticsView.vue'
import FreightSetupView from './views/FreightSetupView.vue'
import PricingView from './views/PricingView.vue'
import TrialView from './views/TrialView.vue'
import FeeDocumentsView from './views/FeeDocumentsView.vue'
import BillsView from './views/BillsView.vue'
import CostReconcileView from './views/CostReconcileView.vue'
import RechargeAuditView from './views/RechargeAuditView.vue'
import WarningMessagesView from './views/WarningMessagesView.vue'
import WarningRulesView from './views/WarningRulesView.vue'
import WarningQueueView from './views/WarningQueueView.vue'
import TasksView from './views/TasksView.vue'
import GlobalOrdersView from './views/GlobalOrdersView.vue'
import InventoryProductsView from './views/InventoryProductsView.vue'
import InventoryGlobalView from './views/InventoryGlobalView.vue'
import OpsView from './views/OpsView.vue'
import AuditLogsView from './views/AuditLogsView.vue'
import SourcePlatformsView from './views/SourcePlatformsView.vue'
import ExchangeRatesView from './views/ExchangeRatesView.vue'
import AnnouncementsView from './views/AnnouncementsView.vue'
import InventoryAnalysisView from './views/InventoryAnalysisView.vue'
import AgeAnalysisView from './views/AgeAnalysisView.vue'
import IntegrationView from './views/IntegrationView.vue'
import { isRealApiMode, setSessionInvalidHandler } from '@fleex/shared'
import { clearSession, isLoggedIn, refreshSessionFromServer, restoreSession } from './session'

restoreSession()
// 安全轮·会话装配接线：real 模式刷新恢复会话后向服务端 /auth/me 重装配（异步、不阻塞首屏守卫）
if (isRealApiMode()) void refreshSessionFromServer()

export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/login', name: 'login', component: LoginView },
    {
      path: '/',
      component: ShellView,
      children: [
        { path: '', redirect: '/home' },
        { path: '/home', name: 'home', component: HomeView },
        { path: '/profile', name: 'profile', component: ProfileView },
        // 第 1 波 · 主数据
        {
          path: '/warehouse/list',
          name: 'warehouse-list',
          component: WarehouseView,
          props: { tab: 'warehouses' },
        },
        {
          path: '/warehouse/locations',
          name: 'warehouse-locations',
          component: WarehouseView,
          props: { tab: 'locations' },
        },
        { path: '/customer/list', name: 'customer-list', component: CustomerView },
        { path: '/accounts/employees', name: 'employees', component: EmployeesView },
        { path: '/accounts/roles', name: 'roles', component: RolesView },
        { path: '/product/review', name: 'product-review', component: ProductReviewView },
        // 第 2 波 · 计费地基
        {
          path: '/logistics/carriers',
          name: 'logistics-carriers',
          component: LogisticsView,
          props: { tab: 'carriers' },
        },
        {
          path: '/logistics/channels',
          name: 'logistics-channels',
          component: LogisticsView,
          props: { tab: 'channels' },
        },
        {
          path: '/logistics/routing',
          name: 'logistics-routing',
          component: LogisticsView,
          props: { tab: 'routing' },
        },
        {
          path: '/freight/fuel',
          name: 'freight-fuel',
          component: FreightSetupView,
          props: { tab: 'fuel' },
        },
        {
          path: '/freight/zones',
          name: 'freight-zones',
          component: FreightSetupView,
          props: { tab: 'zones' },
        },
        {
          path: '/freight/surcharges',
          name: 'freight-surcharges',
          component: FreightSetupView,
          props: { tab: 'surcharges' },
        },
        {
          path: '/freight/templates',
          name: 'freight-templates',
          component: FreightSetupView,
          props: { tab: 'templates' },
        },
        {
          path: '/pricing/plans',
          name: 'pricing-plans',
          component: PricingView,
          props: { tab: 'plans' },
        },
        {
          path: '/pricing/fees',
          name: 'pricing-fees',
          component: PricingView,
          props: { tab: 'fees' },
        },
        {
          path: '/pricing/freight',
          name: 'pricing-freight',
          component: PricingView,
          props: { tab: 'freight' },
        },
        { path: '/tools/trial', name: 'tools-trial', component: TrialView },
        // 统计分析（菜单节点 omp.statistics.inventory / omp.statistics.aging 既有挂载落真页，后端 §63）
        {
          path: '/statistics/inventory',
          name: 'statistics-inventory',
          component: InventoryAnalysisView,
        },
        { path: '/statistics/aging', name: 'statistics-aging', component: AgeAnalysisView },
        // 第 5 波 · 费用与监管
        { path: '/finance/fee-documents', name: 'fee-documents', component: FeeDocumentsView },
        { path: '/finance/bills', name: 'bills', component: BillsView },
        { path: '/finance/cost', name: 'cost-reconcile', component: CostReconcileView },
        { path: '/customer/recharge-audit', name: 'recharge-audit', component: RechargeAuditView },
        { path: '/system/alert-messages', name: 'alert-messages', component: WarningMessagesView },
        // 汇率管理（系统设置 · TC-WP01-014 汇率腿）：菜单节点 omp.system.exchange-rates 既有挂载落真页
        { path: '/system/exchange-rates', name: 'exchange-rates', component: ExchangeRatesView },
        // 预警设置（规则面，P0009/§10.3）：菜单节点 omp.system.alert-settings 既有挂载落真页
        { path: '/system/alert-settings', name: 'alert-settings', component: WarningRulesView },
        // 公告设置（P0010/§10.4）：菜单节点 omp.system.announcements 由套餐锁定占位转真页
        { path: '/system/announcements', name: 'announcements', component: AnnouncementsView },
        // 预警消息队列（处理面）：无新增菜单节点，经预警设置页内入口进入（menu-catalog 登记）
        {
          path: '/system/warning-messages',
          name: 'warning-messages',
          component: WarningQueueView,
        },
        { path: '/tools/tasks', name: 'tools-tasks', component: TasksView },
        // 对接管理（对接一期 D0015/P0015）：菜单节点 omp.tools.push-records（OMP-11.7 接口推送记录）既有挂载落真页
        { path: '/tools/push-records', name: 'tools-push-records', component: IntegrationView },
        // 运维处置（认领到期触发 / 完成取消）：无新增菜单节点，经任务中心页内入口进入（§19 登记）
        { path: '/tools/ops', name: 'tools-ops', component: OpsView },
        // 审计日志查询：同 OpsView 口径无新增菜单节点，经任务中心页内入口进入（账号簇接线包登记）
        { path: '/tools/audit-logs', name: 'tools-audit-logs', component: AuditLogsView },
        // 来源平台维护（平台/ERP 全局维度）：无新增菜单节点，经任务中心页内入口进入（主数据簇接线包登记）
        {
          path: '/tools/source-platforms',
          name: 'tools-source-platforms',
          component: SourcePlatformsView,
        },
        // 全局库存 · 产品库存（菜单 omp.global-inventory.products 既有挂载，§19 落真页）
        {
          path: '/inventory/products',
          name: 'global-inventory-products',
          component: InventoryProductsView,
        },
        // 全局库存 · 箱库存 / 退货库存（菜单 omp.global-inventory.boxes/returns，盘点 A19 落真页）
        {
          path: '/inventory/boxes',
          name: 'global-inventory-boxes',
          component: InventoryGlobalView,
          props: { tab: 'boxes' },
        },
        {
          path: '/inventory/returns',
          name: 'global-inventory-returns',
          component: InventoryGlobalView,
          props: { tab: 'returns' },
        },
        {
          path: '/orders/arrival',
          name: 'global-arrival',
          component: GlobalOrdersView,
          props: { tab: 'arrival' },
        },
        {
          path: '/orders/outbound',
          name: 'global-outbound',
          component: GlobalOrdersView,
          props: { tab: 'outbound' },
        },
        {
          path: '/orders/stocking',
          name: 'global-stocking',
          component: GlobalOrdersView,
          props: { tab: 'stocking' },
        },
        {
          path: '/orders/returns',
          name: 'global-returns',
          component: GlobalOrdersView,
          props: { tab: 'returns' },
        },
        {
          path: '/orders/claims',
          name: 'global-claims',
          component: GlobalOrdersView,
          props: { tab: 'claims' },
        },
        {
          path: '/orders/workorders',
          name: 'global-workorders',
          component: GlobalOrdersView,
          props: { tab: 'workorders' },
        },
        { path: '/:rest(.*)*', name: 'placeholder', component: PlaceholderView },
      ],
    },
  ],
})

router.beforeEach((to) => {
  if (to.path !== '/login' && !isLoggedIn()) return '/login'
  if (to.path === '/login' && isLoggedIn()) return '/home'
  return true
})

// 安全轮：任一业务请求回 401 SESSION_INVALID 时由 API 层回调——清会话并跳登录页，
// 登录页据 API 层置位的提示标记呈现「会话已失效，请重新登录」。
setSessionInvalidHandler(() => {
  clearSession()
  if (router.currentRoute.value.path !== '/login') void router.push('/login')
})
