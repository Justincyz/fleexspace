<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  ApiError,
  BILL_STATUS_LABELS,
  GENERIC_FEE_STATUS_LABELS,
  MOCK_BILLS,
  billWriteOffState,
  confirmBill,
  formatMoney,
  genericFeeRecordFromDto,
  getApiClient,
  getMockGenericFeeState,
  isRealApiMode,
  listOmsGenericFeeRecords,
  omsVisibleBills,
  type BillRecord,
  type GenericFeeRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * OMS 账单：仅 OMP 审核后可见（未对账/已废弃过滤）；确认不可逆；
 * 核销状态与金额随账单本体同步呈现（规格 §5.7 修正口径，TC-WP09-004 ★）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const realMode = isRealApiMode()

/**
 * 通用费用明细（盘点 A21，D0003）：账单总额已含通用费用，本区逐条呈现
 * 本客户未作废记录（未出账/已出账，已出账带所属账单与总额对账）。
 * real 走 GET /api/oms/billing/generic-fee-records?account=（契约 OMS
 * v1.0.30，账号定归属）；mock 走 shared 通用费用状态（与 OMP 记账面同源）。
 */
const genericFees = ref<GenericFeeRecord[]>([])
const genericFeeError = ref('')

async function loadGenericFees() {
  genericFeeError.value = ''
  if (!realMode) {
    genericFees.value = getMockGenericFeeState().records.filter(
      (r) => r.customerCode === customerCode.value && r.status !== 'VOIDED',
    )
    return
  }
  try {
    const dtos = await listOmsGenericFeeRecords(getApiClient(), account.value)
    genericFees.value = dtos.map((dto) =>
      genericFeeRecordFromDto(dto, {
        customerCodeById: new Map([[dto.customerId, customerCode.value]]),
      }),
    )
  } catch (e) {
    genericFees.value = []
    genericFeeError.value = e instanceof ApiError ? `[${e.code}] ${e.message}` : String(e)
  }
}

onMounted(() => void loadGenericFees())
const bills = ref<BillRecord[]>(structuredClone(MOCK_BILLS))
const visible = computed(() =>
  omsVisibleBills(bills.value).filter((b) => b.customerCode === customerCode.value),
)

async function runConfirm(bill: BillRecord) {
  try {
    await confirmBox('确认对账后不可撤销，确定确认？', '确认账单', {
      testId: 'oms-bill-confirm-dialog',
      type: 'warning',
    })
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
      <el-table-column label="汇集通用费用" min-width="200">
        <template #default="{ row }">{{ (row.genericFeeDocNos ?? []).join('、') || '—' }}</template>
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

    <h3 style="margin-top: 24px">通用费用明细</h3>
    <p class="note">头程等通用费用逐条呈现；已出账记录金额已含在所属账单总额内，未出账尚未扣款。</p>
    <el-alert
      v-if="genericFeeError"
      type="error"
      :closable="false"
      :title="genericFeeError"
      data-testid="oms-generic-fee-error"
      class="load-error"
    />
    <el-table :data="genericFees" border data-testid="oms-generic-fee-table">
      <el-table-column prop="docNo" label="单号" min-width="160" />
      <el-table-column prop="businessDate" label="业务日期" width="120" />
      <el-table-column label="金额" width="140" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }} {{ row.currency }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag>{{
            GENERIC_FEE_STATUS_LABELS[row.status as keyof typeof GENERIC_FEE_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="所属账单" min-width="160">
        <template #default="{ row }">{{ row.billDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="关联单据" min-width="180">
        <template #default="{ row }">{{ row.relatedDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="200" />
    </el-table>
    <el-empty v-if="genericFees.length === 0" description="暂无通用费用记录" />
  </div>
</template>

<style scoped>
.note {
  color: #8492a6;
  font-size: 13px;
  margin: 4px 0 10px;
}
.load-error {
  margin-bottom: 12px;
}
</style>
