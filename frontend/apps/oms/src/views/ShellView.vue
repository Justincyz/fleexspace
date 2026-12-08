<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getApiClient, isRealApiMode, logoutFromServer, type MenuNode } from '@fleex/shared'
import { clearSession, session, updateContext } from '../session'

const router = useRouter()
const route = useRoute()

const menus = computed<MenuNode[]>(() => session.result?.menus ?? [])
const warehouses = computed(() => session.result?.warehouses ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)

function onMenuSelect(path: string) {
  if (path && path !== route.path) void router.push(path)
}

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
        <router-view />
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
</style>
