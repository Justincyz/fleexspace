<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  ApiError,
  formatDateTimeInTimeZone,
  getApiClient,
  getWmsHomeSummary,
  isRealApiMode,
  resolveApiConfig,
  resolveDisplayTimeZone,
  wmsHomeSummaryLocal,
  type WmsHomeSummary,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 首页 · 本仓作业概览（WP-10 盘点 #2/#3/#5，backend/README §81）：
 * 待处理队列五计数（待收货/待上架/待出库/截单待处理/换标待处理，状态
 * 集合后端单点定义）+ 库存两值（可用 SKU = 有可用库存的 SKU 数、在库
 * 总数不含在途，口径名随响应呈现），范围 = 当前仓库。real 走
 * GET /api/wms/home/summary?warehouseId=（契约 WMS v1.0.22，warehouseId
 * 取装配下发 WarehouseOption.id，缺失回落联调静态上下文——既有壳层
 * 口径），切仓重拉；供数失败错误原文落 wms-home-summary-error、数值
 * 呈现 '—' 不回落演示数据；mock 走本地引擎同语义同口径。原骨架/建设
 * 进度文案退役。
 */
const realMode = isRealApiMode()
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)
const currentWarehouseId = computed<number | undefined>(
  () => warehouse.value?.id ?? resolveApiConfig().context.warehouseId,
)

const realSummary = ref<WmsHomeSummary | null>(null)
const summaryError = ref('')
const summary = computed<WmsHomeSummary | null>(() =>
  realMode ? realSummary.value : wmsHomeSummaryLocal(session.currentWarehouseCode),
)

async function loadSummary() {
  if (!realMode) return
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    summaryError.value = '会话装配缺当前仓库 ID，无法加载首页汇总'
    return
  }
  try {
    realSummary.value = await getWmsHomeSummary(getApiClient(), warehouseId)
    summaryError.value = ''
  } catch (error) {
    summaryError.value =
      error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
  }
}

onMounted(loadSummary)
watch(
  () => session.currentWarehouseCode,
  () => {
    realSummary.value = null
    void loadSummary()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">首页 · 本仓作业概览</h2>
    <el-alert
      v-if="summaryError"
      type="error"
      show-icon
      class="warning"
      :title="summaryError"
      data-testid="wms-home-summary-error"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card data-testid="wms-home-warehouse-card">
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">
            作业时间按仓库时区记录展示（规格 §2.3）：{{ nowInWarehouseTz }}（{{
              warehouseTz.configured ? warehouseTz.timeZone : '时区未配置，按 UTC 显示'
            }}）
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-queue-card">
          <template #header>待处理队列（当前仓库）</template>
          <p data-testid="wms-home-queue-pending-receiving">
            待收货：{{ summary?.pendingReceivingCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-putaway">
            待上架：{{ summary?.pendingPutawayCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-outbound">
            待出库：{{ summary?.pendingOutboundCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-interception">
            截单待处理：{{ summary?.pendingInterceptionCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-relabel">
            换标待处理：{{ summary?.pendingRelabelCount ?? '—' }} 单
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-stock-card">
          <template #header>库存概览（当前仓库）</template>
          <p data-testid="wms-home-stock-available-sku">
            {{ summary?.availableSkuCaliber ?? '有可用库存的SKU数（当前仓库）' }}：{{
              summary?.availableSkuCount ?? '—'
            }}
          </p>
          <p data-testid="wms-home-stock-total">
            {{ summary?.stockInWarehouseCaliber ?? '在库总数（不含在途，当前仓库）' }}：{{
              summary?.stockInWarehouseTotal ?? '—'
            }}
          </p>
          <p class="muted">与 OMS 口径不同：OMS 可用 SKU 为已审核在册数、在库总数含在途</p>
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
.muted {
  color: #8492a6;
  font-size: 13px;
}
</style>
