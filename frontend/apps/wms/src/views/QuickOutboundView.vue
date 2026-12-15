<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  completeOutbound,
  MOCK_OUTBOUND_ORDERS,
  shipBlockers,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 快捷出库（第 4 波 #32）：列表批量动作 + 确认弹窗；
 * 未复核/截单中拦截逐单明示（shipBlockers 与后端出库完成校验同源），不静默跳过。
 */
const warehouseCode = computed(() => session.currentWarehouseCode)
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({
    ...o,
    lines: o.lines.map((l) => ({ ...l })),
    parcels: o.parcels.map((p) => ({ ...p })),
  })),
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

async function runQuick(codes: string[]) {
  if (codes.length === 0) return ElMessage.error('请先勾选订单')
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
    return
  }
  for (const code of codes) {
    const order = orders.value.find((o) => o.code === code)
    if (!order) continue
    const res = completeOutbound(order)
    const idx = orders.value.findIndex((o) => o.code === code)
    if (idx >= 0) orders.value[idx] = res.order
    if (res.ok) ElMessage.success(`${code}：${res.message}`)
    else ElMessage.error(`${code}：${res.message}`)
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">快捷出库</h2>
    <el-button
      type="primary"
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
