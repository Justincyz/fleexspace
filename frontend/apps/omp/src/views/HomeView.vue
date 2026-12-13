<script setup lang="ts">
import { computed } from 'vue'
import { dashboardSummary, formatDateTimeInTimeZone, resolveDisplayTimeZone } from '@fleex/shared'
import { session } from '../session'

const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const customer = computed(() =>
  session.result?.customers.find((c) => c.code === session.currentCustomerCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)

/** 第 1 波基础版：主数据计数卡 + 待办（聚合口径在共享包 dashboardSummary） */
const summary = computed(() => dashboardSummary())

const todos = computed(() => {
  const items: string[] = []
  if (summary.value.pendingReviewCount > 0) {
    items.push(`待审核产品 ${summary.value.pendingReviewCount} 个（产品管理 → 产品审核）`)
  }
  if (summary.value.customerPending > 0) {
    items.push(`待激活客户 ${summary.value.customerPending} 个（客户管理）`)
  }
  if (summary.value.customerDisabled > 0) {
    items.push(
      `已停用客户 ${summary.value.customerDisabled} 个（在途作业不受停用冻结，见规格 §8.3）`,
    )
  }
  return items
})
</script>

<template>
  <div>
    <h2 class="page-title">首页看板</h2>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-customer-card">
          <div class="stat-label">客户总数</div>
          <div class="stat-value">{{ summary.customerTotal }}</div>
          <div class="muted">
            可用 {{ summary.customerActive }} · 待激活 {{ summary.customerPending }} · 停用
            {{ summary.customerDisabled }}
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-warehouse-card">
          <div class="stat-label">仓库 / 库区 / 库位</div>
          <div class="stat-value">{{ summary.warehouseTotal }}</div>
          <div class="muted">
            启用仓库 {{ summary.warehouseEnabled }} · 库区 {{ summary.zoneTotal }} · 库位
            {{ summary.locationTotal }}
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-pending-review-card">
          <div class="stat-label">待审核产品</div>
          <div class="stat-value">{{ summary.pendingReviewCount }}</div>
          <div class="muted">免审客户产品直接生效，不入此数</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-employee-card">
          <div class="stat-label">员工账号</div>
          <div class="stat-value">{{ summary.employeeTotal }}</div>
          <div class="muted">OMP/WMS 共用账号体系</div>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card>
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">
            结算币种 {{ warehouse?.currency }} · 时区
            {{ warehouseTz.configured ? warehouseTz.timeZone : '未配置' }}
          </p>
          <p class="muted">
            {{ warehouseTz.configured ? '仓库当地时间' : '当前时间（时区未配置，按 UTC 显示）' }}
            {{ nowInWarehouseTz }}
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>当前客户</template>
          <p>{{ customer?.name }}（{{ customer?.code }}）</p>
          <p class="muted">OMP 监管视角切换位（Mock）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>待办</template>
          <ul v-if="todos.length" class="todo-list">
            <li v-for="item in todos" :key="item">{{ item }}</li>
          </ul>
          <p v-else class="muted">暂无待办</p>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.stat-row {
  margin-bottom: 16px;
}
.stat-label {
  color: #8492a6;
  font-size: 13px;
}
.stat-value {
  font-size: 28px;
  font-weight: 600;
  margin: 6px 0 4px;
}
.muted {
  color: #8492a6;
  font-size: 13px;
}
.todo-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.9;
}
</style>
