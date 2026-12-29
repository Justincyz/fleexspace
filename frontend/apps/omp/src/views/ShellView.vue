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
const offPageRequests = subscribePageRequests((count) => {
  pageLoading.value = count > 0
  // 骨架只在切页初期且请求超过250ms时出现，避免与真实内容双渲染/筛选时整页跳动
  clearTimeout(skeletonTimer)
  if (count > 0 && Date.now() - routeChangedAt < 3000) {
    skeletonTimer = setTimeout(() => { if (pageLoading.value) showSkeleton.value = true }, 250)
  } else if (count === 0) showSkeleton.value = false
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
// UX 模板层：菜单图标按标题关键词映射（内联 SVG，不新增依赖；映射不到给默认点）
const MENU_ICONS: Array<[RegExp, string]> = [
  [/首页|看板|概览/, 'M3 11l9-8 9 8v10a1 1 0 0 1-1 1h-5v-7h-6v7H4a1 1 0 0 1-1-1z'],
  [/客户/, 'M12 12a5 5 0 1 0-5-5 5 5 0 0 0 5 5zm0 2c-4 0-8 2-8 5v2h16v-2c0-3-4-5-8-5z'],
  [/仓库|库区|库位|库存/, 'M12 2l9 5v10l-9 5-9-5V7zm0 2.3L5 8.2l7 3.9 7-3.9zM5 10.5v5.2l6 3.3v-5.2zm14 0l-6 3.8V19l6-3.3z'],
  [/订单/, 'M6 2h9l5 5v15H6zm8 1.5V8h4.5zM8 12h8v2H8zm0 4h8v2H8z'],
  [/充值|余额|钱包/, 'M3 7a2 2 0 0 1 2-2h13a1 1 0 0 1 1 1v2h1a1 1 0 0 1 1 1v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zm14 6.5A1.5 1.5 0 1 0 18.5 12 1.5 1.5 0 0 0 17 13.5zM5 7v2h13V7z'],
  [/运费|燃油|物流|运输|分区/, 'M2 5h12v11H2zm12 3h4l4 4v4h-8zM6.5 20a2.5 2.5 0 1 0-2.5-2.5A2.5 2.5 0 0 0 6.5 20zm11 0a2.5 2.5 0 1 0-2.5-2.5A2.5 2.5 0 0 0 17.5 20z'],
  [/分类|序列号|编码/, 'M4 4h7v7H4zm9 0h7v7h-7zM4 13h7v7H4zm9 0h7v7h-7z'],
  [/费用|账单|财务|汇率|报价|定价/, 'M11 2h2v3h4v2h-2.6L18 11H14v3h4v2h-4v6h-2v-6H8v-2h4v-3H8L11.6 7H9V5h2z'],
  [/员工|角色|权限/, 'M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6zm-1 12l6-6-1.4-1.4L11 12.2 8.4 9.6 7 11z'],
  [/预警|异常|任务|工单/, 'M12 2L1 21h22zm1 14h-2v2h2zm0-7h-2v5h2z'],
  [/审核/, 'M9 16.2l-3.5-3.5L4 14.2 9 19.2 20 8.2l-1.4-1.4z'],
  [/产品/, 'M12 2l9 5v10l-9 5-9-5V7zm0 2.3L5 8.2l7 3.9 7-3.9z'],
  [/集成|平台|渠道|物流|设备|PDA/i, 'M7 7h4v4H7zm6 0h4v4h-4zM7 13h4v4H7zm6 0h4v4h-4z'],
  [/公告|日志|统计|分析|报表/, 'M4 20V10h3v10zm6.5 0V4h3v16zM17 20v-7h3v7z'],
]
function menuIcon(title: string): string {
  return MENU_ICONS.find(([re]) => re.test(title))?.[1] ?? 'M5 5h14v14H5z'
}


const mainRef = ref<{ $el?: HTMLElement } | null>(null)
watch(() => route.path, async () => {
  routeChangedAt = Date.now(); showSkeleton.value = false
  await nextTick(); mainRef.value?.$el?.scrollTo({ top: 0 })
})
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
        <div class="brand-name">飞思博物流管理体系</div>
        <div class="brand-sub">OMP 管理后台</div>
      </div>
      <el-menu
        unique-opened
        :default-active="activePath"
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
            <template #title><svg class="menu-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIcon(node.title)" /></svg><span>{{ node.title }}</span></template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
              :data-testid="`omp-shell-menu-item-${child.code}`"
            >
              <svg class="menu-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIcon(child.title)" /></svg><span>{{ child.title }}</span>
              <span v-if="child.locked" class="locked-tag">套餐锁定</span>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.path ?? ''"
            :data-testid="`omp-shell-menu-item-${node.code}`"
          >
            <svg class="menu-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIcon(node.title)" /></svg><span>{{ node.title }}</span>
            <span v-if="node.locked" class="locked-tag">套餐锁定</span>
          </el-menu-item>
        </template>
      </el-menu>
    </el-aside>
    <el-container>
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
          <div class="fs-logo-loading-inner">
            <div class="fs-logo-word">Fleexspace</div>
            <div class="fs-logo-sub">飞思博物流管理体系</div>
            <div class="fs-logo-line"><span></span></div>
          </div>
        </div>
        <div v-show="!showSkeleton"><router-view :key="`${route.path}:${session.contextVersion}`" /></div>
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
/* ui/redesign: B 版中蓝渐变侧栏 + 高级灰内容区（只改样式，见 styles/tokens.css） */
.shell { min-height: 100vh; background: var(--fs-bg); }
.aside {
  position: sticky; top: 0; height: 100vh; overflow-y: auto; overflow-x: hidden;
  background: var(--fs-sidebar-gradient);
  border-right: none;
  box-shadow: 8px 0 32px rgb(2 16 36 / 14%);
  z-index: 2;
}
.brand { padding: 26px 22px 18px; position: sticky; top: 0; z-index: 3; background: var(--fs-navy-900); }
.brand-name { font-size: 20px; font-weight: 700; color: var(--fs-text-on-dark); letter-spacing: .2px; }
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
.menu-icon { width: 18px; height: 18px; margin-right: 9px; flex: none; fill: currentColor; opacity: .9; }
.locked-tag {
  margin-left: 6px; padding: 0 6px;
  border: 1px solid var(--fs-tag-warning-bg); border-radius: 99px;
  background: var(--fs-tag-warning-bg); color: var(--fs-tag-warning-text);
  font-size: 11px; line-height: 17px; font-weight: 600;
}
.header {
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
.main { background: var(--fs-bg); padding: 26px 30px 34px; height: calc(100vh - 60px); overflow-y: auto; }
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

/* 加载动效（Justin 2026-12-29）：LOGO 左侧扫入→右侧完整→左侧消失→右侧收尾，1.8s 循环。
   沿用 showSkeleton 的 250ms 时机，内容 v-show 隐藏，不双渲染。 */
.fs-logo-loading { min-height: 52vh; display: flex; align-items: center; justify-content: center; }
.fs-logo-loading-inner { text-align: center; animation: fs-logo-fade 1.8s ease-in-out infinite; }
.fs-logo-word {
  font-family: "Exo 2", "PingFang SC", "Microsoft YaHei", sans-serif;
  font-size: clamp(40px, 6vw, 64px); font-weight: 450; letter-spacing: .01em; line-height: 1.1;
  background: linear-gradient(90deg, #052659, #41698f 70%, #7da0ca);
  -webkit-background-clip: text; background-clip: text; color: transparent;
  animation: fs-logo-sweep 1.8s cubic-bezier(.65,0,.25,1) infinite;
}
.fs-logo-sub {
  margin-top: 10px; font-size: 15px; font-weight: 600; letter-spacing: .42em; text-indent: .42em;
  color: var(--fs-text-secondary);
  animation: fs-logo-sweep 1.8s cubic-bezier(.65,0,.25,1) .08s infinite;
}
.fs-logo-line { margin: 20px auto 0; width: min(320px, 60vw); height: 3px; border-radius: 99px; background: rgb(65 105 143 / 14%); overflow: hidden; }
.fs-logo-line span { display: block; height: 100%; border-radius: 99px; background: linear-gradient(90deg, #052659, #7da0ca); animation: fs-logo-line 1.8s cubic-bezier(.65,0,.25,1) infinite; transform-origin: left; }
@keyframes fs-logo-sweep {
  0% { clip-path: inset(0 100% 0 0); }
  38% { clip-path: inset(0 0 0 0); }
  58% { clip-path: inset(0 0 0 0); }
  92%, 100% { clip-path: inset(0 0 0 100%); }
}
@keyframes fs-logo-line {
  0% { transform: scaleX(0); transform-origin: left; }
  38%, 58% { transform: scaleX(1); transform-origin: left; }
  59% { transform-origin: right; }
  92%, 100% { transform: scaleX(0); transform-origin: right; }
}
@keyframes fs-logo-fade { 0%,100% { opacity: .92; } 48% { opacity: 1; } }
@media (prefers-reduced-motion: reduce) {
  .fs-logo-word, .fs-logo-sub, .fs-logo-line span, .fs-logo-loading-inner { animation: none; }
  .fs-logo-word, .fs-logo-sub { clip-path: none; }
}
</style>
