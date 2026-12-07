<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  confirmInterception,
  MOCK_CUSTOMERS,
  MOCK_INTERCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  MOCK_RETURN_TO_STOCK,
  rejectInterception,
  wmsInterceptionQueue,
  type InterceptionRequestRecord,
  type OutboundOrderRecord,
  type ReturnToStockRecord,
} from '@fleex/shared'

/**
 * WMS 截单处理队列（第 4 波）：OMS 发起的截单申请 FIFO 呈现（后端队列同序），
 * 确认截单在一个动作内闭环（回库上架单呈现：回架库位 = 原锁定库位），
 * 拒绝必填原因；停用客户标记列与待处理列表同口径。
 */
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({
    ...o,
    lines: o.lines.map((l) => ({ ...l })),
    parcels: o.parcels.map((p) => ({ ...p })),
  })),
)
const requests = ref<InterceptionRequestRecord[]>(MOCK_INTERCEPTIONS.map((r) => ({ ...r })))
const returns = ref<ReturnToStockRecord[]>(MOCK_RETURN_TO_STOCK.map((r) => ({ ...r })))
const queue = computed(() => wmsInterceptionQueue(requests.value))
const disabledByOrder = computed(() => {
  const map = new Map<string, boolean>()
  for (const o of orders.value) {
    map.set(o.code, MOCK_CUSTOMERS.find((c) => c.code === o.customerCode)?.status === '停用')
  }
  return map
})
const stageLabel = (s: string) =>
  ({ PRE_WAVE: '波次前', IN_WAVE: '波次内', PICKED: '已拣货', PACKED: '已打包' })[s] ?? s
function rtsLinesText(row: ReturnToStockRecord): string {
  return row.lines.map((l) => `${l.sku} ×${l.qty} → ${l.locationCode}`).join('；')
}

function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}
function replaceRequest(next: InterceptionRequestRecord) {
  const idx = requests.value.findIndex((r) => r.id === next.id)
  if (idx >= 0) requests.value[idx] = next
}

function doConfirm(req: InterceptionRequestRecord) {
  const order = orders.value.find((o) => o.code === req.outboundCode)
  if (!order) return
  const res = confirmInterception(order, req)
  replaceRequest(res.request)
  replaceOrder(res.order)
  if (res.returnToStock) returns.value.push(res.returnToStock)
  ElMessage.success(
    res.request.completionMode === 'DIRECT_CANCEL'
      ? '截单确认完成：波次前直接取消（无回库单）'
      : '截单确认完成：已生成回库上架单，锁定释放、订单取消',
  )
}

const rejectDialog = reactive({ visible: false, requestId: '', reason: '' })
function openReject(req: InterceptionRequestRecord) {
  rejectDialog.requestId = req.id
  rejectDialog.reason = ''
  rejectDialog.visible = true
}
function submitReject() {
  const req = requests.value.find((r) => r.id === rejectDialog.requestId)
  const order = orders.value.find((o) => o.code === req?.outboundCode)
  if (!req || !order) return
  const res = rejectInterception(order, req, rejectDialog.reason.trim())
  if (!res.ok) return ElMessage.error(res.message)
  replaceRequest(res.request)
  replaceOrder(res.order)
  rejectDialog.visible = false
  ElMessage.success(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">截单处理队列</h2>
    <p class="note">
      OMS 发起、WMS 处置，FIFO 顺序呈现；确认截单即生成回库上架单（回架库位 = 原锁定库位、
      已打包包裹回架移除），无冻结的「处理中」终态（批次 B 领星死锁缺陷的修正口径）。
    </p>
    <el-table :data="queue" border data-testid="wms-interception-table">
      <el-table-column prop="id" label="申请号" width="150" />
      <el-table-column prop="outboundCode" label="出库单号" width="160" />
      <el-table-column label="阶段快照" width="110">
        <template #default="{ row }">{{ stageLabel(row.stage) }}</template>
      </el-table-column>
      <el-table-column prop="createdAtIso" label="申请时间（FIFO）" width="200" />
      <el-table-column label="客户标记" width="130">
        <template #default="{ row }">
          <el-tag v-if="disabledByOrder.get(row.outboundCode)" type="danger">客户已停用</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="处置" width="190">
        <template #default="{ row }">
          <el-button
            size="small"
            type="primary"
            :data-testid="`wms-interception-row-confirm-${row.id}`"
            @click="doConfirm(row)"
            >确认截单</el-button
          >
          <el-button
            size="small"
            type="danger"
            :data-testid="`wms-interception-row-reject-${row.id}`"
            @click="openReject(row)"
            >拒绝</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="queue.length === 0" description="暂无待处理截单申请" />

    <h3 class="section-title">回库上架单（截单确认产物）</h3>
    <el-table :data="returns" border data-testid="wms-interception-returns-table">
      <el-table-column prop="code" label="回库单号" width="150" />
      <el-table-column prop="outboundCode" label="来源出库单" width="160" />
      <el-table-column label="回架明细（SKU × 数量 → 库位）" min-width="300">
        <template #default="{ row }">{{ rtsLinesText(row) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">{{
          row.status === 'COMPLETED' ? '已回架' : row.status
        }}</template>
      </el-table-column>
    </el-table>
    <el-empty v-if="returns.length === 0" description="暂无回库上架单" />

    <el-dialog
      v-model="rejectDialog.visible"
      title="拒绝截单"
      width="420px"
      data-testid="wms-interception-reject-dialog"
    >
      <el-form label-width="80px">
        <el-form-item label="拒绝原因">
          <el-input
            v-model="rejectDialog.reason"
            placeholder="必填，OMS 可见"
            data-testid="wms-interception-reject-reason-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-interception-dialog-cancel"
          @click="rejectDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-interception-dialog-confirm"
          @click="submitReject"
          >提交拒绝</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin: 0 0 12px;
}
</style>
