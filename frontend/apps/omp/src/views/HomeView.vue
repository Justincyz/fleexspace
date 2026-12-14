<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ApiError,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmpHomeSummary,
  isRealApiMode,
  ompHomeSummaryLocal,
  resolveDisplayTimeZone,
  type OmpHomeSummary,
} from '@fleex/shared'
import { session } from '../session'

/**
 * OMP 首页看板（WP-10 盘点 #2/#3/#4，backend/README §81）：四卡真实数 +
 * 库存两值（可用 SKU = 有可用库存的 SKU 数、在库总数不含在途，口径名
 * 随响应呈现、与 OMS 同名不同义分开命名）。范围 = 全租户（OMP 无仓库
 * 切换壳，卡上标注）；real 走 GET /api/omp/home/summary（契约 OMP
 * v1.0.30），供数失败错误原文落 omp-home-summary-error、数值呈现 '—'
 * 不回落演示数据；mock 走本地引擎同语义同口径。
 */
const realMode = isRealApiMode()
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

const realSummary = ref<OmpHomeSummary | null>(null)
const summaryError = ref('')
const summary = computed<OmpHomeSummary | null>(() =>
  realMode ? realSummary.value : ompHomeSummaryLocal(),
)

const todos = computed(() => {
  const items: string[] = []
  const s = summary.value
  if (!s) return items
  if (s.pendingReviewProductCount > 0) {
    items.push(`待审核产品 ${s.pendingReviewProductCount} 个（产品管理 → 产品审核）`)
  }
  if (s.customerPending > 0) {
    items.push(`待激活客户 ${s.customerPending} 个（客户管理）`)
  }
  if (s.customerDisabled > 0) {
    items.push(`已停用客户 ${s.customerDisabled} 个（在途作业不受停用冻结，见规格 §8.3）`)
  }
  return items
})

onMounted(async () => {
  if (!realMode) return
  try {
    realSummary.value = await getOmpHomeSummary(getApiClient())
  } catch (error) {
    summaryError.value =
      error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">首页看板</h2>
    <el-alert
      v-if="summaryError"
      type="error"
      show-icon
      class="warning"
      :title="summaryError"
      data-testid="omp-home-summary-error"
    />
    <p class="scope-note" data-testid="omp-home-scope-note">
      统计范围：全租户（OMP 无仓库切换壳，仓库为筛选维度）
    </p>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-customer-card">
          <div class="stat-label">客户总数</div>
          <div class="stat-value">{{ summary?.customerTotal ?? '—' }}</div>
          <div class="muted">
            可用 {{ summary?.customerActive ?? '—' }} · 待激活
            {{ summary?.customerPending ?? '—' }} · 停用 {{ summary?.customerDisabled ?? '—' }}
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-warehouse-card">
          <div class="stat-label">仓库 / 库区 / 库位</div>
          <div class="stat-value">{{ summary?.warehouseTotal ?? '—' }}</div>
          <div class="muted">
            启用仓库 {{ summary?.warehouseEnabled ?? '—' }} · 库区
            {{ summary?.zoneTotal ?? '—' }}（启用 {{ summary?.zoneEnabled ?? '—' }}）· 库位
            {{ summary?.locationTotal ?? '—' }}（启用 {{ summary?.locationEnabled ?? '—' }}）
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-pending-review-card">
          <div class="stat-label">待审核产品</div>
          <div class="stat-value">{{ summary?.pendingReviewProductCount ?? '—' }}</div>
          <div class="muted">免审客户产品直接生效，不入此数</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-employee-card">
          <div class="stat-label">员工账号</div>
          <div class="stat-value">{{ summary?.employeeTotal ?? '—' }}</div>
          <div class="muted">启用 {{ summary?.employeeEnabled ?? '—' }} · OMP/WMS 共用账号体系</div>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="12">
        <el-card class="stat-card" data-testid="omp-home-available-sku-card">
          <div class="stat-label">
            {{ summary?.availableSkuCaliber ?? '有可用库存的SKU数（全租户）' }}
          </div>
          <div class="stat-value">{{ summary?.availableSkuCount ?? '—' }}</div>
          <div class="muted">与 OMS「可用 SKU = 已审核在册产品数」同名不同义</div>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card class="stat-card" data-testid="omp-home-stock-total-card">
          <div class="stat-label">
            {{ summary?.stockInWarehouseCaliber ?? '在库总数（不含在途，全租户）' }}
          </div>
          <div class="stat-value">{{ summary?.stockInWarehouseTotal ?? '—' }}</div>
          <div class="muted">可用 + 锁定（含次品）；与 OMS 含在途口径不同</div>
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
.warning {
  margin-bottom: 12px;
}
.scope-note {
  color: #8492a6;
  font-size: 13px;
  margin: 0 0 12px;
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
