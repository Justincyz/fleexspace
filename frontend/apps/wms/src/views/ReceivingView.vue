<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  feeDocState,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  orderForecastQty,
  orderPutawayQty,
  orderReceivedQty,
  receivingBlockers,
  statusLabel,
  submitReceiving,
  type DiscrepancyRecord,
  type InboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 收货页（第 3 波 #19）：按入库单收货，实收/预报预填。
 * - 新品未维护 → 收货拦截，显式提示去向（新品维护门，不静默卡单）；
 * - 少收 → 差异记录 + 补收队列（与 OMS 入库单详情同源双端可见），按实收计费；
 * - 超收 → 双闸：仓库超收开关（默认关）+ 收货员二次确认。
 */
const orders = ref<InboundOrderRecord[]>(
  MOCK_INBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const discrepancies = ref<DiscrepancyRecord[]>(MOCK_DISCREPANCIES.map((d) => ({ ...d })))

const selectedCode = ref('')
const selected = computed(() => orders.value.find((o) => o.code === selectedCode.value))
const inputs = reactive<Record<string, number>>({})
const overageAllowed = ref(false) // 仓库设置开关，默认关（WP-04 口径）
const secondConfirmed = ref(false)

const blockers = computed(() => (selected.value ? receivingBlockers(selected.value) : []))
const fee = computed(() => (selected.value ? feeDocState(selected.value) : null))
const orderDiscrepancies = computed(() =>
  discrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value),
)

function pick(code: string) {
  selectedCode.value = code
  secondConfirmed.value = false
  for (const k of Object.keys(inputs)) delete inputs[k]
  for (const line of selected.value?.lines ?? [])
    inputs[line.sku] = line.receivedQty || line.forecastQty
}

function doSubmit() {
  if (!selected.value) return
  const res = submitReceiving(selected.value, inputs, {
    overageAllowed: overageAllowed.value,
    secondConfirmed: secondConfirmed.value,
  })
  if (!res.ok) {
    for (const e of res.errors) ElMessage.error(e)
    return
  }
  const idx = orders.value.findIndex((o) => o.code === res.order.code)
  if (idx >= 0) orders.value[idx] = res.order
  discrepancies.value.push(...res.discrepancies)
  const shortage = res.discrepancies.filter((d) => d.kind === 'shortage').length
  const overage = res.discrepancies.filter((d) => d.kind === 'overage').length
  if (shortage) {
    ElMessage.warning(
      `收货完成，生成少收差异 ${shortage} 条并进入补收队列（OMS 客户侧同步可见），按实收计费`,
    )
  }
  if (overage) {
    ElMessage.warning(
      `超收已按双闸放行：生成 OVERAGE 差异记录 ${overage} 条入队（异常标记，OMS 客户侧同步可见）`,
    )
  }
  if (!res.discrepancies.length) {
    ElMessage.success('收货完成')
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">收货（{{ session.currentWarehouseCode }}）</h2>
    <el-table
      data-testid="wms-receiving-table"
      :data="orders"
      border
      highlight-current-row
      @current-change="(r: InboundOrderRecord) => r && pick(r.code)"
    >
      <el-table-column prop="code" label="入库单号" width="150" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="160" />
      <el-table-column label="状态" width="130">
        <template #default="{ row }">{{ statusLabel('inboundOrder', row.status) }}</template>
      </el-table-column>
      <el-table-column label="预报/实收/已上架" width="170">
        <template #default="{ row }">
          {{ orderForecastQty(row) }} / {{ orderReceivedQty(row) }} / {{ orderPutawayQty(row) }}
        </template>
      </el-table-column>
    </el-table>

    <div v-if="selected" class="detail">
      <h3 class="section-title">收货录入 · {{ selected.code }}</h3>
      <el-alert
        v-if="blockers.length"
        type="error"
        :closable="false"
        :title="`新品维护门：${blockers.join('、')} 首入仓未做新品维护，收货拦截（单据停在已提交）。请先到「新品维护」页录入实测尺寸/重量`"
      />
      <el-table :data="selected.lines" border data-testid="wms-receiving-lines-table">
        <el-table-column prop="sku" label="SKU" min-width="200" />
        <el-table-column prop="forecastQty" label="预报数量" width="100" />
        <el-table-column label="实收数量" width="180">
          <template #default="{ row }">
            <el-input-number
              v-model="inputs[row.sku]"
              :min="0"
              :data-testid="`wms-receiving-row-qty-input-${row.sku}`"
            />
          </template>
        </el-table-column>
      </el-table>
      <el-form inline class="gate-form">
        <el-form-item label="仓库超收开关">
          <el-switch v-model="overageAllowed" data-testid="wms-receiving-overage-switch" />
          <span class="note">默认关；超收须开关开启 + 二次确认（双闸）</span>
        </el-form-item>
        <el-form-item label="超收二次确认">
          <el-checkbox v-model="secondConfirmed" data-testid="wms-receiving-overage-confirm"
            >已核对超收数量</el-checkbox
          >
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="wms-receiving-submit" @click="doSubmit"
            >提交收货</el-button
          >
        </el-form-item>
      </el-form>
      <el-alert v-if="fee" type="info" :closable="false" :title="fee.note" />
      <div v-if="orderDiscrepancies.length" class="disc">
        <h4 class="section-title">
          差异记录与队列（少收差异与补收队列 / 超收 OVERAGE 记录，与 OMS 同源双端可见）
        </h4>
        <el-table :data="orderDiscrepancies" border data-testid="wms-receiving-discrepancy-table">
          <el-table-column prop="id" label="差异编号" width="180" />
          <el-table-column prop="sku" label="SKU" min-width="180" />
          <el-table-column label="类型" width="80">
            <template #default="{ row }">{{ row.kind === 'overage' ? '超收' : '少收' }}</template>
          </el-table-column>
          <el-table-column prop="forecastQty" label="预报" width="80" />
          <el-table-column prop="receivedQty" label="实收" width="80" />
          <el-table-column prop="diffQty" label="差异量" width="90" />
          <el-table-column label="状态" width="170">
            <template #default="{ row }">
              {{
                row.status === 'pending_topup'
                  ? '待补收（队列中）'
                  : row.status === 'overage_pending'
                    ? '超收待确认（队列中）'
                    : row.status === 'closed_topup'
                      ? '已关闭（补收完成）'
                      : '已关闭（客户确认）'
              }}
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.detail {
  margin-top: 8px;
}
.gate-form {
  margin-top: 14px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-left: 8px;
}
</style>
