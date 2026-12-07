<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BILL_STATUS_LABELS,
  MOCK_BILLS,
  billWriteOffState,
  confirmBill,
  formatMoney,
  omsVisibleBills,
  type BillRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * OMS 账单：仅 OMP 审核后可见（未对账/已废弃过滤）；确认不可逆；
 * 核销状态与金额随账单本体同步呈现（规格 §5.7 修正口径，TC-WP09-004 ★）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const bills = ref<BillRecord[]>(structuredClone(MOCK_BILLS))
const visible = computed(() =>
  omsVisibleBills(bills.value).filter((b) => b.customerCode === customerCode.value),
)

async function runConfirm(bill: BillRecord) {
  try {
    await ElMessageBox.confirm('确认对账后不可撤销，确定确认？', '确认账单', { type: 'warning' })
  } catch {
    return
  }
  try {
    const next = confirmBill(bill)
    bills.value = bills.value.map((b) => (b.docNo === next.docNo ? next : b))
    ElMessage.success('账单已确认（已对账）')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}
</script>

<template>
  <div>
    <h2>账单</h2>
    <el-table :data="visible" border data-testid="oms-bill-table">
      <el-table-column prop="docNo" label="账单号" min-width="170" />
      <el-table-column label="账期" min-width="180">
        <template #default="{ row }">{{ row.periodStart }} ~ {{ row.periodEnd }}</template>
      </el-table-column>
      <el-table-column label="总额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.totalAmount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag>{{ BILL_STATUS_LABELS[row.status as keyof typeof BILL_STATUS_LABELS] }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="核销状态（同步）" min-width="200">
        <template #default="{ row }">
          {{ billWriteOffState(row) }} · 已核销 {{ formatMoney(row.writtenOffAmount) }}
        </template>
      </el-table-column>
      <el-table-column label="汇集费用单" min-width="200">
        <template #default="{ row }">{{ row.feeDocNos.join('、') || '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="110" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'RECONCILING'"
            size="small"
            type="primary"
            :data-testid="`oms-bill-row-confirm-${row.docNo}`"
            @click="runConfirm(row)"
          >
            确认对账
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="visible.length === 0" description="暂无账单（OMP 审核后可见）" />
  </div>
</template>
