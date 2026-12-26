import { createRouter, createWebHashHistory } from 'vue-router'
// A22 分包：业务页路由懒加载（登录/壳/首页静态），页面 chunk 按需下载
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
const ProfileView = () => import('./views/ProfileView.vue')
const PlaceholderView = () => import('./views/PlaceholderView.vue')
const MasterDataView = () => import('./views/MasterDataView.vue')
const ArrivalScanView = () => import('./views/ArrivalScanView.vue')
const ReceivingView = () => import('./views/ReceivingView.vue')
const NewProductView = () => import('./views/NewProductView.vue')
const PutawayView = () => import('./views/PutawayView.vue')
const ReturnsView = () => import('./views/ReturnsView.vue')
const TicketsView = () => import('./views/TicketsView.vue')
const RelabelView = () => import('./views/RelabelView.vue')
const DefectiveDisposalView = () => import('./views/DefectiveDisposalView.vue')
const TransshipmentView = () => import('./views/TransshipmentView.vue')
const StockView = () => import('./views/StockView.vue')
const SettingsView = () => import('./views/SettingsView.vue')
const DestroyView = () => import('./views/DestroyView.vue')
const OutboundPendingView = () => import('./views/OutboundPendingView.vue')
const WavesView = () => import('./views/WavesView.vue')
const PickingView = () => import('./views/PickingView.vue')
const ReviewView = () => import('./views/ReviewView.vue')
const WeighPackView = () => import('./views/WeighPackView.vue')
const QuickOutboundView = () => import('./views/QuickOutboundView.vue')
const InterceptionView = () => import('./views/InterceptionView.vue')
const ExceptionsView = () => import('./views/ExceptionsView.vue')
const TransferView = () => import('./views/TransferView.vue')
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
        // 第 1 波 · 仓内主数据（只读维护视角）
        {
          path: '/master/zones',
          name: 'master-zones',
          component: MasterDataView,
          props: { tab: 'zones' },
        },
        {
          path: '/master/locations',
          name: 'master-locations',
          component: MasterDataView,
          props: { tab: 'locations' },
        },
        {
          path: '/master/products',
          name: 'master-products',
          component: MasterDataView,
          props: { tab: 'products' },
        },
        // 第 3 波 · 入库链
        { path: '/inbound/arrival-scan', name: 'arrival-scan', component: ArrivalScanView },
        { path: '/inbound/receiving', name: 'receiving', component: ReceivingView },
        { path: '/inbound/new-product', name: 'new-product', component: NewProductView },
        { path: '/inbound/putaway', name: 'putaway', component: PutawayView },
        {
          path: '/returns/receiving',
          name: 'returns-receiving',
          component: ReturnsView,
          props: { tab: 'receiving' },
        },
        {
          path: '/returns/counting',
          name: 'returns-counting',
          component: ReturnsView,
          props: { tab: 'counting' },
        },
        {
          path: '/returns/putaway',
          name: 'returns-putaway',
          component: ReturnsView,
          props: { tab: 'putaway' },
        },
        {
          path: '/returns/defective',
          name: 'returns-defective',
          component: ReturnsView,
          props: { tab: 'defective' },
        },
        // 换标服务（菜单 wms.fba.relabel 既有节点落真页，换标工作记录落点包 2026-12-10）
        { path: '/fba/relabel', name: 'fba-relabel', component: RelabelView },
        {
          path: '/transshipment/receiving',
          name: 'transshipment-receiving',
          component: TransshipmentView,
          props: { tab: 'receiving' },
        },
        {
          path: '/transshipment/picking',
          name: 'transshipment-picking',
          component: TransshipmentView,
          props: { tab: 'picking' },
        },
        {
          path: '/transshipment/outbound',
          name: 'transshipment-outbound',
          component: TransshipmentView,
          props: { tab: 'outbound' },
        },
        { path: '/internal/stock', name: 'stock', component: StockView },
        // 移库（菜单 wms.internal.transfer 既有节点落真页，D-49-01 修复 2026-12-12）
        { path: '/internal/transfer', name: 'internal-transfer', component: TransferView },
        // 次品处理（库内 · WMS-4.10；处置簇接线包 2026-12-08）：弃置单队列 + 处置状态配置
        {
          path: '/internal/disposition',
          name: 'internal-disposition',
          component: DefectiveDisposalView,
          props: { tab: 'disposals' },
        },
        {
          path: '/internal/disposition-states',
          name: 'internal-disposition-states',
          component: DefectiveDisposalView,
          props: { tab: 'states' },
        },
        // 设置（顶栏入口 wms.settings 既有路径 /system）：入库设置·超收开关（§34①）
        { path: '/system', name: 'settings', component: SettingsView },
        { path: '/internal/destroy', name: 'destroy', component: DestroyView },
        // 第 4 波 · 出库链
        { path: '/outbound/pending', name: 'outbound-pending', component: OutboundPendingView },
        {
          path: '/outbound/shipped',
          name: 'outbound-shipped',
          component: OutboundPendingView,
          props: { initialTab: 'shipped' },
        },
        { path: '/outbound/waves', name: 'outbound-waves', component: WavesView },
        { path: '/outbound/picking', name: 'outbound-picking', component: PickingView },
        {
          path: '/outbound/review',
          name: 'outbound-review',
          component: ReviewView,
          props: { mode: 'order' },
        },
        {
          path: '/outbound/package-review',
          name: 'outbound-package-review',
          component: ReviewView,
          props: { mode: 'package' },
        },
        {
          path: '/outbound/weighing',
          name: 'outbound-weighing',
          component: WeighPackView,
          props: { mode: 'weigh' },
        },
        {
          path: '/outbound/split',
          name: 'outbound-split',
          component: WeighPackView,
          props: { mode: 'split' },
        },
        { path: '/outbound/quick', name: 'outbound-quick', component: QuickOutboundView },
        {
          path: '/outbound/interception',
          name: 'outbound-interception',
          component: InterceptionView,
        },
        {
          path: '/outbound/exceptions',
          name: 'outbound-exceptions',
          component: ExceptionsView,
        },
        { path: '/workorders', name: 'workorders', component: TicketsView },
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
