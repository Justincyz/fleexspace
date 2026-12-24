<script setup lang="ts">
import { computed } from 'vue'
import { session } from '../session'

const profile = computed(() => session.result?.profile)
// 深挖十七轮：空字段明示「—」不呈空白（三端同口径）
const text = (v: string | undefined) => (v?.trim() ? v : '—')
</script>

<template>
  <div>
    <h2 class="page-title">个人中心</h2>
    <el-card class="card" data-testid="wms-profile-card">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="账号">{{ text(profile?.account) }}</el-descriptions-item>
        <el-descriptions-item label="姓名">{{ text(profile?.displayName) }}</el-descriptions-item>
        <el-descriptions-item label="角色">{{ text(profile?.roleName) }}</el-descriptions-item>
        <el-descriptions-item label="邮箱">{{ text(profile?.email) }}</el-descriptions-item>
        <el-descriptions-item label="电话">{{ text(profile?.phone) }}</el-descriptions-item>
      </el-descriptions>
    </el-card>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.card {
  max-width: 560px;
}
</style>
