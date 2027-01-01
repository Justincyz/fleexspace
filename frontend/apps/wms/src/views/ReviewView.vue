<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  customerCodeDirectory,
  getApiClient,
  getWmsOutboundOrderDetail,
  inspectOrder,
  inspectWmsOutbound,
  listWmsCustomers,
  listWmsOutboundOrders,
  MOCK_OUTBOUND_ORDERS,
  pageErrorText,
  reviewScan,
  reviewScanWmsOutbound,
  wmsOutboundDetailToRow,
  wmsQueueRowFromDto,
  type OutboundOrderRecord,
  isRealApiMode,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealDetailSeq = useRequestSeq()

/** §108 接线二：real 待复核单/详情回读，扫码·验货走服务端，mock 本地同语义 */
const realMode = isRealApiMode()

/**
 * WMS 复核 / 验货工作站（第 4 波 #31，双通道）：
 * mode='order' 逐件复核（/outbound/review）；mode='package' 按包裹验货（/outbound/package-review），
 * 共用同一复核标记（后端双路等价 ★TC-WP05-007）；扫码枪与人工录入同入口同规则；
 * 截单处理中订单在本页硬拦截。
 */
const props = defineProps<{ mode: 'order' | 'package' }>()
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
const candidates = computed(() =>
  orders.value.filter(
    (o) => o.warehouseCode === warehouseCode.value && o.wmsStatus === 'pending_review',
  ),
)
const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const scanInput = ref('')
const loadError = ref('')
const loadSeq = useRequestSeq()
/** 深挖二十八轮：扫码/验货 busy 守卫（防扫码枪连发/双击重复计数）；截单态禁用作业 */
const busy = ref(false)
const intercepted = computed(
  () => selected.value !== undefined && selected.value.interceptionStatus !== 'NONE',
)

async function loadRealDetail(code: string) {
  const isCurrentLoadRealDetail = loadRealDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const row = orders.value.find((o) => o.code === code)
  if (!row) return
  try {
    const warehouseId = sessionContext().warehouseId
    if (warehouseId === undefined) {
      loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载订单详情'
      return
    }
    const detail = await getWmsOutboundOrderDetail(getApiClient(), row.id, warehouseId)
    if (!isCurrentLoadRealDetail()) return
    const idx = orders.value.findIndex((o) => o.id === row.id)
    if (idx >= 0) {
      orders.value[idx] = wmsOutboundDetailToRow(detail, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: new Map([[detail.order.customerId, row.customerCode]]),
      })
    }
  } catch (error) {
    if (!isCurrentLoadRealDetail()) return
    loadError.value = `订单详情加载失败：${pageErrorText(error)}`
  }
}

async function loadReal() {
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载出库单'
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
      wmsQueueRowFromDto(r, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
      }),
    )
    loadError.value = errors.length
      ? `出库单加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
      : ''
    if (selectedCode.value) await loadRealDetail(selectedCode.value)
  } catch (error) {
    loadError.value = `出库单加载失败：${pageErrorText(error)}`
  }
}
onMounted(() => {
  if (realMode) void loadReal()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadReal()
  },
)
watch(selectedCode, (code) => {
  if (realMode && code) void loadRealDetail(code)
})

function replace(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

async function doScan(channel: 'scan' | 'manual') {
  if (busy.value) return
  if (!selected.value) return ElMessage.error('请先选择待复核订单')
  if (intercepted.value)
    return ElMessage.error('该订单截单处理中：复核硬拦截，请先在截单处理队列处置')
  // 扫码提交即清输入（不等响应，防下一件扫码串入本次提交）
  const code = scanInput.value.trim()
  scanInput.value = ''
  busy.value = true
  try {
    if (realMode) {
      try {
        await reviewScanWmsOutbound(
          getApiClient(),
          selected.value.id,
          code,
          channel === 'scan' ? 'SCAN' : 'MANUAL',
        )
        ElMessage.success(`${channel === 'scan' ? '扫码枪' : '人工录入'}：复核 +1`)
        await loadRealDetail(selected.value.code)
      } catch (error) {
        loadError.value = `复核扫码失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      return
    }
    const res = reviewScan(selected.value, code)
    replace(res.order)
    if (res.ok) ElMessage.success(`${channel === 'scan' ? '扫码枪' : '人工录入'}：${res.message}`)
    else ElMessage.error(res.message)
  } finally {
    busy.value = false
  }
}

async function doInspect() {
  if (busy.value) return
  if (!selected.value) return ElMessage.error('请先选择订单')
  if (intercepted.value)
    return ElMessage.error('该订单截单处理中：验货硬拦截，请先在截单处理队列处置')
  busy.value = true
  try {
    if (realMode) {
      try {
        await inspectWmsOutbound(getApiClient(), selected.value.id)
        ElMessage.success('验货完成：已转待出库')
        await loadReal()
      } catch (error) {
        loadError.value = `整单验货失败：${pageErrorText(error)}`
        ElMessage.error(loadError.value)
      }
      return
    }
    const res = inspectOrder(selected.value)
    replace(res.order)
    if (res.ok) ElMessage.success(res.message)
    else ElMessage.error(res.message)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">{{ props.mode === 'package' ? '包裹验货' : '复核' }}工作站</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-review-error"
      :title="loadError"
    />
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
        <el-button
          type="primary"
          data-testid="wms-review-scan-submit"
          :loading="busy"
          :disabled="busy || intercepted"
          @click="doScan('scan')"
          >扫码枪通道</el-button
        >
        <el-button
          data-testid="wms-review-manual-submit"
          :loading="busy"
          :disabled="busy || intercepted"
          @click="doScan('manual')"
          >人工录入通道</el-button
        >
        <el-button
          v-if="props.mode === 'order'"
          type="success"
          data-testid="wms-review-inspect"
          :loading="busy"
          :disabled="busy || intercepted"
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
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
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

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
