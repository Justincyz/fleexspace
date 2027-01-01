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
  color: var(--fs-text-secondary);
  font-size: 13px;
}

/* ui/redesign 全页收敛（2026-12-31，按 Kite 设计+设计语言，只改样式）：
   页标题深蓝加粗、次级文字统一、工具栏/筛选行距、错误与空状态呈现、
   表格数字等宽；全局元素层见 styles/tokens.css。 */
.page-title{color:var(--fs-navy-900);font-weight:800;letter-spacing:.01em}
.section-title,.guide-title,.expand-title,.cat-title{color:var(--fs-navy-900);font-weight:700}
.note,.hint,.muted,.form-note,.field-note,.formula-note,.scope-note,.fee-note,.page-note{color:var(--fs-text-secondary)}
.toolbar,.filter-row,.filter-form,.page-head{row-gap:8px}
.load-error,.dialog-error,.list-error,.submit-error,.dialog-alert,.page-alert,.warning,.notice{border-radius:var(--fs-radius-panel)}
.stat-card,.dashboard-card,.result-panel,.guide-panel,.destroy-panel{border-radius:var(--fs-radius-card)}
.tbl,.detail{font-variant-numeric:tabular-nums}
.pager{margin-top:14px}
.tag-gap{margin-left:6px}

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
