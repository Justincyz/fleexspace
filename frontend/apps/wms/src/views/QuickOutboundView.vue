<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  completeOutbound,
  MOCK_OUTBOUND_ORDERS,
  shipBlockers,
  type OutboundOrderRecord,
  customerCodeDirectory,
  getApiClient,
  isRealApiMode,
  listWmsCustomers,
  listWmsOutboundOrders,
  pageErrorText,
  quickCompleteWmsOutbound,
  wmsQueueRowFromDto,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'

/** §107 接线一：real 候选单/快捷出库走服务端，逐单失败明示不静默跳过 */
const realMode = isRealApiMode()

/**
 * WMS 快捷出库（第 4 波 #32）：列表批量动作 + 确认弹窗；
 * 未复核/截单中拦截逐单明示（shipBlockers 与后端出库完成校验同源），不静默跳过。
 */
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({
        ...o,
        lines: o.lines.map((l) => ({ ...l })),
        parcels: o.parcels.map((p) => ({ ...p })),
      })),
)
const loadError = ref('')
const loadSeq = useRequestSeq()
async function loadOrders() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载快捷出库候选单'
    return
  }
  const isCurrent = loadSeq.begin(() => sessionContext().warehouseId === warehouseId)
  const client = getApiClient()
  // 深挖三十一轮：出库单主队列/客户目录分面，目录失败主队列照常
  const {
    values: [rows, customers],
    errors,
  } = await settleFaces(
    [listWmsOutboundOrders(client, warehouseId), listWmsCustomers(client)],
    [null, null],
  )
  if (!isCurrent()) return
  try {
    const directory = customerCodeDirectory(customers ?? [])
    orders.value = (rows ?? []).map((r) =>
      wmsQueueRowFromDto(r, { warehouseCode: warehouseCode.value, customerCodeById: directory }),
    )
    loadError.value = errors.length
      ? `快捷出库候选单加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
      : ''
  } catch (error) {
    loadError.value = `快捷出库候选单加载失败：${pageErrorText(error)}`
  }
}
onMounted(() => {
  if (realMode) void loadOrders()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadOrders()
  },
)
const candidates = computed(() =>
  orders.value.filter(
    (o) =>
      o.warehouseCode === warehouseCode.value &&
      (o.wmsStatus === 'pending' ||
        o.wmsStatus === 'pending_review' ||
        o.wmsStatus === 'pending_outbound'),
  ),
)
const selectedCodes = ref<string[]>([])
function onSelectionChange(rows: OutboundOrderRecord[]) {
  selectedCodes.value = rows.map((r) => r.code)
}
function blockerText(order: OutboundOrderRecord): string {
  return shipBlockers(order)
    .map((b) => b.message)
    .join('；')
}

/** 批量运行守卫（深挖十九轮：逐项循环中途重触发会重发已落定单） */
const running = ref(false)
async function runQuick(codes: string[]) {
  if (running.value) return
  if (codes.length === 0) return ElMessage.error('请先勾选订单')
  running.value = true
  try {
    await confirmBox(
      `确认对 ${codes.length} 单执行快捷出库？拦截单将逐单明示、不静默跳过。`,
      '快捷出库确认',
      {
        testId: 'wms-quick-outbound-run-dialog',
        confirmButtonText: '确认出库',
        cancelButtonText: '取消',
      },
    )
  } catch {
    running.value = false
    return
  }
  for (const code of codes) {
    const order = orders.value.find((o) => o.code === code)
    if (!order) continue
    if (realMode) {
      try {
        await quickCompleteWmsOutbound(getApiClient(), order.id)
        ElMessage.success(`${code}：快捷出库已落服务端`)
      } catch (error) {
        loadError.value = `${code} 快捷出库失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      continue
    }
    const res = completeOutbound(order)
    const idx = orders.value.findIndex((o) => o.code === code)
    if (idx >= 0) orders.value[idx] = res.order
    if (res.ok) ElMessage.success(`${code}：${res.message}`)
    else ElMessage.error(`${code}：${res.message}`)
  }
  // 双模式均清勾选：mock 此前保留，重跑已出库单（completeOutbound 亦已拦终态）
  selectedCodes.value = []
  try {
    if (realMode) await loadOrders()
  } finally {
    running.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">快捷出库</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-quick-outbound-error"
      :title="loadError"
    />
    <el-button
      type="primary"
      :loading="running"
      :disabled="running"
      data-testid="wms-quick-outbound-batch-submit"
      @click="runQuick(selectedCodes)"
      >批量快捷出库（已选 {{ selectedCodes.length }}）</el-button
    >
    <el-table
      :data="candidates"
      border
      class="tbl"
      data-testid="wms-quick-outbound-table"
      @selection-change="onSelectionChange"
    >
      <el-table-column type="selection" width="46" />
      <el-table-column prop="code" label="出库单号" width="160" />
      <el-table-column prop="customerCode" label="客户" width="110" />
      <el-table-column label="复核" width="100">
        <template #default="{ row }">
          <el-tag v-if="row.reviewed" type="success">已复核</el-tag>
          <el-tag v-else type="info">未复核</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="拦截提示" min-width="220">
        <template #default="{ row }">
          <span class="blocker">{{ blockerText(row) || '-' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{ row }">
          <el-button
            size="small"
            type="primary"
            :disabled="running"
            :data-testid="`wms-quick-outbound-row-submit-${row.code}`"
            @click="runQuick([row.code])"
            >快捷出库</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p class="note">
      出库完成与复核工作站共用同一拦截校验（未复核硬拦截 ★TC-WP05-007、截单硬排除）。
    </p>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.tbl {
  margin-top: 12px;
}
.blocker {
  color: #f56c6c;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
