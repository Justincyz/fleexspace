<script setup lang="ts">
import { computed, onMounted, ref, watch, onBeforeUnmount } from 'vue'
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
const offPageRequests = subscribePageRequests((count) => {
  pageLoading.value = count > 0
})
onBeforeUnmount(offPageRequests)
const route = useRoute()

// D0017 B1 锁藏节点不展示（权限节点保留，real/mock 同口径按 code 剔除）
const menus = computed<MenuNode[]>(() => stripHiddenMenus(session.result?.menus ?? []))
/** 菜单重装配失败原文（刷新时 /auth/menus 回读失败落 session.menuError）：壳层明示、
 * 不静默——当前呈现的是上次服务端已装配的菜单，绝不回落本地全量菜单 */
const menuError = computed(() => session.menuError)
const warehouses = computed(() => session.result?.warehouses ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)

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
    <el-aside width="230px" class="aside">
      <div class="brand">
        <div class="brand-name">飞思博物流管理体系</div>
        <div class="brand-sub">OMS 客户端</div>
      </div>
      <el-menu
        :default-active="activePath"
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
            <template #title>{{ node.title }}</template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
              :data-testid="`oms-shell-menu-item-${child.code}`"
            >
              {{ child.title }}
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.path ?? ''"
            :data-testid="`oms-shell-menu-item-${node.code}`"
            >{{ node.title }}</el-menu-item
          >
        </template>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <div class="header-left">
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
      <el-main class="main">
        <el-alert
          v-if="menuError"
          type="error"
          :closable="false"
          show-icon
          :title="`菜单装配失败，当前显示上次装配的菜单：${menuError}`"
          data-testid="oms-shell-menu-error"
          style="margin-bottom: 12px"
        />
        <router-view :key="`${route.path}:${session.contextVersion}`" />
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
.shell {
  min-height: 100vh;
}
.aside {
  background: #ffffff;
  border-right: 1px solid #e4e7ed;
}
.brand {
  padding: 16px 20px 8px;
}
.brand-name {
  font-size: 16px;
  font-weight: 600;
}
.brand-sub {
  color: #8492a6;
  font-size: 12px;
  margin-top: 2px;
}
.menu {
  border-right: none;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #ffffff;
  border-bottom: 1px solid #e4e7ed;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 8px;
}
.header-label {
  color: #8492a6;
  font-size: 13px;
}
.switcher {
  width: 230px;
}
.user {
  cursor: pointer;
  color: #303133;
}
.main {
  background: #f2f4f7;
}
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
  color: #606266;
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
.popup-item-actions {
  margin-top: 8px;
  text-align: right;
}
.page-loading {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  z-index: 3000;
  padding: 4px 12px;
  background: var(--el-color-primary-light-9, #ecf5ff);
  color: var(--el-color-primary, #409eff);
  font-size: 13px;
  text-align: center;
}
</style>
