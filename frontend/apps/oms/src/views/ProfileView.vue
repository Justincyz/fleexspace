<script setup lang="ts">
import { computed } from 'vue'
import { session } from '../session'

const profile = computed(() => session.result?.profile)
const isSubAccount = computed(() => profile.value?.accountType === 'customer_sub')
// 深挖十七轮：空字段明示「—」不呈空白/空括号（三端同口径）
const text = (v: string | undefined) => (v?.trim() ? v : '—')
const customerText = computed(() =>
  profile.value?.customerName || profile.value?.customerCode
    ? `${text(profile.value?.customerName)}（${text(profile.value?.customerCode)}）`
    : '—',
)
</script>

<template>
  <div>
    <h2 class="page-title">个人中心</h2>
    <el-card class="card" data-testid="oms-profile-card">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="账号">{{ text(profile?.account) }}</el-descriptions-item>
        <el-descriptions-item label="姓名">{{ text(profile?.displayName) }}</el-descriptions-item>
        <el-descriptions-item label="角色">{{ text(profile?.roleName) }}</el-descriptions-item>
        <el-descriptions-item label="所属客户">
          {{ customerText }}
        </el-descriptions-item>
        <el-descriptions-item label="邮箱">{{ text(profile?.email) }}</el-descriptions-item>
        <el-descriptions-item label="电话">{{ text(profile?.phone) }}</el-descriptions-item>
      </el-descriptions>
      <p v-if="isSubAccount" class="note">
        F5 定案口径：子账号个人中心回显子账号本人联系方式，不回显主账号信息。
      </p>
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
.note {
  margin: 12px 0 0;
  color: #8492a6;
  font-size: 13px;
}
</style>
