<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { MenuNode } from '@fleex/shared'
import { clearSession, session, updateContext } from '../session'

const router = useRouter()
const route = useRoute()

const menus = computed<MenuNode[]>(() => session.result?.menus ?? [])
const warehouses = computed(() => session.result?.warehouses ?? [])
const customers = computed(() => session.result?.customers ?? [])
const profile = computed(() => session.result?.profile)
const activePath = computed(() => route.path)

function onMenuSelect(path: string) {
  if (path && path !== route.path) void router.push(path)
}

function onCommand(command: string) {
  if (command === 'profile') void router.push('/profile')
  if (command === 'logout') {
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
        <div class="brand-sub">OMP 管理后台</div>
      </div>
      <el-menu :default-active="activePath" class="menu" @select="onMenuSelect">
        <template v-for="node in menus" :key="node.code">
          <el-sub-menu v-if="node.children && node.children.length" :index="node.code">
            <template #title>{{ node.title }}</template>
            <el-menu-item
              v-for="child in node.children"
              :key="child.code"
              :index="child.path ?? ''"
            >
              {{ child.title }}
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item v-else :index="node.path ?? ''">{{ node.title }}</el-menu-item>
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
            @change="updateContext"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
          <span class="header-label">客户</span>
          <el-select v-model="session.currentCustomerCode" class="switcher" @change="updateContext">
            <el-option
              v-for="c in customers"
              :key="c.code"
              :label="`${c.name}（${c.code}）`"
              :value="c.code"
            />
          </el-select>
        </div>
        <el-dropdown @command="onCommand">
          <span class="user"> {{ profile?.displayName }}（{{ profile?.roleName }}） </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile">个人中心</el-dropdown-item>
              <el-dropdown-item command="logout">退出登录</el-dropdown-item>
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
