<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  channelName,
  createManualWave,
  customerCodeDirectory,
  getApiClient,
  isRealApiMode,
  listWmsCustomers,
  listWmsOutboundOrders,
  listWmsProcessingQueue,
  MOCK_OUTBOUND_ORDERS,
  resolveApiConfig,
  statusLabel,
  WMS_STATUS_TO_API,
  wmsProcessingQueue,
  wmsQueueRowFromDto,
  type OutboundOrderRecord,
  type WmsQueueRow,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 一件代发待处理列表（第 4 波 #28）+ 已出库列表（#33，initialTab=shipped）：
 * 状态页签计数、多维筛选、批量手工建波（截单中硬排除）、停用客户标记列；
 * 已出库：分区在出库完成时定格呈现。
 *
 * 联调轮（real 模式）：处理队列走真实端点 GET /api/wms/outbound-orders/processing-queue
 * （warehouseId 数值上下文来自 API 配置），客户代码经 GET /api/wms/customers 目录回填，
 * 停用标记与提示原文由服务端 WmsOrderView 透传。已出库页签走 GET /api/wms/outbound-orders
 * ?status=SHIPPED（WMS 契约 v1.0.3，联调缺口③销项）：响应与队列同构、共用同一映射，
 * 停用标记透传口径与队列页一致。列表加载失败落页内错误区（wms-outbound-pending-error）
 * 明示；批量建波等作业动作本轮不接（按钮禁用）。mock 模式行为不变。
 */
const props = defineProps<{ initialTab?: 'processing' | 'shipped' }>()
const realMode = isRealApiMode()
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const queue = computed(() => wmsProcessingQueue(orders.value, warehouseCode.value))
/** real 模式队列行（服务端 WmsOrderView 映射后） */
const realRows = ref<WmsQueueRow[]>([])
/** real 模式已出库行（GET /api/wms/outbound-orders?status=SHIPPED 映射后） */
const realShippedRows = ref<WmsQueueRow[]>([])
/** real 模式列表加载失败明示区（错误码 + 后端文案原文） */
const loadError = ref('')

onMounted(async () => {
  if (!realMode) return
  const warehouseId = resolveApiConfig().context.warehouseId
  if (warehouseId === undefined) {
    ElMessage.error('联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID），无法加载处理队列')
    return
  }
  const client = getApiClient()
  const customers = await listWmsCustomers(client).catch(() => [])
  const directory = customerCodeDirectory(customers)
  try {
    const dtos = await listWmsProcessingQueue(client, warehouseId)
    realRows.value = dtos.map((dto) =>
      wmsQueueRowFromDto(dto, { warehouseCode: warehouseCode.value, customerCodeById: directory }),
    )
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    loadError.value = `处理队列加载失败：${text}`
    ElMessage.error(loadError.value)
  }
  try {
    const shippedDtos = await listWmsOutboundOrders(client, warehouseId, WMS_STATUS_TO_API.shipped)
    realShippedRows.value = shippedDtos.map((dto) =>
      wmsQueueRowFromDto(dto, { warehouseCode: warehouseCode.value, customerCodeById: directory }),
    )
  } catch (error) {
    const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    loadError.value = `已出库列表加载失败：${text}`
    ElMessage.error(loadError.value)
  }
})

const tab = ref(props.initialTab === 'shipped' ? 'shipped' : 'all')
const TABS = [
  { key: 'all', label: '全部处理中' },
  { key: 'pending', label: '待处理' },
  { key: 'picking', label: '拣货中' },
  { key: 'pending_review', label: '待复核' },
  { key: 'pending_outbound', label: '待出库' },
  { key: 'shipped', label: '已出库' },
] as const
const shippedRows = computed<WmsQueueRow[]>(() =>
  realMode
    ? realShippedRows.value
    : orders.value
        .filter((o) => o.warehouseCode === warehouseCode.value && o.wmsStatus === 'shipped')
        .map((o) => ({ ...o, customerDisabled: false, customerDisabledNotice: null })),
)
/** 当前模式下的处理中行集（mock 由本地单据推导，real 由服务端队列直供） */
const activeRows = computed<WmsQueueRow[]>(() => (realMode ? realRows.value : queue.value))
const counts = computed(() => {
  const c: Record<string, number> = {
    all: activeRows.value.length,
    shipped: shippedRows.value.length,
  }
  for (const t of TABS.slice(1, 5)) {
    c[t.key] = activeRows.value.filter((r) => r.wmsStatus === t.key).length
  }
  return c
})
const filterCustomer = ref('')
const filterChannel = ref('')
const visible = computed<WmsQueueRow[]>(() => {
  if (tab.value === 'shipped') return shippedRows.value
  return activeRows.value.filter(
    (r) =>
      (tab.value === 'all' || r.wmsStatus === tab.value) &&
      (!filterCustomer.value || r.customerCode.includes(filterCustomer.value)) &&
      (!filterChannel.value || r.channelCode === filterChannel.value),
  )
})

const selectedCodes = ref<string[]>([])
function onSelectionChange(rows: WmsQueueRow[]) {
  selectedCodes.value = rows.map((r) => r.code)
}

function batchManualWave() {
  if (selectedCodes.value.length === 0) return ElMessage.error('请先勾选订单')
  const res = createManualWave(
    orders.value,
    selectedCodes.value,
    `W${Date.now().toString().slice(-9)}`,
    null,
  )
  if (!res.ok || !res.wave) return ElMessage.error(res.message)
  orders.value = res.orders
  ElMessage.success(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ tab === 'shipped' ? '已出库列表' : '一件代发 · 待处理' }}</h2>
    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      show-icon
      class="load-error"
      data-testid="wms-outbound-pending-error"
      @close="loadError = ''"
    />
    <el-tabs v-model="tab" data-testid="wms-outbound-pending-tabs">
      <el-tab-pane
        v-for="t in TABS"
        :key="t.key"
        :data-testid="`wms-outbound-pending-tab-${t.key}`"
        :name="t.key"
        :label="`${t.label}（${counts[t.key] ?? 0}）`"
      />
    </el-tabs>
    <div v-if="tab !== 'shipped'" class="toolbar">
      <el-input
        v-model="filterCustomer"
        placeholder="按客户代码筛选"
        style="width: 180px"
        data-testid="wms-outbound-pending-customer-filter"
      />
      <el-select
        v-model="filterChannel"
        placeholder="按渠道筛选"
        clearable
        style="width: 220px"
        data-testid="wms-outbound-pending-channel-select"
      >
        <el-option label="辰狮 USPS" value="ch-chenshi-usps" />
        <el-option label="鲸达通 GOFO" value="ch-jdt-gofo" />
        <el-option label="无需物流服务" value="ch-no-service" />
      </el-select>
      <el-button
        type="primary"
        :disabled="realMode"
        data-testid="wms-outbound-pending-batch-wave"
        @click="batchManualWave"
        >批量生成手工波次</el-button
      >
      <span class="note">{{
        realMode
          ? '真实模式：本轮仅接队列列表，建波等作业动作留下轮'
          : '截单处理中订单硬排除：不可入波（与后端四路排除一致）'
      }}</span>
    </div>
    <el-table
      :data="visible"
      border
      data-testid="wms-outbound-pending-table"
      @selection-change="onSelectionChange"
    >
      <el-table-column v-if="tab !== 'shipped'" type="selection" width="46" />
      <el-table-column prop="code" label="出库单号" width="160" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column label="渠道" min-width="170">
        <template #default="{ row }">{{ channelName(row.channelCode) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          {{ row.wmsStatus ? statusLabel('outboundWms', row.wmsStatus) : '-' }}
        </template>
      </el-table-column>
      <el-table-column label="波次" width="130">
        <template #default="{ row }">{{ row.waveCode ?? '-' }}</template>
      </el-table-column>
      <el-table-column v-if="tab === 'shipped'" label="分区（出库定格）" width="130">
        <template #default="{ row }">{{ row.zone ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="标记" min-width="200">
        <template #default="{ row }">
          <el-tag v-if="row.interceptionStatus !== 'NONE'" type="warning">截单处理中</el-tag>
          <el-tag v-if="row.abnormalHold" type="danger">异常挂起</el-tag>
          <el-tag v-if="row.customerDisabled" type="danger">客户已停用</el-tag>
          <span v-if="row.customerDisabledNotice" class="note">{{
            row.customerDisabledNotice
          }}</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.load-error {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
}
</style>
