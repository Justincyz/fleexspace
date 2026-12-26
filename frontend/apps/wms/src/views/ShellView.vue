<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  getApiClient,
  isRealApiMode,
  logoutFromServer,
  stripHiddenMenus,
  type MenuNode,
  subscribePageRequests,
} from '@fleex/shared'
import { splitShellMenus } from '@fleex/ui-shell'
import { clearSession, session, updateContext } from '../session'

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
/** 左侧菜单与顶栏入口分流：设置等 placement='topbar' 的节点渲染到顶栏（实测口径） */
const sidebarMenus = computed<MenuNode[]>(() => splitShellMenus(menus.value).sidebar)
const topbarEntries = computed<MenuNode[]>(() => splitShellMenus(menus.value).topbar)
const warehouses = computed(() => session.result?.warehouses ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)

function onMenuSelect(path: string) {
  if (path && path !== route.path) void router.push(path)
}

function onCommand(command: string) {
  if (command === 'profile') void router.push('/profile')
  if (command === 'logout') {
    // 安全轮：real 模式先尽力通知服务端吊销令牌（请求发出的瞬间令牌头已拼好），再清本地会话
    if (isRealApiMode()) void logoutFromServer(getApiClient(), 'wms')
    clearSession()
    void router.push('/login')
  }
}
</script>

<template>
  <el-container class="shell">
    <div v-if="pageLoading" class="page-loading" data-testid="wms-shell-loading">加载中…</div>
    <el-aside width="230px" class="aside">
      <div class="brand">
        <div class="brand-name">飞思博物流管理体系</div>
        <div class="brand-sub">WMS 仓库作业端</div>
      </div>
      <el-menu
        :default-active="activePath"
        class="menu"
        data-testid="wms-shell-menu"
        @select="onMenuSelect"
      >
        <template v-for="node in sidebarMenus" :key="node.code">
          <el-sub-menu
            v-if="node.children && node.children.length"
            :index="node.code"
            :data-testid="`wms-shell-menu-group-${node.code}`"
          >
            <template #title>{{ node.title }}</template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
              :data-testid="`wms-shell-menu-item-${child.code}`"
            >
              {{ child.title }}
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.path ?? ''"
            :data-testid="`wms-shell-menu-item-${node.code}`"
            >{{ node.title }}</el-menu-item
          >
        </template>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <div class="header-left">
          <span class="header-label">当前仓库</span>
          <el-select
            v-model="session.currentWarehouseCode"
            data-testid="wms-shell-warehouse-select"
            class="switcher"
            @change="updateContext"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </div>
        <div class="header-right">
          <el-button
            v-for="entry in topbarEntries"
            :key="entry.code"
            :data-testid="`wms-shell-topbar-${entry.code}`"
            link
            class="topbar-entry"
            @click="entry.path && onMenuSelect(entry.path)"
          >
            {{ entry.title }}
          </el-button>
          <el-dropdown data-testid="wms-shell-user-dropdown" @command="onCommand">
            <span class="user"> {{ profile?.displayName }}（{{ profile?.roleName }}） </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile" data-testid="wms-shell-profile"
                  >个人中心</el-dropdown-item
                >
                <el-dropdown-item command="logout" data-testid="wms-shell-logout"
                  >退出登录</el-dropdown-item
                >
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main class="main">
        <el-alert
          v-if="menuError"
          type="error"
          :closable="false"
          show-icon
          :title="`菜单装配失败，当前显示上次装配的菜单：${menuError}`"
          data-testid="wms-shell-menu-error"
          style="margin-bottom: 12px"
        />
        <router-view :key="`${route.path}:${session.contextVersion}`" />
      </el-main>
    </el-container>
  </el-container>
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
.header-right {
  display: flex;
  align-items: center;
  gap: 16px;
}
.topbar-entry {
  font-size: 14px;
  color: #303133;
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
