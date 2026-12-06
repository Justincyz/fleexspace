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
import TasksView from './views/TasksView.vue'
import GlobalOrdersView from './views/GlobalOrdersView.vue'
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
        // 第 5 波 · 费用与监管
        { path: '/finance/fee-documents', name: 'fee-documents', component: FeeDocumentsView },
        { path: '/finance/bills', name: 'bills', component: BillsView },
        { path: '/finance/cost', name: 'cost-reconcile', component: CostReconcileView },
        { path: '/customer/recharge-audit', name: 'recharge-audit', component: RechargeAuditView },
        { path: '/system/alert-messages', name: 'alert-messages', component: WarningMessagesView },
        { path: '/tools/tasks', name: 'tools-tasks', component: TasksView },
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
