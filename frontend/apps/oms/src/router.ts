import { createRouter, createWebHashHistory } from 'vue-router'
// A22 分包：业务页路由懒加载（登录/壳/首页静态），页面 chunk 按需下载
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
const ProfileView = () => import('./views/ProfileView.vue')
const PlaceholderView = () => import('./views/PlaceholderView.vue')
const ProductsView = () => import('./views/ProductsView.vue')
const BoxTypesView = () => import('./views/BoxTypesView.vue')
const StoresView = () => import('./views/StoresView.vue')
const OrderRulesView = () => import('./views/OrderRulesView.vue')
const AccountsView = () => import('./views/AccountsView.vue')
const ApiInfoView = () => import('./views/ApiInfoView.vue')
const InboundView = () => import('./views/InboundView.vue')
const ClaimsView = () => import('./views/ClaimsView.vue')
const TicketsView = () => import('./views/TicketsView.vue')
const ExceptionParcelsView = () => import('./views/ExceptionParcelsView.vue')
const OutboundView = () => import('./views/OutboundView.vue')
const TransshipmentView = () => import('./views/TransshipmentView.vue')
const OutboundExceptionsView = () => import('./views/OutboundExceptionsView.vue')
const ProductStockView = () => import('./views/ProductStockView.vue')
const AccountAssetsView = () => import('./views/AccountAssetsView.vue')
const OmsBillsView = () => import('./views/OmsBillsView.vue')
const OmsRechargeView = () => import('./views/OmsRechargeView.vue')
const InventoryAnalysisView = () => import('./views/InventoryAnalysisView.vue')
const AgeAnalysisView = () => import('./views/AgeAnalysisView.vue')
const ReturnOutboundView = () => import('./views/ReturnOutboundView.vue')
const RelabelView = () => import('./views/RelabelView.vue')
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
        { path: '/products', name: 'products', component: ProductsView },
        // 箱型管理无独立菜单节点（菜单为规格口径，不新增）：经产品管理页入口进入
        { path: '/products/box-types', name: 'box-types', component: BoxTypesView },
        // 店铺授权（菜单 oms.platform-orders.stores 既有节点落真页：店铺主数据 CRUD）
        { path: '/platform/stores', name: 'platform-stores', component: StoresView },
        // 平台订单规则（菜单 oms.platform-orders.rules / oms.system.order-rules 两占位节点落同一真页，backend §116）
        { path: '/platform/rules', name: 'platform-rules', component: OrderRulesView },
        { path: '/system/order-rules', name: 'system-order-rules', component: OrderRulesView },
        {
          path: '/system/accounts',
          name: 'accounts',
          component: AccountsView,
          props: { tab: 'accounts' },
        },
        { path: '/system/roles', name: 'roles', component: AccountsView, props: { tab: 'roles' } },
        { path: '/system/api-info', name: 'api-info', component: ApiInfoView },
        // 第 3 波 · 入库链
        { path: '/service/inbound', name: 'inbound', component: InboundView },
        { path: '/service/claims', name: 'claims', component: ClaimsView },
        { path: '/service/workorders', name: 'workorders', component: TicketsView },
        // 异常件只读页无独立菜单节点（菜单为规格口径，不新增）：经入库预报页入口进入
        {
          path: '/service/exception-parcels',
          name: 'exception-parcels',
          component: ExceptionParcelsView,
        },
        // 第 4 波 · 出库链
        { path: '/service/outbound', name: 'outbound', component: OutboundView },
        // 异常队列无独立菜单节点（菜单为规格口径，不新增）：经出库列表/仪表盘卡片进入
        {
          path: '/service/exceptions',
          name: 'outbound-exceptions',
          component: OutboundExceptionsView,
        },
        // 转运（菜单 oms.transshipment → /transshipment；转运页面接线包落地真页）
        { path: '/transshipment', name: 'transshipment', component: TransshipmentView },
        // FBA 退货出库（菜单 oms.fba-returns.outbound 既有节点落真页，OMS 退货出库页接线包）
        { path: '/fba/outbound', name: 'fba-return-outbound', component: ReturnOutboundView },
        // 换标服务（菜单 oms.fba-returns.relabel 既有节点落真页·只读，换标工作记录落点包 2026-12-10）
        { path: '/fba/relabel', name: 'fba-relabel', component: RelabelView },
        { path: '/inventory/products', name: 'product-stock', component: ProductStockView },
        // 统计分析（菜单节点 oms.statistics.inventory / oms.statistics.aging 既有挂载落真页，后端 §63）
        {
          path: '/statistics/inventory',
          name: 'statistics-inventory',
          component: InventoryAnalysisView,
        },
        { path: '/statistics/aging', name: 'statistics-aging', component: AgeAnalysisView },
        // 第 5 波 · 费用与监管（我的账户）
        { path: '/account/assets', name: 'account-assets', component: AccountAssetsView },
        { path: '/account/bills', name: 'account-bills', component: OmsBillsView },
        { path: '/account/recharge', name: 'account-recharge', component: OmsRechargeView },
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
