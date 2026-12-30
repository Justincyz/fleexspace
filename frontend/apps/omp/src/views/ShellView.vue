<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getApiClient,
  isRealApiMode,
  logoutFromServer,
  stripHiddenMenus,
  type MenuNode,
  subscribePageRequests,
} from '@fleex/shared'
import { isLockedMenuPath } from '@fleex/ui-shell'
import { clearSession, session, updateContext } from '../session'

const router = useRouter()
// 五态深挖·加载态：请求在途计数驱动全局加载条，real 模式请求未回时明示加载中
const pageLoading = ref(false)
const showSkeleton = ref(false)
let skeletonTimer: ReturnType<typeof setTimeout> | undefined
let routeChangedAt = Date.now()
// logo/内容防打架（2026-12-29 真机）：切页先隐藏内容，内容就绪前只出 logo（>250ms），
// 就绪后闩锁 routeReady，本页后续请求不再回盖 logo，杜绝交替闪现。
const routeReady = ref(false)
let readyFallbackTimer: ReturnType<typeof setTimeout> | undefined
function markRouteReady() {
  routeReady.value = true; showSkeleton.value = false
  clearTimeout(skeletonTimer); clearTimeout(readyFallbackTimer)
}
const offPageRequests = subscribePageRequests((count) => {
  pageLoading.value = count > 0
  if (routeReady.value) return
  clearTimeout(skeletonTimer)
  if (count > 0) {
    clearTimeout(readyFallbackTimer)
    skeletonTimer = setTimeout(() => { if (pageLoading.value && !routeReady.value) showSkeleton.value = true }, 250)
  } else if (Date.now() - routeChangedAt > 60) markRouteReady()
})
onBeforeUnmount(offPageRequests)
const route = useRoute()

// D0017 B1 锁藏节点不展示（权限节点保留，real/mock 同口径按 code 剔除）
const menus = computed<MenuNode[]>(() => stripHiddenMenus(session.result?.menus ?? []))
/** 菜单重装配失败原文（刷新时 /auth/menus 回读失败落 session.menuError）：壳层明示、
 * 不静默——当前呈现的是上次服务端已装配的菜单，绝不回落本地全量菜单 */
const menuError = computed(() => session.menuError)
const warehouses = computed(() => session.result?.warehouses ?? [])
const customers = computed(() => session.result?.customers ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)
// 菜单图标成套（2026-12-29 Justin 确认）：63 个按标题精确映射，24 网格/线宽1.8/圆角
const MENU_ICONS: Record<string, string> = {
  '首页': '<path d="M3 10.5 12 3l9 7.5"/><path d="M5 9.5V21h14V9.5"/><path d="M9.5 21v-6h5v6"/>',
  '客户管理': '<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20c.8-3.2 3.4-5 6.5-5s5.7 1.8 6.5 5"/><path d="M16 5.2a3.5 3.5 0 0 1 0 5.9M18.5 15.4c1.6.7 2.7 2.2 3 4.6"/>',
  '全局订单': '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6M9 12h6M9 16h4"/>',
  '全局库存': '<path d="M12 3 21 8v8l-9 5-9-5V8Z"/><path d="M3 8l9 5 9-5M12 13v8"/>',
  '产品管理': '<path d="M12 3l8 4.5v9L12 21l-8-4.5v-9Z"/><circle cx="12" cy="12" r="3"/>',
  '物流管理': '<path d="M2 6h12v11H2zM14 10h4l4 4v3h-8"/><circle cx="6.5" cy="17.5" r="2"/><circle cx="17.5" cy="17.5" r="2"/>',
  '仓库列表': '<path d="M3 21V9l9-6 9 6v12"/><path d="M7 21v-8h10v8M7 17h10"/>',
  '运费设置': '<path d="M5 21V5a2 2 0 0 1 2-2h7a2 2 0 0 1 2 2v16"/><path d="M3 21h16M16 9l3 3v5a2 2 0 0 0 4 0V9l-3-3"/><rect x="8" y="6" width="5" height="4" rx="1"/>',
  '报价设置': '<path d="M12 3H4v8l9 9 8-8Z"/><circle cx="8" cy="7" r="1.6"/>',
  '财务结算': '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M3 10h18M7 15h4"/>',
  '统计分析': '<path d="M4 4v16h16"/><path d="M8 16v-5M12 16V8M16 16v-8"/>',
  '账号权限': '<path d="M12 3l7 3v6c0 4.5-3 7.5-7 9-4-1.5-7-4.5-7-9V6Z"/><path d="m9 12 2 2 4-4"/>',
  '系统设置': '<circle cx="12" cy="12" r="3.2"/><path d="M12 2.8v3M12 18.2v3M2.8 12h3M18.2 12h3M5.5 5.5l2.1 2.1M16.4 16.4l2.1 2.1M18.5 5.5l-2.1 2.1M7.6 16.4l-2.1 2.1"/>',
  '工具模块': '<path d="M14.5 6.5a4 4 0 0 1 5.6-3.6l-3 3 1.4 2.8 3.2-.8a4 4 0 0 1-5.2 4.3L7 21.6a2 2 0 0 1-2.8-2.8l9.4-9.4a4 4 0 0 1 .9-2.9Z"/>',
  '客户列表': '<path d="M8 6h13M8 12h13M8 18h13"/><circle cx="4" cy="6" r="1"/><circle cx="4" cy="12" r="1"/><circle cx="4" cy="18" r="1"/>',
  '充值审核': '<path d="M3 8a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z"/><path d="M3 8l15-3v3"/><path d="m14.5 14 2 2 3.5-3.5"/>',
  '到货通知单': '<path d="M12 3v12m0 0 4.5-4.5M12 15 7.5 10.5"/><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2"/>',
  '一件代发出库': '<path d="M12 15V3m0 0L7.5 7.5M12 3l4.5 4.5"/><path d="M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/>',
  '备货中转出库': '<path d="M4 7h13m0 0-4-4m4 4-4 4"/><path d="M20 17H7m0 0 4 4m-4-4 4-4"/>',
  '退件': '<path d="M9 14 4 9l5-5"/><path d="M4 9h10a6 6 0 0 1 0 12h-3"/>',
  '入库认领': '<path d="M4 21V5a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v16"/><path d="M2 21h20M10 21v-6h4v6"/>',
  '工单': '<rect x="5" y="4" width="14" height="17" rx="2"/><path d="M9 4a3 3 0 0 1 6 0M9 13l2 2 4-4"/>',
  '产品库存': '<path d="M12 3 21 8v8l-9 5-9-5V8Z"/><path d="M3 8l9 5 9-5M12 13v8M7.5 5.5 16.5 10"/>',
  '箱库存': '<path d="M12 3 21 8v8l-9 5-9-5V8Z"/><path d="M3 8l9 5 9-5M12 13v8"/>',
  '退货库存': '<path d="M17 6.5A6 6 0 1 0 19 12"/><path d="M19.5 3v4h-4"/><path d="m7 21-3-2v-4l3-1.5L10 15v4Z"/><path d="M4 15l3 1.5L10 15M7 16.5V21"/>',
  '产品审核': '<circle cx="11" cy="11" r="7"/><path d="m21 21-4.5-4.5M8.5 11l2 2 3.5-3.5"/>',
  '分类管理': '<rect x="4" y="4" width="7" height="7" rx="1.5"/><rect x="13" y="4" width="7" height="7" rx="1.5"/><rect x="4" y="13" width="7" height="7" rx="1.5"/><rect x="13" y="13" width="7" height="7" rx="1.5"/>',
  '序列号管理': '<path d="M5 5v14M9 5v14M13 5v14M16.5 5v14M20 5v14"/>',
  '物流商账号': '<circle cx="12" cy="8" r="4"/><path d="M4 21c.9-4 4-6 8-6s7.1 2 8 6"/>',
  '物流渠道列表': '<path d="M4 6h16M4 12h16M4 18h10"/><circle cx="18" cy="18" r="2.5"/>',
  '物流优选': '<circle cx="6" cy="19" r="2.5"/><circle cx="18" cy="5" r="2.5"/><path d="M8 17.5C12 15 12 9 15.8 6.4"/>',
  '库区/库位': '<rect x="4" y="3" width="16" height="18" rx="2"/><path d="M4 9h16M4 15h16M12 3v18"/>',
  '燃油规则': '<path d="M5 21V5a2 2 0 0 1 2-2h7a2 2 0 0 1 2 2v16"/><path d="M3 21h16M16 9l3 3v5a2 2 0 0 0 4 0V9l-3-3"/><path d="M10.5 7c1.2 1.6 2 2.7 2 4a2 2 0 1 1-4 0c0-1.3.8-2.4 2-4Z"/>',
  '分区规则': '<path d="M12 21s-7-5.5-7-11a7 7 0 0 1 14 0c0 5.5-7 11-7 11Z"/><circle cx="12" cy="10" r="2.8"/>',
  '附加费规则': '<circle cx="12" cy="12" r="9"/><path d="M12 8v8M8 12h8"/>',
  '物流费模板': '<rect x="4" y="3" width="16" height="18" rx="2"/><path d="M4 9h16M9 9v12"/>',
  '总报价方案': '<path d="M6 3h12v18l-3-2-3 2-3-2-3 2Z"/><path d="M9 8h6M9 12h6"/>',
  '操作费': '<circle cx="12" cy="12" r="10"/><path d="M16 8h-6a2 2 0 1 0 0 4h4a2 2 0 1 1 0 4H8"/><path d="M12 18V6"/>',
  '物流费': '<path d="M2 6h12v11H2zM14 10h4l4 4v3h-8"/><circle cx="6.5" cy="17.5" r="2"/><circle cx="17.5" cy="17.5" r="2"/><path d="M6 9h5"/>',
  '仓租费': '<rect x="4" y="5" width="16" height="16" rx="2"/><path d="M4 10h16M8 3v4M16 3v4M8 15h3"/>',
  '业务费用': '<path d="M6 3h12v18l-2-1.5L14 21l-2-1.5L10 21l-2-1.5L6 21Z"/><path d="M9 8h6M9 12h6"/>',
  '应收账单': '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6M9 12h6M9 16h4"/>',
  '成本对账': '<path d="M6 3h12v18l-2-1.5L14 21l-2-1.5L10 21l-2-1.5L6 21Z"/><path d="M9 8h6M9 12h4m-1 4 1.8 1.8L17 14"/>',
  '账单模版': '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6M9 12h6M9 16h6"/>',
  '库存分析': '<path d="M4 4v16h16"/><path d="m7 15 4-5 3 3 5-6"/>',
  '库龄分析': '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>',
  '物流分析': '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c2.5 2.6 3.8 5.7 3.8 9S14.5 18.4 12 21c-2.5-2.6-3.8-5.7-3.8-9S9.5 5.6 12 3Z"/>',
  '账号列表': '<rect x="3" y="5" width="18" height="14" rx="2"/><circle cx="9" cy="11" r="2.5"/><path d="M5.5 17c.7-2 2-3 3.5-3s2.8 1 3.5 3M15 10h4M15 14h4"/>',
  '角色管理': '<circle cx="10" cy="8" r="3.5"/><path d="M3 20c.8-3.2 3.5-5 7-5 1.5 0 2.9.4 4 1.1"/><path d="m15.5 17.5 2 2 4-4"/>',
  '公告设置': '<path d="m3 11 14-6v14L3 13Z"/><path d="M7 13v5a2 2 0 0 0 4 0v-3.5M20 9a4 4 0 0 1 0 6"/>',
  '预警设置': '<path d="M12 3 22 20H2Z"/><path d="M12 10v4M12 17.2v.3"/>',
  '预警消息': '<path d="M4 5h16v11H9l-5 4Z"/><path d="M12 8v3M12 13.8v.2"/>',
  '汇率管理': '<path d="M4 7h13m0 0-4-4m4 4-4 4"/><path d="M20 17H7m0 0 4 4m-4-4 4-4"/>',
  '全局设置': '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c2.5 2.6 3.8 5.7 3.8 9S14.5 18.4 12 21c-2.5-2.6-3.8-5.7-3.8-9S9.5 5.6 12 3Z"/>',
  '打印模板': '<path d="M7 8V3h10v5"/><rect x="3" y="8" width="18" height="8" rx="2"/><path d="M7 13h10v8H7Z"/>',
  '品牌设置': '<text x="12" y="12" text-anchor="middle" dominant-baseline="central" font-size="8.5" font-weight="700" font-family="Exo 2,sans-serif" fill="currentColor" stroke="none">logo</text>',
  '代理设置': '<path d="M3 21V9l9-6 9 6v12"/><path d="M9 21v-6h6v6"/>',
  'ERP授权': '<path d="M9 7V5a3 3 0 0 1 6 0v2"/><rect x="5" y="7" width="14" height="13" rx="2"/><path d="M12 12v3"/>',
  '收款账号': '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M3 10h18M7 15h4"/>',
  '费用试算': '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M8.5 7h7M8.5 12h.3M12 12h.3M15.5 12h.3M8.5 16h.3M12 16h.3M15.5 16h.3"/>',
  '任务中心': '<circle cx="12" cy="12" r="9"/><path d="m8.5 12.5 2.5 2.5 5-5.5"/>',
  '接口推送记录': '<path d="m8 7-5 5 5 5M16 7l5 5-5 5"/>',
  '测试物流费分区': '<path d="M9 4 3 6v14l6-2 6 2 6-2V4l-6 2Z"/><path d="M9 4v14M15 6v14"/><circle cx="12" cy="11" r="2"/>',
}
function menuIcon(title: string): string {
  return MENU_ICONS[title] ?? '<circle cx="12" cy="12" r="3"/>'
}


const mainRef = ref<{ $el?: HTMLElement } | null>(null)
watch([() => route.path, () => session.contextVersion], async () => {
  routeChangedAt = Date.now(); showSkeleton.value = false; routeReady.value = false
  clearTimeout(readyFallbackTimer)
  // 无请求页面兜底就绪，避免内容被永久隐藏
  readyFallbackTimer = setTimeout(() => { if (!pageLoading.value) markRouteReady() }, 400)
  await nextTick(); const el = mainRef.value?.$el; if (el && typeof el.scrollTo === 'function') el.scrollTo({ top: 0 })
}, { immediate: true })
const menuOpeneds = computed(() => menus.value.filter((n) => n.children?.some((c) => c.path === route.path)).map((n) => n.code))
function onMenuSelect(path: string) {
  if (!path) return
  // 套餐锁定项：菜单可见但不可进入，点击弹升级提示（实测形态，批次 E）
  if (isLockedMenuPath(menus.value, path)) {
    ElMessage.warning('该功能为套餐锁定项，请升级套餐后使用')
    return
  }
  if (path !== route.path) void router.push(path)
}

const displayName = computed(() => {
  const n = profile.value?.displayName ?? ''
  return !n || /[?\uFFFD]{2,}/.test(n) ? (profile.value?.account ?? n) : n
})
function onContextChange(kind: string) {
  updateContext()
  ElMessage.success(`已切换${kind}，页面正在刷新`)
}
function onCommand(command: string) {
  if (command === 'profile') void router.push('/profile')
  if (command === 'logout') {
    // 安全轮：real 模式先尽力通知服务端吊销令牌（请求发出的瞬间令牌头已拼好），再清本地会话
    if (isRealApiMode()) void logoutFromServer(getApiClient(), 'omp')
    clearSession()
    void router.push('/login')
  }
}
</script>

<template>
  <el-container class="shell">
    <div v-if="pageLoading" class="page-loading" data-testid="omp-shell-loading">加载中…</div>
    <el-aside width="230px" class="aside">
      <div class="brand">
        <img class="brand-logo" alt="FLEEXSPACE" src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAABdMAAACQCAYAAADjnPJZAABNSklEQVR4nO3dd7hc1ZXn/S9XOQvljDI5CJGjyCAQOQdjaMB2R7u733k7vBN65umed8bt7nG30wAmZ5MFApFzMDkLgUAoISEhoRyu7mX++FWNLrLCDbX2Oafq93meepAxOvvcW1Xn7LP22mvt8O2331Iho4G+wI5AV6ADUFepg1uoO1vxd3YHxlf6RIA1wAzgi4BjW3EMBAaga0oPoAu6prQDdsjwvKzlbsz6BFqh/PnrA/TEn78ia+vnbyBwItCxAufSXC8AHyUcr9ocjuYnqeagy4G7Eo2VSj+gd+nVC92HO6DvQQegPb4W5tVi4P6E4x0G7Iyf+VL6FmgA6oENwEZgPbAa+AZdkz7P6uTsDwwFOqFrZyN639YCi7I8KSuU/uh5pAebnos7l16d0PW3Dt2bbdsagUeABa34uxOA3fD9zuSxtn7h9kYfqDHAOHSzGIAm3uUJt+XbNbQumN4T+HmFzwVgHvBvOJhei4agRZqdgbHAKGAwCqh3R5MFP8AXT1GC6UPRfWwM+vyNKf27/mji2hnf04roCWB+G/5+d+Bi4EjSvf/XAf8FmJtovGqyJ/CfgSNI836tB26m+MH0AegePAQYBoxA99+BpVdf9PDeCSfM5Fkj8AZpg+mXAJfh+2NKjSiAvhZYh65Da4GlwEIUpF3Y5M9fouerttwLrXlGoOvpMDYlZQxE188uaBFkHbAS+Ar4Gr1Hc0t//jL9KVvOjEDPHv3QvXdA6dX03/UEuqE5anf0bFxe8LZtq0dJMq0Jpp8G/Bm+35lMbm0w/RiU+bMfCqgPwZPqourWyr/XCRheyRMpaaD152TFNAYFPg4G9kUZhT0yPSOrJePQ525/4EC0QNwb39OqRVvfx1nAf0cPMbuTJuvn/NK4/5RgrGoyDPgxupekeNDZCDwL/CzBWFEmAruWXruwaUGxa5YnZWbbVIeCZh1RAtvWbADmADPRrt8ZwKellxdrK6cfSsLYHV1LR5deQ9GO/XZb+XvrgSXovZiF3pcPgI+Bd2NP2XJkBJq/DEOfmVHATqV/X/4MOeM8HzqixQsvWhhAu5Z+MQ9GKzJHouCDP0hm1hYXAqcCB6HFGQcwLZWhwAHA8eieNg5PVm3LngJ+Afw9uk5t7cG4UroCP0Q7tG4NHquaXILmqJ0TjNUAvIcC6TMSjFdJ44A90MLhRHT/HYjvv2bVpiMK8o4FJqPM9XeAN9H1awYqB/NVVidYJaage88uaI7Q3MXITmguWp6PfoPu+x8Bv0Yl36w6jUcL16PQPXmX0r8bjHYwmFkBNDdw0A9lSp2JLvbOHDaztpgAXAkcjSb50cEps6b2A05BD5f74O16tn3XokyhH6AtttGBxyHAX6BtqE8Hj1UNLgIuJ82ukkZUMuFXwGPBY1XSeHTvPRztBtsZJ8WY1ZI+wFGozv084C3gtdLrI1pX9qDW7Q1cgeaVbbme1qH3pw9a6OyMg+nVZjS6745Huxj2LP25N17MNiuk5gTTdwOuQoH0ITjoZWZtcwaqN3Yg3kpu6U0BzkOB9F54AmvNdw3ahnsW8aWo2gF7AX+M6qh6y/fWHY0WOVLsGgBld94GPJBgrEoYg+63hwCT0AJ2pyxPyMwy1YFNpSSOBF4HXgReAT7EtdVb4iSUlFHJhclOKOHjVODBCh7XsnEgCp7vgyo77IJKt/j5w6zgthdM3xf4a3Sj6B1+NmZW7S5CpRJ2xpMIS+8cVD7jMJyRaS03B/gN2pJ9GPFbcTsBx5XGdWPuLdsTBdInkCZAvAp4BLgBWJxgvLYYiBZkjkWLh+NwEN3MNqlDO62OQ8/8hwLPoF4QL2d3WoWxC9q5H3Fd7Qh8D+0ecH374hmEPh/7o6oOE4CROCnVrKpsK5i+P/D/AiegQvtmZm1xJfB3aDJhltrFKJB+EJ7MWuu9ijLU+6JAbnSJoB7AuShT8CbUrMxkBPpeH0WaXU4bUIDpGtTQL8/2RBn7J6EHee/CMbOtqUNNto9DDTT3Qkkvr1C8nhApXYoCplFzyoPQwv3tQce3yhuOMtD3RwtUB5CmNKCZZWBrwfTdgZ+gSbjLMJhZW50N/ANqrGKW2lnAn6OJrQPp1la/Q+Ve/hRtk4/8TNWhDKdLgS/xQ3VTp6MShH2If1DdiGoKXwc8HzxWWx2DfjeT0YKDGyubWXPUoWtGfxQk3hWYimt3b8lBwAXELqgPQKVeXgZmB45jbTcMLUIdihZAJuIeg2ZVb0sT7P7AZahWlwPpZtZWuwM/xYF0y8YhwI/QFksH0q1S7kHlXr5HfNZRe1SioxxQfyZwrKI4B5UNG0H897rccPQ28t0MdiiqiX42ephPschgZtWnC5ozDUa11QejmupuULrJJej3EnmN7YCu5QfgYHpeDUCLTkeixt77oZ1gZlYDthRMPws9oEQ31zKz2vArtO3NLLURwOUog8jZmVZJc4BbUWP2k4GeweN1QU2sLkENSd8LHi/PJqFFjN1I0/tgKWo2ei+wKMF4rTEKfQ4vQFvMnQxjZm01CF1XhpRe04BPMj2jfDgSlcRJMa8cBkxBO6K+TDCeNd++KIB+BErc6YeTdsxqyuY3gYNRbc4BGZyLmVWfv0Vb3Ty5sCycCpxIfKNIq01voTrm/dHW3ujPWW/Ux2YBsILabEi6G2r4dhBpAsargKeAO4BPE4zXGuOB01AgfQ/i6/ibWe3oiq63/VBw/Wbgw0zPKHtnEJ+V3tSx6D24L9F4tm0jUE30k9DCyk74vmtWkzYPpp+EVte8LdTM2mosKq/hmnGWhX3Q4nB/fE+zOI+iAEM/FMiMzlQbhOqELwB+HTxW3gxDuydPAHYk/nu9HngNuAU14suj8cB5pdfOeAeOmVVeO3R9uQTtXL8WeDvLE8rQ0Wh3VMokjXLflBeAxQnHtT90IHA8WuDYG5d0MatpTSfdk1CzImeQmlkl/DGq2WqWhSmogZaDSxbtMbQFvjfKWIoM8rYDxqDs7C+B+wPHypsT0ULCUOLnqg3ATJSRPjV4rNYahX4fF6HFa8/fzSzSUJSk0AUt5r6e7elk4mSyud4ei4K4tyYe12QICqRPQQsqQ3A2ulnNa/rAdxDK5DMza6ty/VZnpVsWxqPJbi+clW7xFqCa2tNQfe3G4PE6oeZwF6DmZLVgClpAGE+aB9gFaEv9YwnGao2hqLSLA+lmllJ/4HTgT4E9sz2V5A5EzzZZlA7sBlyFFuwtrd2BC4E/QZ/94TiQbmZsCjLshWo+eTJuZpVwKs5Kt+wcAYzGWemWzgfAXahJ2OoE4/VAOwrPBXZNMF6WDkKB9IlA5wTjLQWmo6z/2QnGa40TURPWXfDc3czS6gOcAvwAGJfxuaR0HkoWyipJY19U5szSORS4DLgcJS+kKDFnZgVRDjSMQo0UzMwq4ThcR86ycyjQF094La1nUdZefzSn6hQ8Xj9Unm8BsLz0z2ozFpUymQT0JP47vQbVpb0DNZjNo3IgPUWNfjOzLdkRXZtXAr8C5mZ7OuEORz9vltfcLqVzeB6YkeF51IrTUZ+WSahuve+3ZvYd5YeSXVDgwcysrXbGnc0tO+NQTenoQKbZljwD3AnMAjYGj1WHtnyfBRwTPFYWBqLsxymlP0cH0uuBd1Eg/cngsVprb9QEcCK+x5pZdurQdfkC4OyMzyWFq1Cd7CyTNNqha/+kDM+hFpQbvv4AJSwMwYF0M9uCOrQVfo+sT8TMqsbeKIPQLAvlxWFnpVsWlgAPoxrqi4ivn94B1fM8HzUnqyZHoTI2o4kvZdKISrrcAzwdPFZrDUS/j+PIpmavmVlTdcAwFHg8PdtTCTUFXXfzUFKrL1pkrqXyOimNQItDV6GyLn3w84SZbUUdKsUwKusTMbOqMRY3HrXsjMKLOZatz1FQ9klUfiU6oN4FOARlCO4bPFYqR6GfZy+gY4LxlgAPAQ8CCxOM1xqHoF0IXiw0s7xohxpDX0H13H+a6o8WMfNSK7sO3QsOzfpEqtBIlJhwJWry3j3TszGz3KtDQa8hWZ+ImVWNYaRpEme2JYPxYo5l7w3gduA1YF2C8XqjxmRno0zuItsDPdAeTpoM7JUoG/0uYGaC8VpjLCrvkmXzOzOzLekCHIyuUYMzPpdKOwz9bHkq87EjaoY6NOsTqSKj0AL+91FTd+/+MrPtao/qyu6Y9YmYWdXoQ5pMQrMt2RF9/rIMODUC32Y4vuXDo6j2Zj9gT+JrXA9EmcvzUd32JcHjRRiKGqxNRjsno7/H69HCx83AK8FjtcUU4AjyFdAxA93rGoGGrE+kRu1APhbY+qDr9hvALRmfS6UMQiVVBpOP33FTh6Hf9zVZn0gV2Am4GDX2Honvs7Z136J7ne93Buhi0QHomuE5bERZQStR8ydLq4gP25Zv3ch20tkArCq9UmSEWr50JZuJcH2T15rSawMOqmct63nFI+iBfEf0wBZ5bSz3wbkABdTvDxwrygloS/0g4u8jDahR7O2ozn1e7Q5chHYfZHFvbUBz9OXovrqB+NJF1nozEo+3CO3oyEM96VqyA/qdd0bz7o5o7tO+9O+zuFaMRIuhbwPvZzB+pU0EjiSfu227owaZT6DSctY6Q9FOuEvRHK0IgfQG9IxRfs7dgOJpDWQ/5y2C8pymNb4GPqUYnxOLt6Y9utmm/kCsBN5DN9tZbJqgb8SBh9RmZX0CVnU6kP6hqh5dU94BPkY3u9Uo69BqSwfSPkTWo3vaZ2iCNQd9/lYBa/E9LWtZ179eBNwNDEdB4uhmVu2B/dB2+4XkO9t6cyehB9pxpJmXfoVq209NMFZbnI4aK6e8rzYAS1FT1rnAF8ACdG1bg+brlk/LEo83Hd3/dkg8bq3bAV0nu6KFtn5oEXIYaqLYA5WqSPmM3xE4ADiZ6gimn4Xu3XnLSi/bB53jP2d8HkXVHyUfXEl+A+kNwAo0X/kaxcxWAItLrxXoWWM9Cqr7uXf7yg3nW+M5NDfK6zXB0ppbvmik+kBsQPVD7wNeRYHcLxONbWbVpxFN2H8HvIge6L7I9IwsazuQ7qF+NfAR+uy9hD6LHyYa24rjU7TtfQhwLPFNrTqVxikHPz8JHq8SJgCXoYWAFGXClqMyPLeT73noWOAc0mVGNqIFoHeA19Gc/UP0GTbbkpdKL8veXmh30q6l194ouN6TdIHCwcBxaF70QqIxIxyPdkrlMcBa1g5lVU9HCUXWMmei7P68BdLXoPvwgtLrcxQzm43mK0vR7kNL7/XSywxIe+FYiTKAbgSeSTiumVWnRpTx+Qvg+YzPxWrPUvS5uxM1L8w6A9ry7WXgBpQ5uC/xAeOeqBnpfOA6lNWUV8NRGZPjSVN2cD3K2L8WLYbl2RSUqZ8iK30tCp5PBx7DD4xmRfNu6XU/sBtanDwIOBRlq/ckPoGuDgX1j6LYwfSrgAHkPwN1HNoJ4GB6y5wL/Bn5qZFej0rvzkKlut5BC9mzcJKYWW6lunh8A9wE/BLV1TMza4tG4F+AqylG1qVVl2Voh9UNFPth0dJ6AAWO+6MHuOgA6QDg+yib6Y7gsdriDOBCVJYg2kY0D72OYmTTnot2GkRbjMrd3IIWB82s2D4svV4Afo+yrA9FC7rRzbD7ogaZh1CM6+zmzkOLAXkIsm5Pd9SI9DHgzYzPpSgmAX8FjCf793gNyjx/H3gLVW74CGWmm1nOpbiAbAAewoF0M6ucm1AwPc/b8606rUEPLb9AfT/MWuIOFFC/DAUcohuSjkPbmL8Eng0cq7VOJ10GYLmEyU3AXcFjVcJRwB7EL7rMRYsLV6Mt5WZWPT4rvT5A5ZqmoCBil8Ax61A970MpXjB9EOrd0TPrE2mm8k6Ao3EwvTnGA3+NSstFLyptyxqUdf4q8BT6njgD3axgUgTTXweux4F0M6uM14B/xIF0y8Y7KOj0dsbnYcW0BPgtqtE5mfhs7DrgCOAKFEieETxeS+yHtlnvTJoyJivQjpIbE4xVCecRm5XeiALpvwR+GjiOmWXvNbRYNg+V1ZpAbP+OfsDBKKj+duA4lXYCMJH8l3dpqhdwKvAIWjSxLesH/DGq6Z9FIL0RlZn7FJWaewI1tHSZSLOCig6mf4MuFE8Fj2NmtaEBda13MzTLwnKU0ep7mrXFTOA3wEDgQGIzBEFBgTNR1tMvyMeD20iUMX8YaRI71qJ+Pb9CJU2K4FhiFxkWAb/GgXSzWjEf+N/AKrQ76iCgW9BY5ez03SlOMH0kcBrQm5hgemPQcUGL0yfgYPq2nI9K36Vocr65etS75kXgXvQcUZS5iJltRfQDzEzcbNTMKucZ3GzUsvMuDqRbZTwDDEX103cmfj7WFbgc1U+/Nnis5rgYZV6neKjdiOqR/oL8NxwtOxoYTFzgZRVwG/A/go5vZvl1K0pO6YAWdKN2wAxFJUiephglpI5EWelR9+PP0SJ6xI6ALmjHwUO4GsCWHA38mDS9WZpqAFaiBaXp6P15P/E5mFmQ6C1Mn+NGRmZWOQ/h8i6WjUYUSH836xOxqnEravi4CD1wRRsM/CkqL5Oli1FWelRGZFONwBxUmunJBONVyiTiAjoNaGv51UHHN7P8uwO4GfiYuPtPR2B/VNYs74ahevKDiImPlHc2vo4WeCPsCVwSdOwiG4PqpO9E2vI9G9COwFuB/w78/ziQblZVIi8oq1DDEzOzSliPs9ItO2txcyervBvQIuEKFPiNtjcKqE9MMNaWHA38BbFZ100tQxnYecjGb4nDiCvxMh+4BmcvmtW6R1AfiUXE3X92R8HMvDsEOJyYRcxG4D3gHnQvWhswBminwfdQPXzb5FJiF6i3ZDXKRv8V8E/AYwnHNrNEIh9k1qCHGDOzSpiPMjvMsvA1euA0q6SFqIbtS8C6RGMeB1yJ6sOmtCsKpO9Dmoaja9BCRdEysPuh39UOAcduQFvNXwk4tpkVy3zgAbRTJer+0xcYh0qa5dklQB9iYiNrUA+5N1CW8qvEZacPQSXUTCaj3XCRzbybakTPC48CPyu9ilDiyMxaITKYvg5lWpmZVcIS1MDFLAtfky7YabXlLZS99AFxD9hNtQcuBC5IMFbZUOAqFMhPkR1WjxYo/g2Ym2C8ShqLaupGzNEXo+BZHprQmln23gIeRKVZI8q9tAN2I9/B9IuBQ4m7N32Cgqtlv0bPNBG7AdqjAPJhAccumtGopNwQ0uyEa0D31jtRSZe7EoxpZhmKvLB8S5oty2ZWG1bia4plZzVpAp1Wm6ah7d9zSHOd64EeMi9KMBYoU+4S0mSHNaA6wP9OMUszjSVufv57itOE1czSeJnY7PRdUePNPNoJ+BHQM+j4jcBUlI1edi8qWxlVq34U2fdGyYMz0aJChwRjbUQL97cA/4Jq45tZlUvZhMHMrC0a0SKdWRb8+bNoV6P63ktJE1DfCdVPPzp4nPNQVvqOpJl3LkALEw8mGCvCGOJKvDyD+xmZ2XfNRsH0qMXcnVBjzzw6A/USiSo9NpstZyjfjXYKRfy+uwMnomz7WnUQcA5KHIied2wEZgE3oV0Hs4LHM7OccDDdzMxs+xxItxSuQVnqqxKNdwDKytsn6PhHAj9E261TzDmXosDF7QnGirITMYGd5aiUkJnZ5t5EJV8iduB1RaW+8mYscBbQOej49ajJ+Jauu6+gHQFROx73AI4POnYRnAeMJz4rvRxIvx4t4s8OHs/McsTBdDMzM7N8mIMym14C1icYrw44Cfg+lW9IuhtwBQrYp9hmvRrVpb0O+CrBeFEGEJOZPpdi/17MLM5M4B3U76zS2dJ1KJg+rMLHbauTUcA14noL8CFqOLolc9DCeVTt9A4o637fgGPn3YmoP0v34HEagC9QRvrNFK8/i5m1kYPpZmZmZvnxCspQT9WQtBtwLtoSXSlDUVO3E4jL+muqHtUDvwYFMIqsB3HB9DUBxzWz6jADXSciduINJT642RK7ooXkqPJjq1Ejym2V1XoWeJu42um7ogztWnMmWriJbHbeCMxH7/HtqLycmdUYB9PNzMzM8uVe4EZgHmnqpw9ADULPr9DxTgfOJk2d9EYUBPotqgledF2JCaYvATYEHNfMqsMslDEdEUwfjBZu8+JolLUdVSv9A+Cx7fw3s1Bz0tVB59AeuAA4OOj4eXQKcAjxn7UlwD2o4ejnwWOZWU45mG5mZmaWP/egJmVfEx9QbwfsDFxO2xuSnoWy0kcQmxlWtgBtpd9e4KIouhATTF9LXAakmRXfB+h6GnG/6UuaXUrNMQLdpyKz0qcDbzTjv50KfETctXkouq/XilPQzxw591iN5hu3offOzGqUg+lmZmZm+TMf1eF8jLjMtaY6AgcBlwJ7tvIYhwLfK/39ThU6r21ZCtyPMvkXJxgvhahmx1F1gc2seiwmpl9HN9L0zmiOE4H9iQm4NgKfAI8387+fj2puRzUdr0O14du6SF4Ex6IeLZHlhOrRIsntwOuB45hZATiYbmZmZpZP7wLXA6+SpkRHN+B4tDV8eAv/7s7ARWiLdZcKn9eWrAGeRFnpnyQYL5W1xATUuxFX0sDMqsM3aPG20tnpXUizU2l7RgF/RNw9qh7dl55vwd+5GwVoo7LT+6K+KAODjp8Xx6N5S1R8qxH4FGWkTwsaw8wKxMF0MzMzs/x6EtVPj9wKXlYH9EcNvKa04O8NQg1MTyRNnfSNwJsoc/+V4LFSW0VMML0faXYLmFlxrQbWBRw3L8H089HOqaiFxXnAAy38O0vQvWwZMSV2OgKTgIkBx86L/YADgV7EzT+WAQ9SPSXlzKyNHEw3MzMzy7cn0Lbi+aSpnz4KuBAF1Zvj5NJ/O5Q02c+zUOOvqQnGSm0FMcH0EeSrAaCZ5U89MYu2Hck+7rAX2nXVMXCMB2lZVnrZk8Dvibu/jwQmo8XyanQEMJq4+Uc9Wrh/CDccNbOSrG9qZmZmZrZtC1G224NoG350QL0jsDdwCXDYdv7bk1CAYmdigxRlXwJ3oQZv1egrYoLpw6j+bf5m1jZ1xPRXaCCuH0RznYUWiqMCrvPRLrLWmIvu8VHZ6Z1QGZTW9kPJs6EoK70vcbGtOWjx/oWg45tZATmYbmZmZpZ/M1CtzmeI2Ya/ue7A4agO+i5b+W8mAheX/tk5wTmtAB5GDUdnJxgvC7OJyQztgRZIzMy2pgsx5aDWEV+mbFsmomByVK30DcCdwDttOMbzqHxZ1O9pDHBG0LGztB+ao0Qt5q9GOweeDTq+mRWUg+lmZmZmxfAyynx7E207jrYjqoN+JqqL3tQoVH/2KKAn8XPK9cBLwB3A28FjZWkWMZmJdahu7viAY5tZdeiFAs6Vvp6vRb0usjIZXfsisu5BTbBvbeMxPkI7rr4h7h5wOnBkwLGzdAAwhLj39iPgEZTQYGb2fzmYbmZmZlYcD6JmZZ8SX+6lDpUHORsF1Zs6DTgF1WCNnk82AB+gOulPBo+VtU+Ie1/3ozq3+ZtZZfQjJnt7DcrezsI+6P4Vtei7HtXSfrMCx5oOzCSuJM4w4IdBx87CWGB34t7bVWjHwOsBxzazgnMw3czMzKxYHgXuBhYRH1BvD+yGyrmcUPp355Zeo0v/f7Q5qMRNtQfSQQGZ5cS8rzuiXQY7BRzbzIptJ9RXIeKavpw0u6m25CS0iBh1r/oU3ZMr4UNUmzsyi38KWgyvBnsTWwf/Y1TeZV7Q8c2swBxMNzMzMyuWOahu+GPAygTjdUJbqb+HstouRg+xKRqOfg3cjzLyFyYYLw/eJ26b/3Fsv6msmdWeUShzOSI+sBDVnk5tLCpH1jXo+OuAJ9A1u1LuInaHUjd0Lx8SdPyU9iSuxMsaVFrvrYBjm1kVcDDdzMzMrHjeRuVeXkXbzKP1AI4F/grVXE3RcHQN8BSbggu14jnimtD1Bf4I2Dfo+GZWTOOB4cQEJhegkhmpXQLsTFzm8lxUmmVJBY/5OeqNErn4cDBqMF5kg4FxxJV4mYVKvMwJOLaZVQEH083MzMyK6UngJtQYKyr42lQ/VNqlO/FzyI1oweAW4JXgsfLmOeJKItShzPQrgRFBY5hZsQwC9gAGEHNtn0f6zPQD0C6qDkHHb0AlQF4LOPZtwDvE3df7AacCI4OOn8LO6B4WsVBSnn+4VrqZbZWD6WZmZmbFNR24HQUrUjQkLb8iNQKfoYWCB4PHyqMXUTZc1PvZAbgIuAwFVcystu0GTEAlvSptAzAfWBxw7G25BGXaR92vvgHuoLJZ6WULgDuBFQHHBt0DDgP2Dzp+CjsDQ4nZSbEEBdM/Czi2mVUJB9PNzMzMimsJcA/wELCU+IB6Cl8Bv6M2A+lljxDbhK4H8OfAFSgr1cxq18HALsQEJr8Cvgw47rYcDhxPXHmXRuBhYptiPwa8R9x9YBjKTi/q9X8kWgyOiGd9ArwRcFwzqyIOppuZmZkV26eofvpzqM54kS0HHkXb3FMHYPLkXuJrDPcB/gYF1fcJHsvM8mkScAzQi5jYwAxgUcBxt+VM1JgyKtaxAPhV0LHLZqJF8uXENaQ+Fjgw4NjRhqLFgIjeLeuBD0svM7OtcjDdzMzMrPheRWVR3kXb6otoLao/ezN+kH0JvZfRtfB7oaayfwucDgwMHs/M8mMIcCJaTIuqLf4haYPpR5VeXYKOXw9MRffcaE8BHxG342wQKofTP+j4UUagBqQROykWoXtv6rJEZlYw7bM+ATOzZhoAnERMbULbvjVoQl+rXe0HoUDTgcC32Z5KTVqNtjvPyPpEcu4BlK3VBxhLseZ5G1Em3s0ogGCqhT8RlWSJ1BE4G5V5uA8F8j9AdY7NrHodBUwBegYdfw3wMerpkcpJwBjiSrzMBu4KOvbm3gCeAPZEC58RjgWOQ7vBimIYei6MCKbPx4v5ZtYMRXrIMrPatjdwddYnUcM+A/4rcGPWJ5KRccB/ojrqURfRfOCfcTC9Oe5DD5oXo8ytqIBCJTWgYMsdKLve5BHg+8ABxL+PdcBeaBHmDRRQfx/4HJU0+Dx4fDNL61CUlTyOuOvLZ8CsoGNvyYHAZKBr0PHrgcfRYmMqDwDnoEXViKoCvYAfAM9SnAXUQaheeqWD6Q3ofpfyM2tmBRUZTO+Ksmm+CRzDWm8+elAyM7PtqwM6ZX0SNawTxQgK58EClNE8FDgZ6E2+y/o1osapD5Mu268o5gJ3AnsQn51e1hU17zsIZWB+jALpC4EVqBTPBmp3h059k9d6YCWwDD3vLMzutMxaZA/gcuAI4sq7NAKvkzYweS5aHIi6580FppO2BMjb6P44mrjSNfuhcj+/DTp+pQ1Euykq/T6vRve7uRU+rlWHPYHx5HtObek8HRlM3xHd0E4OHMNa71EcTDczM6tG76IM74Eo+7BbtqezTauB59Gul88yPpc8ehiVYDmItDtKO6Cg1LjS/16PGuGtKf05upZ7Xm1EiwkbgHXod7IE+BoF1b9EgZh5KMDu0nSWN7sBVwJnERecBX033kANslM4CP1MUdfJDajJ9xtBx9+WG1BMZVdiAnmdUfb786jcWp71A/qi8mSVthgtIJttyRS0iyNqAdKK5azISXl7FFDfMXAMa70+WZ+AmZmZhXmCTVuh9yDmwbOtNqBa+DeixqP2hz4FbkE1gAeSXUZUJ1Sj1rasEQUPFwBfoP4is4FPUHBmEQ6sW/b2Q6WjLiR2t0sjqjudshzKVaihatQ1cgnwENmUQvkI7VL6D0D3gOPXoSa0R5H/YHof4uJLS/Givm1ddzSvzuN82tLr6JrpZmZmZtXpFmA4qom6E/nqldOAgo23AA9meyq59wgqvXImsZmk1np1bEoi2p1N5Ys+YVNQ8QMUWP8io3O02nYicBFqph4RkG1qHfAq6QKzJ6OfL7Ic3IvAC4HH3547UWbsvsT8nP2AU1AD8E8Cjl8pvdGcJqL56HKKUzfezDKWp4cqMzMzM6usO1Ej0vPQw3Ieaj02Al8Bd6OGqbZtc9Ciwx4oUOv5e/7Voe9bP2B/lLH+IfAmCjJ+gJvcWRq7oozjM4mtkV7WiD7bL5IuMHk+Kv0RdX9biUqtLAo6fnPMRPfLXYjZVdAOOKT0ynMwvReqlx7RfHQ5LvNiZs3kybiZmZlZ9foMlVEZChyH6qdnHVBfBTwO3IybNjbXo8AE4I+JLWVgldceGAEMQ4H1g1FZoxeBd3CmusXYFZiIdrUcjz6DKa4ba1EG95sJxgI4DX2nouIaDeh+NS3o+C0xHTgD3Qsift4+qHb6E+Q3Q7s7MTsr1pO2sayZFZyD6WZmZmbV7Q3gOlTz+gCyrfe4Afg9cC0wI8PzKKJ7gNGoIWnvbE/FWqEOZc8eCeyFAp3PAU+jxn9mbTEALZaOQIH0fdH1PuVulka0gPssKuMVbRAqTTKYuIWCRcBvgo7dUm+iwP444u4BR6DFl+uDjt9WXVG5s0pnpq9BO+bMzJrFwXQzMzOz6vcwCjj0B8YSW1t2axpRAP0aHDxsjZnArWiXwZEoqGDF0zSoPg4FO8ei78SnGZ5XawwkpuSCbVsduoZ3RmUv+qHrwk6oWfFYtPCWeuF0BVog+n2i8Sai4G/noOM3AI+hAHZePAJMBvYk5j7eA7gSeAb4POD4bdWFmPd7HbAs4LhmVqUcTDczMzOrDfejrMUrUBAsdamQBajkzF2Jx60mz6BszF4o8zQqiGTxyuVf+qLA50hUzuflDM+ppU4ADiWbxbla1g4FyjuhbPTeaKF0EAo2ZlEGqh71BZhGuiDsWWgBIernnU/++nq8gHaz7ExcQ+r90A6onwYdvy06lV6VthFlp5uZNYuD6WZmZma1YQlwEzAcuICYB9KtWQ/8DgfSK+EJFEzvhLITsyzbY23XDdVA7ocCgwOABzI9o+Y7CLiI+KaW9l115O85fjGq6Z0qK/0o4ETiPnv1KMv+raDjt8VdqKHscGIWEjqgOcJDwEcBx2+LDuizX+mfeyOq929m1ix5uwmbmZmZWZxPgadQRl/KYPoalLE4L+GY1WoJMBVlpV+G6iM7oF5s7VBmei82lU55nPw36C1nSDuYXttWA6+gcmJLEo15FcrGj6yV/igwN+j4bfEKCnRfQdx9fCxwKvkLprcnZidMPSr1YmbWLFlsATMzMzOzbAwkbUO6ss4o+9YqYwEqP3AT8B7OqKsWO6Ia0FehQNbQbE/HbLvqUcD1d6jZdQpnAccRdx9rQBn2LwYdvxKuRuV0GoOO3w04GZUTy5Nyv4BKa0Q76MzMmsXBdDMzM7PacQaqhZo6k7kLyqK+IPG41WwOcDdwPSpFsDrb07EK6QrsjwLqZwBDsj0ds61qRAt79wBPJhpzMLqX9AocYxVarJwdOEZbvQvcS1wAuA7YAzg66Ph55EbKZtZsDqabmZmZ1YaTgctR08MsGgaOB34ETMpg7Go1BwWyrkWN6ZYSl6lo6XQC9gKuRBnq/bM9HbMtWgE8ghb1Fica83i02BQZx3gd9abIu7uBWcRd83uh689uQcdvjQZift46XC7NzFrAwXQzMzOz6rcfynTdnezqG7cDJgI/QHW+rTIWouz0X6I6ugtQMzUrtg4oiHUVWggzy5M1wNPAjagXRwrDgdOA3sTFMZYDvyH//QpAO5KmofciQh1wAHBM0PFbo6H0qrT2qBydmVmzuAGpmRVFI/Bt6WXpRWWCFEUj+h3485eNemIenmrFKNSo7DCyf1jsChwLfAH8Gwr8WmVMRU3z5gOTgXHo923F1R6VWvgBsAx4INvTMQN0T34JLeC9knDcSaiGd1QMoxF4HmV8F8WjwIlooTxix1kn4BK0AyHVosm2bCy9GqnsgoqD6WbWIg6mm1lRLAXex53Ws7IQ+DLrk8jQV8DLKGPJAfX0lgIzsz6JArsQOAlt2c7DrsQ+wDnAXBSMscr5PSq3MAsF1A8ABuE5f5F1QM17fwjMI12TR7MtaUSfwX8nXZ10gGHAKahmetR9bAlwQ9CxozwNPAeMQU1DI+yD+p38t6Djt8Q6YurEd8CLz2bWAp5Ym1lRvIVq/c7L+kSsJn0G/AwFdB1MT29J1idQYBcD56IARBZ10rekDtVtvxxlpt+X7elUnc+B3wLvoUWUY1F2c0/ysZhiLdcJOAJ9ZxbhuZBl503gX4AHE497CNpdFZmV/gxpM+0r5UF0rR9FzDW+A3ApKiP2VsDxW2Jt6VVpnYEdA45rZlXKwXQzM7Ptq0db7FM12DKrhKNQ8G0c2dVJ35r2qG76VWjny8vZnk5V+j0KrL8JHIea9u2Cg+pF1RU4Dy3q/jzjc7Ha04Cu0/8K3JvB+JcAA4jNSp+KymQVzeOoAfUI4n4/I9H1J+tg+prSq9KJLV3RLi4zs2bxRNrMzMys+uwBXInqy3bJ+Fy2pgtwEKrnPibjc6lWi1GA6J9KrxuAF1HZLvchKJ6+wI/Q98YslQ3AE8B/IptA+jnEZqVvRAsFrwYdP4Wb0PU+qr9RO9QI+ZCg4zfXKmB1wHE7A/0DjmtmVcrBdDMzM7PqMhRtyZ4E9Mj2VLarJ3ACquveL+NzqWYLUVD9J8B/QfWO70FZhsuo7QbTRTMWBdTNojWgniVTUSD96QzOYQTwZ8Tey75BDTY/CRwj2lPANLQwEGUkqlufpeXACiqfmV6H+srsUuHjmlmVcpkXMzMzs+pyBnAasVviK6UO1XO/AJgD3Jjt6dSEp0qvEcDE0ms0WoQZgrLzupOfGvv2Xe3Qd/xh4K6Mz8Wq1wbgC1Qn+xrgo4zO41S0wyryevQOuiYW3bWovFtU7fTuwPHoM/FSwPGb4xsUUI/oX9QT3QNnBBzbqkMD3tVnJZHB9I3ASmK24VjbLc36BMzMzKzipgAXoQyyogRD61C27RWoXu0T2Z5OzZhTet2HAujjUVbeKLQQsyPQGwVQOqG6+x2o3WScduhn74yyZDuQ3WJVD7TL4AXUxNesUsrP8O+ga8OdqOltFsaiEi+dA8doQItSRc5KL3sVLbL9EOgYNMZuKKCeVTB9GQqoR+iDFparYWHFKm8ZmjPlrQeRZWNd5GR4Gaqp9mTgGNZ6RWyuYmZmZlu3P/BHwF4Ub7LfAZiA6rwvAt7L9nRqzuLS68Um/24oasjWB+iGAuqdUZBmh9QnmAN16HfQHS0+DEC7KkaW/tmetAtYB6ASSdcnHNOqVwOwDmWjv4ie4x/N9IxgMmpUHXm9eRtlWleLe4GTUB+SiMW+LsCZwP3od5faYtQsdgOVn+f0x2VebOueRwuNRUlUsVhzI4Ppa4A3gN8FjmFmZmZmyuD7PmrSFpnFF6kb2qL+BfDL0j8tO/Nx8sW2DEDfu33QQtA+KBDThTQP23VoN8d0nJ1urdcArEdByreAx9FnalaWJ4WC6Ceh3TFRO0BWoP4R1fT9+RAlMw5B99QIuwFnk00wHdQDZAW61lbys9Ed7cwaBsyr4HGtOrxSepkBtbtN08zMzKxaDATOBU5GpTnyXid9W/qjrLf5wK0oA80sj74qvcrlDk4DjgWOREH2TsR/FycAxwA3B49j1aecib4Y1UN/BZXYyqp8x+aOQp/vyIWpl1HTzmqyGDVTPRpdhyKuQe1Q0/CHyCa4uBD9nAMqfNxyD5dxOJhuZttR5IctMzMzM1P90rNRNlU1zO1GoQf1SRmfh1lLPAD8GfDPKLN3GfGNyjqiHglmzVWPemd9BjwDXAf8DPg1+Qmk74Sa7PYl7p62FLgDBWWrzSuofnp94Bg7AZcGHn9b5qP3LaIJ6RC0K8LMbJucmW5mZmZWXMegYNruxJeWaCz9MzpgXwfsDVyCMtBeCB7PrJJuQpm+lwKno7rzUd/NdsC+wMEoy9ZsS+qB1ahx45fo8/ke8C7wAdk1GN2aE4ADiYtVNKJgc7XeW75CtdOPRTvXIu7ZdcCpqKRv6oadc9HnOCKYPgD1nRlI/r4XZpYjDqabmZmZFdME4GIUSOuYYLwVKCDTm7harGWdgMNRBtoyFPAxK4rXUImiVcAFqJlrVEC9O2rU6GC6ldUDa1GzvFUoi3c2CqJ/hOqhv5vVyW3HCOByoGvgGMuAh4FPA8fI2v3A94ApxC2A90Ml5t5HAfxU5pVea6l8E9IuqCb8rjiYbmbb4GC6mZmZWfGMBs5BGXzdE4y3FgUI3wIOASaih85IO6Ig4XwUFJoTPJ5ZJX2OSmfUoUWvqAzRjqg+8i+onuDPRlTPO7pMTlF9i7KrG5q81pdea4HlKLg5G30O56LPxjzy/xk5D2UGRy0+NQDvAM8HHT9PrkWL7QOIu/ZMQvOBRwKOvy2fowXL7lT+ZxuLfqZnKnxcM6siDqabmZmZFUt/4CRUUzYqQNdUPcpmvA14GvgC6AXsQuWzwja3E8p8+xLV9jUrki+A64E+aPGrZ8AY7dDi2jjyHyhtrqWo7vMqYko5FF0jCpxvKP1zHQqgL0NZ6MvRTqKvUdCxKPZEZcsid1qtQYHfvGbmV9I04HHgfOLmCSPQovcbpM1OnwksQHOESusP7AOMQbs4zMz+gIPpZmZmZsVyKMreG0t8IL0BZYTfAzyGHl4fQk26egDDia/VvhsKsCxCW/PNiuQj4GYU8D6MmAWoLqjGdLXUgJ6HFiHmsKlXg23yLbo2b2zyWod6TBTZWSiAGXlP+QTdw2rF9cBR6J4dMV/ognbI3Ufa2umfoMXK/an856U96tsyEQfTzWwrHEw3MzMzK45DUGB5P+LncY0os/FR1MxsQenfzwHuQo0VT0NZt5FB/fYoUHg+ynx7LXAsswjPAnej7PGIoFZnFFSqFquBD1H2qdWGCWjHVWT5sHrgTmBG4Bh58zQKcp+HepFEGIeakaYMps9HAfUVQF8qf00dDRyBGtV+UeFjm1kViM5mMjMzM7PK2BUFlI8i7qG4qdUo0/UO/jD48C4q+/Iq2jYfrRtwPMpcHJ9gPLNKewZ4CWURV1oHVHZpcMCxzVKYjHZbRWalvwf8LvD4eXU/WgyP3OVxJto1l9J7qARcRCmobsBBaJHHzOwPOJhuZmZmln9DUObXqagxZ/Qcbj1q0nYrWy8d8RQKtL9f+u+jDUAP7CehrHizIvkQmI52e1Q6qFWHrgvDKnxcsxQmACeiXhxRVqOSJ0WqIV8prwEvEnufHg5cGXj8LXkH+Iy4RsU7A0eiuvBmZt/hYLqZmZlZ/h2NtmkPI37+thHVCb0DlXfZlumonvpsYjJuNzcGuABtvzYrmndQUD0iQ7QTMDLguGbRTkTNRyOz0t9ADTlr0TxUri1iIa+p09CCfyqzgA9Qw92In6s7cDgqq2dm9h0OppuZmZnl2/HApcDuxDf7bESNPh8Apjbjv1+MAu7TSn+ObhZYh7IYvwdMCh7LrNLmodJIEZmUHYGdAo5rFmkMcA4KXEZZiRZ9PwscI++eBt4m9h7dG92bU+4c+z0qYRNR6gVUPusk1AjdzOz/cjDdzMzMLL/2AS5BtTs7JhhvJZvKt8xp5t/5DNVPf67096N1RJnp5wN7JBjPrFIWocz0lVQ+qNUBGFrhY5pFu4jYheJGtCPkuaDjF8UC1AR5VfA4h6Js7lTeBD4mroRNN9SnxrvhzOw7HEy31vqWmO3cOxCfdWdmZlYEI1BJkxOArgnGW49qq96IGoy2xOvATcBbwNoKn9eW9EDbyc9CtVrNiuJLYCGVz6RsB/St8DHNIk1Ai8XtA8dYCTyCsrJr3TSUyR1Zkq0vcDrpdsnMA14BlhCXdb8TcAppFwnMLOccTLfWagDWBRy3Par5aGZmVutOQdvf+5KmTvoM4AbgyVYeYxpqWPoZUF+Z09qmwWix4fgEY5lVynIUUI8Ipveo8DHNIl2CFo2j7m+NwCfA40HHL5rFwG+AZcQFnjug7PQDgo6/Jc+hvi1RjUjbAwcDU4DRQWOYWcE4mG6t1UBM5lknYmvmmZmZFcHpwGXEBhrKGtEW8FtQQ9G2mAr8DpWziHqwbWoscDlqYGdWBGtRMKvS6kizg8WsEo5Etagjs9IbUVb6a4FjFM19wPPE1k4finaOpaqd/gbqRRHViBSgD/qZTgg6vpkVjIPp1lobgTUBx+0KDAg4rpmZWVEcAPwA2JM0pc9WAg+iIPiSNh5rEcpOn0ZMXejNtQMmAleikgFmebcBBdQrnZm+A9Clwsc0i3IaKtEVGY+Yg+qE23fdSmzD8PZox9jEoONvyXT0fkfOOcag3XCTA8cws4JwMN1aayMxDUw642C6mZnVrpHAD9E26RRlz+qBZ4HfAl9U6JifAtcCL5Om3Esn4Fjg+yiT3yzvKh1IL9sh6LhmlTQJNXXsHDjGBuB2Wt7/oxa8DLxE7P15ACrjk8qTaAfC6sAx2qMFgouA/QLHMbMCcDDdWms9WtGutDpgILBHwLHNzMzy7lJUl7NbgrEaUVO2X1L55myvAVejOuyRzc7KegLnlV5medaemAzyb4npZ2RWaZNRlm/kzqsZqCm2/aEvgYeAr4jN5D4B9X1JZSpqSBo55+iKfq6LgF0CxzGznHMw3VprNbpZRRiCb05mZlZ7LkbB9D6kmaPNQ4H0x4KOfz/KUF9IfLkX0GL8VcD5CcYya60uQC8qn0XeSGxWplklHIx6XETW91+LstJnBo5RdM8DbxIbeO6NStYNDxyjqYdR1n1EKdqm+qKF+4uBUcFjmVlOOZhurbUGmBt07OG47qmZmdWWo4AfE19Dtmw5cB1wY/A4v0BBjVRBvlHAT4CDEo1n1lK9gMFUPpjegIPpln/noMbRkVnpH6DMa9u6Wag5a2TTTtC9OGXTzt+hGEX0jriBqLTcBaRrtGpmOeJgurXWYuKC6V2BvYBdg45vZmaWJ7sBf4lKnLVPMF498ADKGk/hV8CjpKmf3g4tyP8ElREwy5sBaBdmRDB9aYWPaVZJE4Azie0Hsgo11H4/cIxq8ShaeIjq4QDaiXMuMDpwjKYeQ/XToxcW69Ci6JUooD44eDwzyxkH060t5hKzjaoO2Bs4JODYZmat4aZuFmUg8KfAkaRpOArwIvCvwPxE480G/ifwBgr4ResAnIIecvslGM+sJXZBNf4r/RxWT7rvtFlr/AlaSIqKQTQCHwNPBR2/2nyBMrkjA891KEnu2MAxNncT8AnxC/h1aDfhj4HLgGHB45lZjjiYbm2xiLhadINRYMF1yKysDgc0LTvt8OfPYlwMnEWahqMAHwI/pfINR7fndeBnwOekqZ/eFbictM3PzLZnT1T2IKLERT1auDLLoxOBk4kt77IWeAItGFvz3Itqp0cudPdD7/24wDGaegMtEqxMMFY7FET/MfBDYGSCMc0sBxxMt7ZYArwXdOz2aAX7mKDjW/FEZHGZNVd30pTfsNpyJmrO1Zc017evgH8HpiUYa0vuBq4GlpEmoN4X+Av0EG+WB7sD+xDzfd+AMk3N8uh84u9183Gt9JZaCPwWWBE4RjvUeDblrvPbgN+j62K0OqA/8Oel114JxjSzjDkwZW3xOXHBdNDW97OAiYFjWHH0Q1v3zbLQB+ic9UlYVTkAZTLtRGymXtlq9HB5d4KxtuWnwD3AugRj1aG66X+FAphmWRqNsnP7UflnsEYUDJtT4eOaVcKpwGHE3usagceBFwLHqFa3AK8R27SzP6qdPiRwjKbmoQboC0izeA/QA5Xt+3t0rTezKuZgurXVx8A3QceuQ9np56EbsNW2IUCvrE/CalZfYFDWJ2FVYwzKmN4H6JhgvHpgOvBrtKssa/8KPEOajLH2wIGoVq9Lx1mWDkE7LiMCihtRjWDXTLe8GYB6WETWSgd99m8OPH61uwv4mtjA85HA0YHH39zD6Odam3DMDmjR4J+Aq4ChCcc2s4QcTLe2mg28Enj89sAVaCu81bZOaBJmloXOwL5Zn4RVhQGolvdxpKmT3oAyzv4XcX1OWmoGCqi/R3yDMFD99DOACxOMZbYl+wEXoEXZiOev9cCrAcc1a6v9gcOJbbBdj4Km/g603nPE107vhgLMIwPH2NyvgZdIM9doagLwn9nUYN7MqoyD6dZW76ImL5E33h2B/whcFDiGFcNk1JzWLLU64ChcB9Ha7jS046oP8fOwBmAWeph8PnislnoC1U//gtg5RNmOwPeBSxKMZdbUSFQv+gjiem+sRfWBzfLmdFTOLPJ+9ylwY+Dxa8EnwKPE9zQ5EH0mUpmNmp9/Spq5RlND0C7Evwf+GDWgNrMq4WC6VcJbxDc8GopWd88JHsfybRJ6GDXLwj6k3Z5q1WcycBkwnPg66Y2o4egtqI5sHt0L3A4sJr6maR0K6PwAlZAzS2EI2vJ/PtohEaEBmAt8EHR8s9Y6Gjie+Kz0e4nt41UrHkc7xyLvxx1RgtyugWNsbjpwPWnmGpvrgsp7/T3qk3MGaTPzzSyIg+lWCTNRqZfom9M4tLJ8BWpOarWnHfDX6LNglloPtE1/UsbnYcW0P/BHwB6kqZO+EngIuANYlGC81liCatxOB1YlGK8DsDeaR7hsk0UbhpJArkS76qKeuzYCzwILg45v1lpXEPvZB2VUPxx4/FryEcpOXxM8zs6ojn5K1wP3k2ausbk6tLB6EfB3qPTL2cDYDM7FzCrEwXSrhE/QJH5pgrGGA/8C/CUut1Cr9kOr+y73YlnYB/gh3qppLTMGlRc5nDR10teisi7Xo3t0nn0C/BZ4mTRNwrqjbMkLgdEJxrPatDtwKdraP5rYZ64VOJho+TMFOAEtYkZZg4K/eb/PFcl9KFEuunb6KWhOncoS4Beo+fnqhOM21Qk9x/4I+BvUGP08lGRhZgUTVbfPas/LqHb6FOIXaXqg7OSJwDWoRuTnwWNavlyCJkXXou2IZql0RNe5FcB1xDZgtuowEDXRngz0Jf4eWQ+8gz6fLwePVSnPAzcA/dBCVXTmfl+01Xo+cCsqh2NWCQPRrodTUX+EgcR+5xuA94GnAscwa6lBaCdWz+BxvgAeQ88EVhkzUPm1XYlb/K9DAeSjgbeDxtiSD4Bfoh4qBxBbfmhbuqI4xi6ofOlb6Dr+Eepz82lG52VmLeBgulXKe8DTwKHoYThaHao/th/asvUQ8GHpZdWvDvgJyvb8OcoyMEulK/A91MvhauAlVIfRbEuORZlHI0jTcHQ2ehB+IXisSnsSfad6AaOIrSlfh96PC1FA/a7Asaw2DEZb9g9B3/lDiKuR3tRaNA82y5PjgIOIvefVo53RbwSOUavuQCWq9ifuXtwbLTo+Strn98eAAej6nGLxflu6ocXXPVGZro9RwH8mShScixrCzs/qBM1s6xxMt0p6Fk2eTiS+sVpZL7SN9jQUzH8FrerORzelBYnOw9KrQ5OwMcDv0M6Iz1AgySxaJ3StG4m2xD6PPn/eamxNHQdcjDK8Ire6w6aGo/ejkg9FW+BZjM59KOpNMIDYQEx7YDdUw/QrvChrLTMQ3Qf6ojIuu6NMw/2Jz0Zv6iNc4sXyZRhwOsr+jfweLEGNR52VXnkLUD+TXdGzdoQ6dL08ivTJcLegn+tHwHji52fb0wGVsh2OFmLnA3NQMH1u6c9fAl8D36BF1A2oX0bR5npmVcPBdKukt9GEfk+U8ZVSb7Rlewq64ZRXdBehG886dNOJrP9WTZYB07I+iWaoQ5+3XdD2uHfQ9sSlqB7eeuDbzM7OQA86KX1Luve8DgXjxqPaj2+gwMYSVMdzQ8JzsS17IMOxJ6Cg8AFA5wTjrQCeQFnWsxKMF2EWyqofhMriRD3El3VFO+q+RPeNd4PHa47JKFtth6xPxLaoHdAFzTsHosDhSNQYPUUZp6bWoWSCon7frTodiXYOR8YZGtH97vHAMWrdNOB84GDi3suuKOHgYdInQ92NeqhcinYVZR1QL+uK7ifjUNziG5Qg+BV6Pl+O5itfo2eNcoyjvvRP27ZG4DlaV95vN/RZcd9JA7jfwXSrtIdR4OA89LCRWnuUIVRuKtaIbi5NV3Bt+2bQ+mB6Pbr5p9qdAJoATSi9GlAgfSWaYFi2UgfT60kfwG4P7F16NQCr0OdvbQbnYt/1KnoISW0kcBYqR9ab+In3WtQ/5Hbg9eCxor0G3IYClQcTP5foC5yEAuoryH530+WoZIiD6fnUHmWkdwf6oD4+Kec7Tb2HS7xYvgwHTkYLopH3vS9R3yyLMxvtvNwVXeui3s/9UEmZnwYdf2sWoTlTO9SLayz5SzRth+YofdHuJ1BsYzUKqjeNb9SXXrZtDSjhsjXB9MnAZWRbGsjyY37eLhhWfHOAO1FQaULG5wK68XciuwYjRfV1G/7uanSjz+rhsh1qeBTd9MjyaQ2aTGY10WmHsmmjM2qtebLKNDoRlaEaQpqGox+iGqePBI+VykPod9cXZQJFv49D0eLHQuAesi0bMAEtxjjzybZlGXAjLi1m+XIIcDixQckGtIj0fOAYJk+hkj2HEHdPag9ciXYavBU0xtbMQQH19igLP08Z6ltThxZxe2R9IgVVT+uf0fqgz4iD6QbQ1RN1i/AoWsluzYqfFd9SvM3MsvMNKu/TmPF5WO06A+3OGk98llMjqqd5L9W33b08l5hP/Pe5HbAzet8ODR7LrK02ou/7/Rmfh9nmLiC+Z8ActHvJ4r2DgtyrgscZje6/WfgcuBXVUf8YP8OaWTM5mG5RbkY339VZn4glNxeXV7HsLMDXHcvOYSi7aSJpdkQtBaaj2vDzEoyX0hy0SDAd/ZzRAfWOaLv5uai8jFlezQKuQwtNZnlxBmomGZnZuwGVFH0pcAz7rofRNSey71g71PfswMAxtqXcr+Um4ANUPsXMbJscTLcos4F/Q8283PSztnyKg5mWnc9Q3WOz1HYFzgYmoQaS0Vahbe53oYe/avQe+vleJM19pQdwNHofd0kwnllLLUFZlNOzPhGzJoYAf078ve8LFNy1dN5EO8Wi+46NQAH1rHyOStVeB7xBfDa+mRWcg+kW6VXgf6FMZasd7+BgpmVnJqr57zIvltJg4JTSqx/x86v1wNsok+qZ4LGy9hT6Od9FP3e0Aaje/SkoQGSWF2tRP4E7sz4Rs82cAuxPbL+k9cCz6F5gad2BklUi59bdgeNRffaszAHuRs1tnyfNrjgzKygH0y3aXcA/A4uzPhFLZibameCO4paFmWi7pksNWUrHoPIgI4ifW21ED7V3AU8Hj5UXT6EH3M+Iz46rQw1AzwWODB7LrLk2Aq+grMmZGZ+LWVPjUHmzzsHjLEJZ6QuCx7E/9D6qKR69oL0bCqhnaSEq9/K/gWno8xY97zCzAnIw3VL4JfBzYGXWJ2LJPA4sz/okrGa9hLNJLJ1jgYuA3YmtFQv6TC8GHgSmopIPtWAxqgs/FTU3j/5utwf2AC5EZV/MstSAsnHL2ZJmeXISul7uEDhGI1pMcq307NyIFvIiy7d2Q7X39woco7keAH6NdsZ9QpqdcWZWIA6mWyr/CPwG34hqxYOo1IZZFp5D2enOJLFo+wCXoIaVXRKMtxJ4EpV5mJ1gvDz5HGXjP0OaUmJdgMPRQsneCcYz25JG4GMUSH8i43Mx29x4FEzfkdi4wgoU1PwqcAzbtvlo7hHdv2QP4PTgMZrrJbQb6JrSn5fhRB0zK3Ew3VL6D6iGuhuSVr/ZaCumG5FaFmaishDL8aTX4gwHzgFORI0ro60FXkNbrd9KMF4evYGaL74JrEkwXi/gZNSQdESC8cyaakQLw9ehWukumWh5cwxaVI6MKTSiReT7A8ew5pkGfEjss3wd8D1Ugz8PZgC3oRjGVGAeLmVqZjiYbun9DfC3OMBVC36Js9MtO1OBD3B2usU5GTgP6EuaOumfoDqe04PHyrtpKKD+KWkeaPuj9/mEBGOZlTWi7/xvgXtQAMcsT0ahZs3RTbe/An4VeHxrvneAR4nfHTYGBdTzYhHadf1zdE1+FSfsmNU8B9MtCz8FLkfb1X0Tql6focmvs9MtC++ghoWL8XXGKm8KcBnKVm4XPFYjaoh1J/BI8FhFMRV9vxcSv9utDgWNLgMmB49lBlo8ex81wLuD2ivpZMVwPHAg6jERpREtoD4VOIa1zGPoGS/63ns62vmQJ2+i6/JPgXtR+TlnqZvVKAfTLSs3om3TM4ANGZ+LxfkfqCyBS/tYFu5HWbxrMz4Pqy4TgauAPYlvOApaeJ6K6sXWSsPR7VmMstOnkSY7rD163/+o9E+zKOVyTv+OFtC+yPZ0zLZoIPB9oGfwOF+iXhmWHy8DzwLrgscZiGIFeVPOUv8p8Av0nPEVftY1qzkOpluWHkPbAx8Avsn2VCzQnwBzsj4Jq0nzgavRdkyXe7FKGIF2Vk0iTcPR9cDzqPnV5wnGK5LPgGvR9zv6oR6gIyr1cimwU4LxrPZ8DTwO/DP6bC/I9nTMtuo81Jg5cmdWPWq6+17gGNY696HSU5EL2R2Ao8hvibWPUB31f2BTg1LvujerIQ6mW9ZmAeeiB4ePSdNQzNL6EPhrlF1iltqrKMPvXZw1Ym13AbpndU0w1kZ0/fwVtdtwdHteRw+xH5Nmq3U3Nn0GzCqlAS0O3YF29N2b7emYbdMeaFG5Y/A4C9DuIy8q5c8LqOxcdKLKCNSfZmDwOG3xOvD/Af8NLYL+Hpc4NasJDqZbXvwjmpjdg7a0uv5YdbkX+E+47qdl437gX1BA0gF1a61zgB8COxI/f2pEW4mvxXXSt+c+4Aa0YJvi+90PfQ7yuP3cimc5Ckz9HN2nXsr2dMy260xgLLFZ6RtRMsSrgWNY29wIzCU2E7sLcCywe+AYlfI48JfAf0W7Yp8BluJMdbOqFdkwxKylXiq9vgdcCOwF9Mef02pxLaoF+nfAzsQ37TNr6lZUMuMnwP6kqXVt1eMg4K+AYaS5dq0GbkNZ6bZ9/4ZKr1wO9E4w3mjgx6iU1MsJxrPqsw5loz+FEg6ezvZ0zJplAnAS0Cl4nOWoLrV7BuTX26ie/V8S+3kYB5xGcZrQPlJ6HYqa9B4A7AoMwc8eZlXFQUrLo5uAV4BTgKNRTb5B+PNaDW4FVgF/BhxMmlIJZmV3oyDlleja0ivb07GC2An4f1DjyRT3oXrU0OoXCcaqJv8OjAJOJE09+0OBPwcW4nr21jwNaFF3PioNMA1lMy7K8qTMWuAklBATfS98neIET2vZLSjQvQtxO/baA2egMlhFWrx+sfTaB80XDkRB9ZHo+aMO2AFXijArLAcnLa9mou2uU9Gq7mGoRt8oVLPUiusBVO7lSrR1L3qrqFlTj6BtqbOBY9BDYQc8mbWt+yEwmTRzpgYURPifuHFzS81G84ZBwH6kyQA7E/gU+I8JxrJiakDb/NegLNu3UVPhZ9Bnx6woJqBmkD2Dx1mJEqvcayn/PkQ7CIYDPQLHGQ5cQbGC6WVvl153oyz1CahszRi027EXeg6uw8/DZoXiYLrl3Sel11RgX/SAvCewG2pKEt38xmK8A/wpKuczBZVQGI4nEZbG+2hb6gXo87cv+vx1RJNZB9at7AfAVUDnBGM1ogD6z4DXEoxXjV5AGer/gEqxRN9TOgI/QoH83waPZcXQWHo1ABuAxcAs4APUmO4lXLrCiukEVIIz+rr6NNqxYcXwMGk+G6ejklgPB44RaRGKZ0xF85O9UTxjLIppDEM9WTrz3eC6n0nMcsrBdCuKOaXX/ShDfQ908xld+uco1OnbtciK5TZU0ucIVPZlX2A88VkvZgC3o+ZWR6PP3y6opEc5S6Q8id2h9LLacjJadOmdaLyvgWtQI25rvdvRnODHQF/iH0T7ojJA81B5HqtujcC3pT9/y6bAeTmIvhpYgD4Pc4AZKCvxxdQnalZBY9FOnMjsY1DDxmvRIpQVwwtop804oHvgOH2AS1CywVeB46TwWel1H6qlPh59x0YCQ9EOu36lVw++m+zT9Lmk/OcyB97jle/7ZrRHtTm/Djj2N6i5jlmlvV96gbJJR5ReAzZ79UENUTqj+qku5dB8Ket3licU09EK/S5sWiAZjAIV3dF72QEHNa2yyp+/R1CWyJ5oMjsIffZ6outHRxRc9+evWFo74R2DmmH3IGaOtLlGFES/JsFYteBq9D0+hTSJI+WH/Jm0vX76SmAJvtbk0bfouWlD6VUPrACWlV7foED6Zygb/fVMzjK9JVT+e/YNWqSwfJiErnMLg8d5GmXuWrE8wqZdxpH3rrEo8erRwDFSW1B6PVP63yPQ73EIeg4eAOyInkd6onlpVzbFNzqx6fnEO/a3byObFsRbqh71PHFCsgFsbI8mgX8ScPA1aEujWaS5pVfTjJ8RKLO0vJLbEQVhHYjNty9LryeB/iiY2QdNHDrjYKbFml96TUOfvWFsmsB2Y9N1xJ+/Ypnfyr/XCe1aeLtyp7JN36J6mksSjVftlgD/impSpyof1khlFuxvIE0DVWu5cjB9PQqmr0dB3yVo0W0Jtfcdfh4tIFX63jgXLUhYPixHTbGjk5JeCj6+xXgcZVEPInaevBFdg6tZeTd+UwPR80hvFOPohgLq5aB6e/Td9A797Wuk9c8Gr6J7vZ8FDWDB/wGg143owjQnuQAAAABJRU5ErkJggg==" />
        <div class="brand-sub">飞思博综合管理</div>
      </div>
      <div class="aside-scroll">
      <el-menu
        :key="activePath"
        unique-opened
        :default-active="activePath"
        :default-openeds="menuOpeneds"
        class="menu"
        data-testid="omp-shell-menu"
        @select="onMenuSelect"
      >
        <template v-for="node in menus" :key="node.code">
          <el-sub-menu
            v-if="node.children && node.children.length"
            :index="node.code"
            :data-testid="`omp-shell-submenu-${node.code}`"
          >
            <template #title><svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(node.title)" /><span>{{ node.title }}</span></template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
              :data-testid="`omp-shell-menu-item-${child.code}`"
            >
              <svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(child.title)" /><span>{{ child.title }}</span>
              <span v-if="child.locked" class="locked-tag">套餐锁定</span>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.path ?? ''"
            :data-testid="`omp-shell-menu-item-${node.code}`"
          >
            <svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(node.title)" /><span>{{ node.title }}</span>
            <span v-if="node.locked" class="locked-tag">套餐锁定</span>
          </el-menu-item>
        </template>
      </el-menu>
      </div>
    </el-aside>
    <el-container class="content-shell">
      <el-header class="header">
        <div class="header-left">
          <span class="header-label">仓库</span>
          <el-select
            v-model="session.currentWarehouseCode"
            data-testid="omp-shell-warehouse-select"
            class="switcher"
            @change="onContextChange('仓库')"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
          <span class="header-label">客户</span>
          <el-select
            v-model="session.currentCustomerCode"
            class="switcher"
            data-testid="omp-shell-customer-select"
            @change="onContextChange('客户')"
          >
            <el-option
              v-for="c in customers"
              :key="c.code"
              :label="`${c.name}（${c.code}）`"
              :value="c.code"
            />
          </el-select>
        </div>
        <el-dropdown data-testid="omp-shell-user-dropdown" @command="onCommand">
          <span class="user"> {{ displayName }}（{{ profile?.roleName }}） </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile" data-testid="omp-shell-profile"
                >个人中心</el-dropdown-item
              >
              <el-dropdown-item command="logout" data-testid="omp-shell-logout"
                >退出登录</el-dropdown-item
              >
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>
      <el-main ref="mainRef" class="main">
        <el-alert
          v-if="menuError"
          type="error"
          :closable="false"
          show-icon
          :title="`菜单装配失败，当前显示上次装配的菜单：${menuError}`"
          data-testid="omp-shell-menu-error"
          style="margin-bottom: 12px"
        />
        <div v-if="showSkeleton" class="fs-logo-loading" aria-busy="true" role="status" aria-label="加载中">
          <img class="fs-logo-word" alt="FLEEXSPACE" src="data:image/png;base64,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" />
        </div>
        <div v-show="routeReady"><router-view :key="`${route.path}:${session.contextVersion}`" /></div>
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
/* ui/redesign: B 版中蓝渐变侧栏 + 高级灰内容区（只改样式，见 styles/tokens.css） */
/* 主界面独立滚动（Justin 2026-12-29）：左右不联动，鼠标在哪个区域只滚哪个；
   左侧渐变背景板固定不动，只有菜单内容在背景上滚动；右侧顶栏固定、内容区滚动。 */
:global(html), :global(body) { height: 100%; margin: 0; padding: 0; overflow: hidden; overscroll-behavior: none; background: #eef1f4; }
:global(#app) { height: 100%; background: #eef1f4; }
.shell { width: 100%; height: 100vh; height: 100dvh; margin: 0; overflow: hidden; background: #eef1f4; }
.aside {
  height: 100%; overflow: hidden; flex: none;
  display: flex; flex-direction: column;
  background: var(--fs-sidebar-gradient);
  border-right: none;
  box-shadow: 8px 0 32px rgb(2 16 36 / 14%);
  z-index: 2;
}
.aside-scroll {
  flex: 1; min-height: 0; overflow-y: auto; overflow-x: hidden;
  overscroll-behavior: contain; scrollbar-gutter: stable;
}
.brand { padding: 26px 22px 18px; flex: none; background: transparent; }
.brand-logo { display: block; width: 186px; max-width: 100%; height: auto; background: transparent; }
.brand-sub { color: var(--fs-navy-100); font-size: 12.5px; margin-top: 4px; }
.menu {
  border-right: none;
  background: transparent;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: var(--fs-menu-text-on-dark);
  --el-menu-hover-bg-color: rgb(193 232 255 / 16%);
  --el-menu-active-color: var(--fs-navy-950);
  padding: 0 12px 20px;
}
.menu :deep(.el-menu) { background: transparent; border-right: none; }
.menu :deep(.el-sub-menu__title),
.menu :deep(.el-menu-item) {
  height: 46px;
  line-height: 46px;
  font-size: var(--fs-sidebar-menu-font-size);
  border-radius: 14px;
  margin: 2px 0;
  color: var(--fs-menu-text-on-dark);
}
.menu :deep(.el-sub-menu__title:hover),
.menu :deep(.el-menu-item:hover) { background: rgb(193 232 255 / 16%); color: #ffffff; }
.menu :deep(.el-menu-item.is-active) {
  background: var(--fs-navy-100);
  color: var(--fs-navy-950);
  font-weight: 700;
}
.menu :deep(.el-sub-menu .el-menu-item) { font-size: 15px; height: 42px; line-height: 42px; padding-left: 34px !important; }
.menu :deep(.el-sub-menu__icon-arrow) { color: var(--fs-navy-100); }
.menu-icon { width: 20px; height: 20px; margin-right: 9px; flex: none; }
.locked-tag {
  margin-left: 6px; padding: 0 6px;
  border: 1px solid var(--fs-tag-warning-bg); border-radius: 99px;
  background: var(--fs-tag-warning-bg); color: var(--fs-tag-warning-text);
  font-size: 11px; line-height: 17px; font-weight: 600;
}
.content-shell { height: 100%; min-width: 0; overflow: hidden; }
.header {
  flex: none;
  display: flex; align-items: center; justify-content: space-between;
  background: rgb(255 255 255 / 55%);
  backdrop-filter: blur(var(--fs-glass-blur));
  border-bottom: 1px solid rgb(255 255 255 / 65%);
}
.header { gap: 16px; }
.header-left { display: flex; align-items: center; gap: 10px; min-width: 0; flex: 1; }
.header-label { flex: none; }
.header-label { color: var(--fs-text-secondary); font-size: 13.5px; font-weight: 600; }
.switcher { width: 290px; max-width: 34vw; flex: none; }
.switcher :deep(.el-select__wrapper) { border-radius: 99px; background: rgb(255 255 255 / 82%); box-shadow: 0 0 0 1px var(--fs-border-strong) inset; }
.user { cursor: pointer; color: var(--fs-navy-900); font-weight: 600; white-space: nowrap; max-width: 320px; overflow: hidden; text-overflow: ellipsis; display: inline-block; vertical-align: middle; }
.main {
  background: var(--fs-bg); padding: 26px 30px 34px;
  flex: 1; min-height: 0; overflow-y: auto; overflow-x: hidden;
  overscroll-behavior: contain; scrollbar-gutter: stable;
}
.page-loading {
  position: fixed; top: 0; left: 0; right: 0; z-index: 3000;
  height: 3px; padding: 0; font-size: 0; color: transparent;
  background: linear-gradient(90deg, var(--fs-navy-600), var(--fs-navy-100));
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }

/* 加载动效 v9（Justin 2026-12-29 确认）：只要 FLEEXSPACE，Exo 2 Medium 非粗体，蓝色单色，
   背景透明无任何底，字距紧凑，无闪现呼吸；3s 一轮左上出现→右下展开→停顿→左上消失→右下收尾，
   出现/消失边界大羽化（遮罩渐变 20%→80%）。沿用 showSkeleton 的 250ms 时机，内容 v-show 隐藏，不双渲染。 */
.fs-logo-loading { min-height: 52vh; display: flex; align-items: center; justify-content: center; background: transparent; }
.fs-logo-word {
  width: min(560px, 72vw); height: auto; background: transparent;
  -webkit-mask-image: linear-gradient(135deg, #000 20%, transparent 80%);
  mask-image: linear-gradient(135deg, #000 20%, transparent 80%);
  -webkit-mask-size: 320% 320%; mask-size: 320% 320%;
  animation: fs-logo-diag 3s cubic-bezier(.65,0,.25,1) infinite;
}
@keyframes fs-logo-diag {
  0% { -webkit-mask-position: 100% 100%; mask-position: 100% 100%; }
  37%, 67% { -webkit-mask-position: 0 0; mask-position: 0 0; }
  100% { -webkit-mask-position: -100% -100%; mask-position: -100% -100%; }
}
@media (prefers-reduced-motion: reduce) {
  .fs-logo-word { animation: none; -webkit-mask-image: none; mask-image: none; }
}
</style>
