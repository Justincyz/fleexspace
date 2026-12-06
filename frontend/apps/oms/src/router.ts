import { createRouter, createWebHashHistory } from 'vue-router'
import LoginView from './views/LoginView.vue'
import ShellView from './views/ShellView.vue'
import HomeView from './views/HomeView.vue'
import ProfileView from './views/ProfileView.vue'
import PlaceholderView from './views/PlaceholderView.vue'
import ProductsView from './views/ProductsView.vue'
import AccountsView from './views/AccountsView.vue'
import ApiInfoView from './views/ApiInfoView.vue'
import InboundView from './views/InboundView.vue'
import ClaimsView from './views/ClaimsView.vue'
import OutboundView from './views/OutboundView.vue'
import OutboundExceptionsView from './views/OutboundExceptionsView.vue'
import ProductStockView from './views/ProductStockView.vue'
import AccountAssetsView from './views/AccountAssetsView.vue'
import OmsBillsView from './views/OmsBillsView.vue'
import OmsRechargeView from './views/OmsRechargeView.vue'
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
        // 第 1 波 · 主数据
        { path: '/products', name: 'products', component: ProductsView },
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
        // 第 4 波 · 出库链
        { path: '/service/outbound', name: 'outbound', component: OutboundView },
        // 异常队列无独立菜单节点（菜单为规格口径，不新增）：经出库列表/仪表盘卡片进入
        {
          path: '/service/exceptions',
          name: 'outbound-exceptions',
          component: OutboundExceptionsView,
        },
        { path: '/inventory/products', name: 'product-stock', component: ProductStockView },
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
