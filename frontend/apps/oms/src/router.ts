import { createRouter, createWebHashHistory } from 'vue-router'
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
import ProfileView from './views/ProfileView.vue'
import PlaceholderView from './views/PlaceholderView.vue'
import ProductsView from './views/ProductsView.vue'
import BoxTypesView from './views/BoxTypesView.vue'
import StoresView from './views/StoresView.vue'
import AccountsView from './views/AccountsView.vue'
import ApiInfoView from './views/ApiInfoView.vue'
import InboundView from './views/InboundView.vue'
import ClaimsView from './views/ClaimsView.vue'
import ExceptionParcelsView from './views/ExceptionParcelsView.vue'
import OutboundView from './views/OutboundView.vue'
import TransshipmentView from './views/TransshipmentView.vue'
import OutboundExceptionsView from './views/OutboundExceptionsView.vue'
import ProductStockView from './views/ProductStockView.vue'
import AccountAssetsView from './views/AccountAssetsView.vue'
import OmsBillsView from './views/OmsBillsView.vue'
import OmsRechargeView from './views/OmsRechargeView.vue'
import InventoryAnalysisView from './views/InventoryAnalysisView.vue'
import AgeAnalysisView from './views/AgeAnalysisView.vue'
import ReturnOutboundView from './views/ReturnOutboundView.vue'
import RelabelView from './views/RelabelView.vue'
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
