<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  inspectOrder,
  MOCK_OUTBOUND_ORDERS,
  reviewScan,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 复核 / 验货工作站（第 4 波 #31，双通道）：
 * mode='order' 逐件复核（/outbound/review）；mode='package' 按包裹验货（/outbound/package-review），
 * 共用同一复核标记（后端双路等价 ★TC-WP05-007）；扫码枪与人工录入同入口同规则；
 * 截单处理中订单在本页硬拦截。
 */
const props = defineProps<{ mode: 'order' | 'package' }>()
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
    (o) => o.warehouseCode === warehouseCode.value && o.wmsStatus === 'pending_review',
  ),
)
const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const scanInput = ref('')

function replace(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

function doScan(channel: 'scan' | 'manual') {
  if (!selected.value) return ElMessage.error('请先选择待复核订单')
  const res = reviewScan(selected.value, scanInput.value.trim())
  replace(res.order)
  scanInput.value = ''
  if (res.ok) ElMessage.success(`${channel === 'scan' ? '扫码枪' : '人工录入'}：${res.message}`)
  else ElMessage.error(res.message)
}

function doInspect() {
  if (!selected.value) return ElMessage.error('请先选择订单')
  const res = inspectOrder(selected.value)
  replace(res.order)
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ props.mode === 'package' ? '包裹验货' : '复核' }}工作站</h2>
    <el-select
      v-model="selectedCode"
      placeholder="选择待复核订单"
      style="width: 260px"
      data-testid="wms-review-order-select"
    >
      <el-option v-for="o in candidates" :key="o.code" :label="o.code" :value="o.code" />
    </el-select>
    <div v-if="selected" class="station">
      <el-alert
        v-if="selected.interceptionStatus !== 'NONE'"
        type="error"
        :closable="false"
        title="该订单截单处理中：复核硬拦截，请先在截单处理队列处置"
      />
      <p class="progress">
        复核进度：{{ selected.reviewedQty }} /
        {{ selected.lines.reduce((s, l) => s + l.qty, 0) }} 件
        <el-tag v-if="selected.reviewed" type="success">已复核（统一标记）</el-tag>
      </p>
      <div class="scan-row">
        <el-input
          v-model="scanInput"
          data-testid="wms-review-scan-input"
          placeholder="扫描/录入产品条码或 SKU（双通道同入口）"
          style="width: 340px"
          @keyup.enter="doScan('scan')"
        />
        <el-button type="primary" data-testid="wms-review-scan-submit" @click="doScan('scan')"
          >扫码枪通道</el-button
        >
        <el-button data-testid="wms-review-manual-submit" @click="doScan('manual')"
          >人工录入通道</el-button
        >
        <el-button
          v-if="props.mode === 'order'"
          type="success"
          data-testid="wms-review-inspect"
          @click="doInspect"
        >
          验货完成（整单）
        </el-button>
      </div>
      <el-table :data="selected.lines" border class="tbl" data-testid="wms-review-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="qty" label="应复核" width="100" />
        <el-table-column prop="lockedQty" label="锁定量" width="100" />
      </el-table>
      <p class="note">
        未复核订单在快捷出库/出库完成两路均硬拦截（★TC-WP05-007）；复核与验货共用同一标记、双路等价。
      </p>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.station {
  margin-top: 14px;
}
.progress {
  font-size: 15px;
}
.scan-row {
  display: flex;
  gap: 10px;
  margin: 12px 0;
}
.tbl {
  margin-top: 8px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
