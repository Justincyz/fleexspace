<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ackOmsAnnouncement,
  ackOmsAnnouncementLocal,
  ApiError,
  announcementAckedIdsForAccount,
  sharedLocalAnnouncementStore,
  downloadOmsAnnouncementAttachment,
  downloadOmsAnnouncementAttachmentLocal,
  formatAttachmentSize,
  getApiClient,
  isRealApiMode,
  listOmsAnnouncementPopupPending,
  listOmsAnnouncementPopupPendingLocal,
  mockAnnouncementCustomerId,
  omsAnnouncementFromDto,
  logoutFromServer,
  saveBlobAsDownload,
  type AnnouncementAttachment,
  stripHiddenMenus,
  type MenuNode,
  type OmsAnnouncementRecord,
  sanitizeAnnouncementHtml,
  subscribePageRequests,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { clearSession, session, updateContext } from '../session'
import { releaseAnnouncementGate, resetAnnouncementGate } from '../dialogGate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadPopupPendingSeq = useRequestSeq()

const router = useRouter()
// 五态深挖·加载态（§89）：请求在途计数驱动全局加载条，real 模式请求未回时明示加载中
const pageLoading = ref(false)
const showSkeleton = ref(false)
let skeletonTimer: ReturnType<typeof setTimeout> | undefined
let routeChangedAt = Date.now()
// 骨架屏（2026-12-30 Justin 确认，2026-12-31 推广 WMS/OMS）：切页先隐藏内容，
// 请求 >300ms 未回才出与真实布局对齐的骨架占位（快页面不闪）；首批请求回来
// 即闩锁 routeReady 先露已到数据（分批替换），其余区块靠页面自身 loading 继续，
// 本页后续请求不再回盖骨架，杜绝交替闪现与尺寸跳动。不用 Logo 加载动画。
const routeReady = ref(false)
let readyFallbackTimer: ReturnType<typeof setTimeout> | undefined
function markRouteReady() {
  routeReady.value = true; showSkeleton.value = false
  clearTimeout(skeletonTimer); clearTimeout(readyFallbackTimer)
}
let peakRequestCount = 0
const offPageRequests = subscribePageRequests((count) => {
  pageLoading.value = count > 0
  if (routeReady.value) return
  clearTimeout(skeletonTimer)
  if (count > 0) {
    clearTimeout(readyFallbackTimer)
    if (showSkeleton.value && count < peakRequestCount) { markRouteReady(); return }
    peakRequestCount = Math.max(peakRequestCount, count)
    skeletonTimer = setTimeout(() => { if (pageLoading.value && !routeReady.value) showSkeleton.value = true }, 300)
  } else if (Date.now() - routeChangedAt > 60) markRouteReady()
  else {
    // D-169-02：切页后请求 60ms 内归零时，begin 已清掉路由兜底定时器，
    // 此处若直接丢弃归零事件 routeReady 永不闩锁、内容永久 hidden 且骨架不出；
    // 重排兜底复查（期间新请求 begin 会清掉它，不误露未加载完的页面）。
    clearTimeout(readyFallbackTimer)
    readyFallbackTimer = setTimeout(() => { if (!pageLoading.value) markRouteReady() }, 400)
  }
})
onBeforeUnmount(() => { offPageRequests(); clearTimeout(skeletonTimer); clearTimeout(readyFallbackTimer) })
const route = useRoute()
// 移动端抽屉菜单（2026-12-31）：纯 UI 状态，<=1024 侧栏抽屉化，切页自动收起
const navOpen = ref(false)
watch(() => route.path, () => { navOpen.value = false })

// D0017 B1 锁藏节点不展示（权限节点保留，real/mock 同口径按 code 剔除）
const menus = computed<MenuNode[]>(() => stripHiddenMenus(session.result?.menus ?? []))
/** 菜单重装配失败原文（刷新时 /auth/menus 回读失败落 session.menuError）：壳层明示、
 * 不静默——当前呈现的是上次服务端已装配的菜单，绝不回落本地全量菜单 */
const menuError = computed(() => session.menuError)
const warehouses = computed(() => session.result?.warehouses ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)

// 菜单图标（2026-12-31 按 Kite 设计，24 网格/线宽1.8/圆角，与 OMP 同套语言；
// 服务端菜单标题按关键词匹配字面隐喻，未命中用圆点，不编造菜单）
const MENU_ICON_RULES: Array<[string[], string]> = [
  [['首页'], '<path d="M3 10.5 12 3l9 7.5"/><path d="M5 9.5V21h14V9.5"/><path d="M9.5 21v-6h5v6"/>'],
  [['扫码', '扫描'], '<path d="M4 7V5a1 1 0 0 1 1-1h2M17 4h2a1 1 0 0 1 1 1v2M20 17v2a1 1 0 0 1-1 1h-2M7 20H5a1 1 0 0 1-1-1v-2"/><path d="M7 12h10M8 8v8M12 8v8M16 8v8"/>'],
  [['异常'], '<path d="M12 3 22 20H2Z"/><path d="M12 10v4M12 17.2v.3"/>'],
  [['销毁', '处置', '次品'], '<path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6"/>'],
  [['退件', '退货'], '<path d="M9 14 4 9l5-5"/><path d="M4 9h10a6 6 0 0 1 0 12h-3"/>'],
  [['换标'], '<path d="M12 3H4v8l9 9 8-8Z"/><circle cx="8" cy="7" r="1.6"/>'],
  [['转运', '移库', '中转'], '<path d="M4 7h13m0 0-4-4m4 4-4 4"/><path d="M20 17H7m0 0 4 4m-4-4 4-4"/>'],
  [['入库', '到仓', '收货', '认领', '预报'], '<path d="M12 3v12m0 0 4.5-4.5M12 15 7.5 10.5"/><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2"/>'],
  [['上架'], '<path d="M4 20h16M6 20V10l6-6 6 6v10"/><path d="M12 20v-6m0 0-2.5 2.5M12 14l2.5 2.5"/>'],
  [['出库', '代发', '发货'], '<path d="M12 15V3m0 0L7.5 7.5M12 3l4.5 4.5"/><path d="M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/>'],
  [['拣货', '波次'], '<path d="M3 4h3l2.5 12h10L21 8H7"/><circle cx="10" cy="20" r="1.6"/><circle cx="17" cy="20" r="1.6"/>'],
  [['复核', '验货', '称重', '打包'], '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="m9 13 2 2 4-4"/>'],
  [['截单', '拦截'], '<circle cx="12" cy="12" r="9"/><path d="M6 6l12 12"/>'],
  [['库存', '箱'], '<path d="M12 3 21 8v8l-9 5-9-5V8Z"/><path d="M3 8l9 5 9-5M12 13v8"/>'],
  [['库区', '库位', '基础', '主数据'], '<rect x="4" y="3" width="16" height="18" rx="2"/><path d="M4 9h16M4 15h16M12 3v18"/>'],
  [['产品', '新品'], '<path d="M12 3l8 4.5v9L12 21l-8-4.5v-9Z"/><circle cx="12" cy="12" r="3"/>'],
  [['工单', '索赔', '理赔'], '<rect x="5" y="4" width="14" height="17" rx="2"/><path d="M9 4a3 3 0 0 1 6 0M9 13l2 2 4-4"/>'],
  [['账单', '费用', '资产', '充值', '余额'], '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M3 10h18M7 15h4"/>'],
  [['分析', '库龄', '统计'], '<path d="M4 4v16h16"/><path d="m7 15 4-5 3 3 5-6"/>'],
  [['店铺', '平台', '授权'], '<path d="M4 10v10h16V10M3 6l1.5-3h15L21 6a3.2 3.2 0 0 1-6 0 3.2 3.2 0 0 1-6 0 3.2 3.2 0 0 1-6 0Z"/><path d="M9.5 20v-5h5v5"/>'],
  [['规则'], '<path d="M5 6h9M18 6h1M5 12h3M12 12h7M5 18h11M20 18h-1"/><circle cx="16" cy="6" r="2"/><circle cx="10" cy="12" r="2"/><circle cx="18" cy="18" r="2"/>'],
  [['账号', '角色', '权限'], '<circle cx="10" cy="8" r="3.5"/><path d="M3 20c.8-3.2 3.5-5 7-5 1.5 0 2.9.4 4 1.1"/><path d="m15.5 17.5 2 2 4-4"/>'],
  [['公告'], '<path d="m3 11 14-6v14L3 13Z"/><path d="M7 13v5a2 2 0 0 0 4 0v-3.5M20 9a4 4 0 0 1 0 6"/>'],
  [['设置'], '<circle cx="12" cy="12" r="3.2"/><path d="M12 2.8v3M12 18.2v3M2.8 12h3M18.2 12h3M5.5 5.5l2.1 2.1M16.4 16.4l2.1 2.1M18.5 5.5l-2.1 2.1M7.6 16.4l-2.1 2.1"/>'],
]
function menuIcon(title: string): string {
  const hit = MENU_ICON_RULES.find(([keys]) => keys.some((k) => title.includes(k)))
  return hit ? hit[1] : '<circle cx="12" cy="12" r="3"/>'
}
const mainRef = ref<{ $el?: HTMLElement } | null>(null)
watch([() => route.path, () => session.contextVersion], async () => {
  routeChangedAt = Date.now(); showSkeleton.value = false; routeReady.value = false; peakRequestCount = 0
  clearTimeout(readyFallbackTimer)
  readyFallbackTimer = setTimeout(() => { if (!pageLoading.value) markRouteReady() }, 400)
  await nextTick(); const el = mainRef.value?.$el; if (el && typeof el.scrollTo === 'function') el.scrollTo({ top: 0 })
}, { immediate: true })
const menuOpeneds = computed(() => menus.value.filter((n) => n.children?.some((c) => c.path === route.path)).map((n) => n.code))

function onMenuSelect(path: string) {
  if (path && path !== route.path) void router.push(path)
}

// ---------------------------------------------------------------------------
// 公告登录弹窗（P0010 / 规格 §10.4，契约 OMS v1.0.22；后端 §67）：
// 进应用（壳层挂载）拉弹窗待确认集——本客户可见且本账号尚未确认的已发布
// 公告；有待确认则弹窗聚合呈现（一条弹窗列全部待确认公告，逐条确认），
// 逐条点「我知道了」回写 ack 后该条移出待确认集、全部确认完弹窗自动关闭；
// 未确认的公告下次进应用仍会弹窗（点「稍后」仅关闭本次弹窗、不落确认）。
// ack 按账号维度落痕：客户内主/子账号各自确认一次、互不代偿（后端同口径）。
// 拉取失败不静默：错误原文落在弹窗内呈现。
// ---------------------------------------------------------------------------

// 串行闸：壳层 setup 同步占闸（子组件首页先于壳层 onMounted 挂载，
// 占闸必须在 setup 期完成），公告处置完才放行首页预警弹窗。
resetAnnouncementGate()
const announcementRealMode = isRealApiMode()
const popupPending = ref<OmsAnnouncementRecord[]>([])
const popupVisible = ref(false)
const popupError = ref('')
const popupAttachmentError = ref('')
// mock 公告仓单例（深挖三十轮）：与首页公告区同仓，ack 按账号存
// ackedByAccount（子账号不互相代偿）；跨 SPA 不可见为 mock 限制
const mockAnnouncementStore = sharedLocalAnnouncementStore()
const mockAttachmentStore = mockAnnouncementStore.attachments
const mockAccount = () => session.result?.profile.account ?? ''

async function loadPopupPending() {
  const isCurrentLoadPopupPending = loadPopupPendingSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  popupError.value = ''
  try {
    if (announcementRealMode) {
      const account = session.result?.profile.account ?? ''
      const list = await listOmsAnnouncementPopupPending(getApiClient(), account)
      popupPending.value = list.map(omsAnnouncementFromDto)
    } else {
      const customerId = mockAnnouncementCustomerId(session.result?.profile.customerCode ?? '')
      popupPending.value =
        customerId == null
          ? []
          : listOmsAnnouncementPopupPendingLocal(
              mockAnnouncementStore.rows,
              customerId,
              announcementAckedIdsForAccount(mockAnnouncementStore, mockAccount()),
            )
    }
    if (!isCurrentLoadPopupPending()) return
    if (popupPending.value.length) popupVisible.value = true
    else releaseAnnouncementGate()
  } catch (error) {
    if (!isCurrentLoadPopupPending()) return
    popupError.value = pageErrorText(error)
    popupVisible.value = true
  }
}

async function ackAnnouncement(item: OmsAnnouncementRecord) {
  popupError.value = ''
  try {
    if (announcementRealMode) {
      const account = session.result?.profile.account ?? ''
      await ackOmsAnnouncement(getApiClient(), account, item.id)
    } else {
      const customerId = mockAnnouncementCustomerId(session.result?.profile.customerCode ?? '')
      const result =
        customerId == null
          ? { ok: false, code: 'NOT_FOUND', message: `公告不存在: ${item.id}` }
          : ackOmsAnnouncementLocal(
              mockAnnouncementStore.rows,
              customerId,
              announcementAckedIdsForAccount(mockAnnouncementStore, mockAccount()),
              item.id,
            )
      if (!result.ok || !result.value) {
        popupError.value = `${pageErrorText(result)}`
        return
      }
      mockAnnouncementStore.ackedByAccount.set(mockAccount(), result.value.ackedIds)
    }
    popupPending.value = popupPending.value.filter((row) => row.id !== item.id)
    if (!popupPending.value.length) {
      popupVisible.value = false
      ElMessage.success('公告已全部确认')
    }
  } catch (error) {
    popupError.value = pageErrorText(error)
  }
}

async function downloadPopupAttachment(
  item: OmsAnnouncementRecord,
  attachment: AnnouncementAttachment,
) {
  if (!attachment.downloadable) return
  popupAttachmentError.value = ''
  try {
    let download
    if (announcementRealMode) {
      const account = session.result?.profile.account ?? ''
      download = await downloadOmsAnnouncementAttachment(
        getApiClient(),
        account,
        item.id,
        attachment.id,
      )
    } else {
      const customerId = mockAnnouncementCustomerId(session.result?.profile.customerCode ?? '')
      const result =
        customerId == null
          ? { ok: false, code: 'NOT_FOUND', message: `公告不存在: ${item.id}` }
          : downloadOmsAnnouncementAttachmentLocal(
              mockAnnouncementStore.rows,
              mockAttachmentStore,
              customerId,
              item.id,
              attachment.id,
            )
      if (!result.ok || !result.value) throw new ApiError(result.code, result.message, 0)
      download = result.value
    }
    saveBlobAsDownload(download)
  } catch (error) {
    popupAttachmentError.value = pageErrorText(error)
  }
}

// 弹窗关闭（全部确认自动关 / 点「稍后」/ 错误弹窗关闭）即放行串行闸
watch(popupVisible, (visible, wasVisible) => {
  if (wasVisible && !visible) releaseAnnouncementGate()
})

onMounted(() => {
  void loadPopupPending()
})

function onCommand(command: string) {
  if (command === 'profile') void router.push('/profile')
  // API 信息挂头像菜单（规格 §3 OMS 系统设置口径），不在左侧菜单
  if (command === 'api-info') void router.push('/system/api-info')
  if (command === 'logout') {
    // 安全轮：real 模式先尽力通知服务端吊销令牌（请求发出的瞬间令牌头已拼好），再清本地会话
    if (isRealApiMode()) void logoutFromServer(getApiClient(), 'oms')
    clearSession()
    void router.push('/login')
  }
}
</script>

<template>
  <el-container class="shell">
    <div v-if="pageLoading" class="page-loading" data-testid="oms-shell-loading">加载中…</div>
    <div class="nav-scrim" :class="{ 'nav-scrim--show': navOpen }" data-testid="oms-shell-nav-scrim" @click="navOpen = false" />
    <el-aside width="230px" class="aside" :class="{ 'aside--open': navOpen }">
      <div class="brand">
        <img class="brand-logo" alt="FLEEXSPACE" src="data:image/png;base64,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" />
        <div class="brand-sub">客户后台管理</div>
      </div>
      <div class="aside-scroll">
      <el-menu
        :key="activePath"
        unique-opened
        :default-active="activePath"
        :default-openeds="menuOpeneds"
        class="menu"
        data-testid="oms-shell-menu"
        @select="onMenuSelect"
      >
        <template v-for="node in menus" :key="node.code">
          <el-sub-menu
            v-if="node.children && node.children.length"
            :index="node.code"
            :data-testid="`oms-shell-submenu-${node.code}`"
          >
            <template #title><svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(node.title)" /><span>{{ node.title }}</span></template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
              :data-testid="`oms-shell-menu-item-${child.code}`"
            >
              <svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(child.title)" /><span>{{ child.title }}</span>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.path ?? ''"
            :data-testid="`oms-shell-menu-item-${node.code}`"
            ><svg class="menu-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" v-html="menuIcon(node.title)" /><span>{{ node.title }}</span></el-menu-item
          >
        </template>
      </el-menu>
      </div>
    </el-aside>
    <el-container class="content-shell">
      <el-header class="header">
        <div class="header-left">
          <button type="button" class="nav-toggle" data-testid="oms-shell-nav-toggle" aria-label="打开菜单" :aria-expanded="navOpen" @click="navOpen = !navOpen">☰</button>
          <span class="header-label">仓库</span>
          <el-select
            v-model="session.currentWarehouseCode"
            class="switcher"
            data-testid="oms-shell-warehouse-select"
            @change="updateContext"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
          <span v-if="profile?.customerName" class="header-label">
            {{ profile.customerName }}（{{ profile.customerCode }}）
          </span>
        </div>
        <el-dropdown data-testid="oms-shell-user-dropdown" @command="onCommand">
          <span class="user"> {{ profile?.displayName }}（{{ profile?.roleName }}） </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile" data-testid="oms-shell-user-profile"
                >个人中心</el-dropdown-item
              >
              <el-dropdown-item command="api-info" data-testid="oms-shell-user-api-info"
                >API 信息</el-dropdown-item
              >
              <el-dropdown-item command="logout" data-testid="oms-shell-user-logout"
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
          data-testid="oms-shell-menu-error"
          style="margin-bottom: 12px"
        />
        <div v-if="showSkeleton" class="fs-skeleton" aria-busy="true" role="status" aria-label="加载中">
          <div class="fs-skel-bar fs-skel-title"></div>
          <div class="fs-skel-cards">
            <div v-for="n in 4" :key="n" class="fs-skel-card">
              <div class="fs-skel-bar fs-skel-label"></div>
              <div class="fs-skel-bar fs-skel-value"></div>
            </div>
          </div>
          <div class="fs-skel-panel">
            <div class="fs-skel-toolbar">
              <div class="fs-skel-bar fs-skel-input"></div>
              <div class="fs-skel-bar fs-skel-input"></div>
              <div class="fs-skel-bar fs-skel-btn"></div>
            </div>
            <div class="fs-skel-row fs-skel-head"><span v-for="n in 5" :key="n" class="fs-skel-bar"></span></div>
            <div v-for="r in 8" :key="r" class="fs-skel-row">
              <span class="fs-skel-bar" style="width:22%"></span>
              <span class="fs-skel-bar" style="width:16%"></span>
              <span class="fs-skel-bar" style="width:18%"></span>
              <span class="fs-skel-bar" style="width:12%"></span>
              <span class="fs-skel-bar" style="width:10%"></span>
            </div>
          </div>
        </div>
        <div v-show="routeReady"><router-view :key="`${route.path}:${session.contextVersion}`" /></div>
      </el-main>
    </el-container>
  </el-container>

  <el-dialog
    v-model="popupVisible"
    title="新公告"
    width="640px"
    :close-on-click-modal="false"
    data-testid="oms-announcement-popup"
  >
    <el-alert
      v-if="popupError"
      :title="popupError"
      type="error"
      show-icon
      class="popup-error"
      data-testid="oms-announcement-popup-error"
    />
    <el-alert
      v-if="popupAttachmentError"
      :title="popupAttachmentError"
      type="error"
      show-icon
      class="popup-error"
      data-testid="oms-announcement-popup-attachment-error"
    />
    <div
      v-for="item in popupPending"
      :key="item.id"
      class="popup-item"
      :data-testid="`oms-announcement-popup-item-${item.id}`"
    >
      <div class="popup-item-head">
        <span class="popup-item-title">{{ item.title }}</span>
        <el-tag v-if="item.permanent" size="small" type="success">常驻公告区</el-tag>
      </div>
      <!-- 公告正文为运营录入的富文本 HTML，按原文呈现（OmsAnnouncementView 展示字段） -->
      <!-- eslint-disable-next-line vue/no-v-html -- D0019 B13：正文经白名单消毒后渲染 -->
      <div class="popup-item-content" v-html="sanitizeAnnouncementHtml(item.contentHtml)" />
      <ul v-if="item.attachments.length" class="popup-item-attachments">
        <li v-for="att in item.attachments" :key="att.id" class="popup-attachment-item">
          <span>附件：{{ att.fileName }}（{{ formatAttachmentSize(att.sizeBytes) }}）</span>
          <el-button
            v-if="att.downloadable"
            size="small"
            :data-testid="`oms-announcement-popup-attachment-download-${att.id}`"
            @click="downloadPopupAttachment(item, att)"
          >
            下载
          </el-button>
          <span
            v-else
            class="attachment-unavailable"
            :data-testid="`oms-announcement-popup-attachment-unavailable-${att.id}`"
          >
            存量附件不可用
          </span>
        </li>
      </ul>
      <div class="popup-item-actions">
        <el-button
          type="primary"
          size="small"
          :data-testid="`oms-announcement-popup-ack-${item.id}`"
          @click="ackAnnouncement(item)"
        >
          我知道了
        </el-button>
      </div>
    </div>
    <template #footer>
      <el-button data-testid="oms-announcement-popup-close" @click="popupVisible = false">
        稍后
      </el-button>
    </template>
  </el-dialog>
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

/* OMS 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }

/* 骨架屏（2026-12-30 Justin 确认）：不用 Logo 动画。占位尺寸与真实页对齐——
   标题/统计卡/筛选栏/表格行高同 tokens，数据回来原位替换不跳动；
   >300ms 才出现（见脚本），分批回来分批露真内容。 */
.fs-skeleton { display: flex; flex-direction: column; gap: 16px; }
.fs-skel-bar { display: block; height: 14px; border-radius: 7px;
  background: linear-gradient(90deg, #e3ebf3 25%, #f2f7fb 50%, #e3ebf3 75%);
  background-size: 200% 100%; animation: fs-skel-shimmer 1.4s ease-in-out infinite; }
.fs-skel-title { width: 220px; height: 26px; border-radius: 9px; }
.fs-skel-cards { display: grid; grid-template-columns: repeat(4, 1fr); gap: 16px; }
.fs-skel-card, .fs-skel-panel { background: var(--fs-surface-solid); border: 1px solid var(--fs-border);
  border-radius: var(--fs-radius-card); padding: 20px; }
.fs-skel-label { width: 45%; margin-bottom: 14px; }
.fs-skel-value { width: 65%; height: 30px; border-radius: 9px; }
.fs-skel-toolbar { display: flex; gap: 12px; margin-bottom: 18px; }
.fs-skel-input { width: 220px; height: 36px; border-radius: 10px; }
.fs-skel-btn { width: 96px; height: 36px; border-radius: 10px; margin-left: auto; }
.fs-skel-row { display: flex; gap: 24px; align-items: center; height: 42px;
  border-bottom: 1px solid var(--fs-divider); }
.fs-skel-head { height: 44px; }
.fs-skel-head .fs-skel-bar { width: 12%; height: 12px; }
@keyframes fs-skel-shimmer { 0% { background-position: 100% 0; } 100% { background-position: -100% 0; } }
@media (max-width: 1100px) { .fs-skel-cards { grid-template-columns: repeat(2, 1fr); } }
@media (prefers-reduced-motion: reduce) { .fs-skel-bar { animation: none; } }

/* 保留原壳层专有类（顶栏入口/公告弹窗），只换 tokens 色 */
.popup-error {
  margin-bottom: 12px;
}
.popup-item {
  padding: 10px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.popup-item:last-of-type {
  border-bottom: none;
}
.popup-item-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.popup-item-title {
  font-weight: 600;
}
.popup-item-content {
  line-height: 1.7;
  margin-top: 6px;
}
.popup-item-attachments {
  margin: 6px 0 0;
  padding-left: 18px;
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.popup-attachment-item {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 3px 0;
}
.attachment-unavailable {
  color: var(--el-color-warning);
  font-size: 12px;
}

/* 移动端适配（2026-12-31 Justin）：<=1024 侧栏转抽屉（汉堡开/遮罩关/选菜单自动关），
   顶栏换行、切换器弹性收缩、内容区收边距；桌面布局不变。 */
.nav-toggle { display: none; }
.nav-scrim { display: none; }
@media (max-width: 1366px) {
  .main { padding: 20px 20px 28px; }
  .switcher { width: 240px; }
}
@media (max-width: 1024px) {
  .aside {
    position: fixed; top: 0; bottom: 0; left: 0; z-index: 2100;
    width: min(280px, 84vw) !important;
    transform: translateX(-105%); transition: transform .28s ease;
  }
  .aside--open { transform: translateX(0); }
  .nav-scrim {
    display: block; position: fixed; inset: 0; z-index: 2099;
    background: rgb(2 16 36 / 45%); opacity: 0; pointer-events: none; transition: opacity .28s ease;
  }
  .nav-scrim--show { opacity: 1; pointer-events: auto; }
  .nav-toggle {
    display: inline-flex; align-items: center; justify-content: center; flex: none;
    width: 44px; height: 44px; border-radius: 12px; cursor: pointer;
    border: 1px solid var(--fs-border-strong, #c9d4e0); background: rgb(255 255 255 / 85%);
    color: var(--fs-navy-900); font-size: 20px; line-height: 1;
  }
  .header { height: auto !important; min-height: 60px; padding: 8px 14px; flex-wrap: wrap; row-gap: 8px; }
  .header-left { flex-wrap: wrap; row-gap: 8px; }
  .switcher { width: auto; flex: 1 1 160px; max-width: none; }
  .user { max-width: 42vw; }
  .main { padding: 16px 14px 24px; }
  .menu :deep(.el-sub-menu__title), .menu :deep(.el-menu-item) { height: 50px; line-height: 50px; }
  .menu :deep(.el-sub-menu .el-menu-item) { height: 48px; line-height: 48px; }
  .fs-skel-toolbar { flex-wrap: wrap; }
  .fs-skel-input { flex: 1 1 160px; width: auto; }
}
@media (max-width: 768px) {
  .header-label { display: none; }
  .switcher { flex: 1 1 130px; }
  .user { max-width: 30vw; font-size: 13px; }
  .main { padding: 12px 10px 20px; }
  .fs-skel-cards { grid-template-columns: 1fr; }
  .brand { padding: 20px 18px 14px; }
}
@media (prefers-reduced-motion: reduce) {
  .aside, .nav-scrim { transition: none; }
}
</style>
