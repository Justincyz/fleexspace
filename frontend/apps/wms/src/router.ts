import { createRouter, createWebHashHistory } from 'vue-router'
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
import ProfileView from './views/ProfileView.vue'
import PlaceholderView from './views/PlaceholderView.vue'
import MasterDataView from './views/MasterDataView.vue'
import ArrivalScanView from './views/ArrivalScanView.vue'
import ReceivingView from './views/ReceivingView.vue'
import NewProductView from './views/NewProductView.vue'
import PutawayView from './views/PutawayView.vue'
import ReturnsView from './views/ReturnsView.vue'
import TransshipmentView from './views/TransshipmentView.vue'
import StockView from './views/StockView.vue'
import DestroyView from './views/DestroyView.vue'
import OutboundPendingView from './views/OutboundPendingView.vue'
import WavesView from './views/WavesView.vue'
import PickingView from './views/PickingView.vue'
import ReviewView from './views/ReviewView.vue'
import WeighPackView from './views/WeighPackView.vue'
import QuickOutboundView from './views/QuickOutboundView.vue'
import InterceptionView from './views/InterceptionView.vue'
import { isLoggedIn, restoreSession } from './session'

restoreSession()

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
